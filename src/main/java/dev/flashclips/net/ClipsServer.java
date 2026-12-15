package dev.flashclips.net;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Clips on a dedicated server. The server can't see anyone's screen, so it does the part it is best at:
 * it knows for sure who killed whom (crystals, anchors, bows, TNT carts...) and tells the killer's game,
 * which saves the clip from the killer's own point of view with the same recording rules as always.
 * The clip is then sent back here and kept in "montage clips/PLAYER", so the server ends up with every
 * kill from every player who has Clips installed. Players without Clips can still join; their kills just
 * aren't clipped.
 *
 * Only runs on dedicated servers: in singleplayer or on a LAN world the host's own game does its usual
 * thing.
 */
public final class ClipsServer implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("Clips");
    private static final long TOKEN_MILLIS = 5 * 60_000L;
    private static final int MAX_UPLOADS_PER_PLAYER = 4;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private static final SecureRandom RANDOM = new SecureRandom();

    private static ClipsServerConfig config;
    private static MinecraftServer server;
    /** Kills each player may upload a clip of: token -> what it was. Server thread only. */
    private static final Map<UUID, Map<Integer, KillToken>> tokens = new HashMap<>();
    /** Uploads in progress per player. Server thread only; the files are written on WRITER. */
    private static final Map<UUID, Map<Integer, Upload>> uploads = new HashMap<>();
    private static ExecutorService writer;

    private record KillToken(String victim, long expires) {}

    private static final class Upload {
        final Path temp;
        final Path target;
        final long size;
        long received;
        OutputStream out; // WRITER only

        Upload(Path temp, Path target, long size) {
            this.temp = temp;
            this.target = target;
            this.size = size;
        }
    }

    @Override
    public void onInitialize() {
        ClipsPayloads.register();
        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.SERVER) return;

        config = ClipsServerConfig.load(FabricLoader.getInstance().getConfigDir());
        ServerLifecycleEvents.SERVER_STARTED.register(s -> {
            server = s;
            writer = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "Clips-upload-writer");
                t.setDaemon(true);
                return t;
            });
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> {
            for (UUID player : uploads.keySet().toArray(new UUID[0])) dropUploads(player);
            if (writer != null) writer.shutdown();
            server = null;
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> {
            ServerPlayer player = handler.getPlayer();
            if (config.clipKills && ServerPlayNetworking.canSend(player, ClipsPayloads.Hello.TYPE)) {
                ServerPlayNetworking.send(player, new ClipsPayloads.Hello(config.collectClips, config.uploadPartsPerTick));
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, s) -> {
            UUID id = handler.getPlayer().getUUID();
            tokens.remove(id);
            dropUploads(id);
        });

        ServerLivingEntityEvents.AFTER_DEATH.register(ClipsServer::onDeath);

        ServerPlayNetworking.registerGlobalReceiver(ClipsPayloads.UploadStart.TYPE, (p, ctx) -> onStart(ctx.player(), p));
        ServerPlayNetworking.registerGlobalReceiver(ClipsPayloads.UploadPart.TYPE, (p, ctx) -> onPart(ctx.player(), p));
        ServerPlayNetworking.registerGlobalReceiver(ClipsPayloads.UploadEnd.TYPE, (p, ctx) -> onEnd(ctx.player(), p));
        LOGGER.info("Clips server side ready: kills are clipped by the killers' own games{}",
                config.collectClips ? " and saved in \"montage clips\"" : "");
    }

    // ---------------------------------------------------------------- kills

    private static void onDeath(LivingEntity entity, DamageSource source) {
        if (!config.clipKills || !(entity instanceof ServerPlayer victim)) return;
        ServerPlayer killer = killerOf(victim, source);
        if (killer == null || killer == victim) return;
        if (!ServerPlayNetworking.canSend(killer, ClipsPayloads.Kill.TYPE)) return; // no Clips on their game

        long now = System.currentTimeMillis();
        Map<Integer, KillToken> mine = tokens.computeIfAbsent(killer.getUUID(), k -> new HashMap<>());
        mine.values().removeIf(t -> t.expires() < now);
        int token = RANDOM.nextInt();
        String victimName = victim.getGameProfile().name();
        mine.put(token, new KillToken(victimName, now + TOKEN_MILLIS));
        ServerPlayNetworking.send(killer, new ClipsPayloads.Kill(victim.getUUID(), victimName, token));
    }

    /** The player the game credits for the kill: whoever caused the damage, or else the last player to hurt them. */
    private static ServerPlayer killerOf(ServerPlayer victim, DamageSource source) {
        Entity cause = source.getEntity();
        if (cause instanceof ServerPlayer p) return p;
        LivingEntity credit = victim.getKillCredit();
        return credit instanceof ServerPlayer p ? p : null;
    }

    // ---------------------------------------------------------------- uploads

    private static void onStart(ServerPlayer player, ClipsPayloads.UploadStart start) {
        if (!config.collectClips) return;
        Map<Integer, KillToken> mine = tokens.get(player.getUUID());
        KillToken kill = mine == null ? null : mine.remove(start.token());
        if (kill == null || kill.expires() < System.currentTimeMillis()) return; // not a kill of theirs, or used up
        String ext = start.extension().equals("mkv") ? "mkv" : "mp4";
        if (start.size() <= 0 || start.size() > config.maxClipMegabytes * 1024L * 1024L) {
            LOGGER.warn("Refused a {} MB clip from {}: over the {} MB limit", start.size() >> 20,
                    player.getGameProfile().name(), config.maxClipMegabytes);
            return;
        }
        Map<Integer, Upload> theirs = uploads.computeIfAbsent(player.getUUID(), k -> new HashMap<>());
        if (theirs.size() >= MAX_UPLOADS_PER_PLAYER) return;

        Path dir = clipsDir().resolve(safe(player.getGameProfile().name()));
        try {
            Files.createDirectories(dir);
            if (Files.getFileStore(dir).getUsableSpace() - start.size() < config.keepFreeGigabytes * 1024L * 1024L * 1024L) {
                LOGGER.warn("Not saving {}'s kill clip: the disk is almost full", player.getGameProfile().name());
                return;
            }
        } catch (IOException e) {
            LOGGER.error("Couldn't make {}", dir, e);
            return;
        }
        String base = FILE_TIME.format(LocalDateTime.now()) + "_kill_" + safe(kill.victim());
        Path target = dir.resolve(base + "." + ext);
        for (int n = 2; Files.exists(target); n++) target = dir.resolve(base + "_" + n + "." + ext);
        Upload up = new Upload(dir.resolve(".upload-" + Integer.toHexString(start.token()) + ".part"), target, start.size());
        theirs.put(start.token(), up);
        writer.execute(() -> {
            try {
                up.out = Files.newOutputStream(up.temp);
            } catch (IOException e) {
                LOGGER.error("Couldn't write {}", up.temp, e);
            }
        });
    }

    private static void onPart(ServerPlayer player, ClipsPayloads.UploadPart part) {
        Map<Integer, Upload> theirs = uploads.get(player.getUUID());
        Upload up = theirs == null ? null : theirs.get(part.token());
        if (up == null) return;
        up.received += part.data().length;
        if (up.received > up.size) { // more than they said: drop it
            theirs.remove(part.token());
            discard(up);
            return;
        }
        byte[] data = part.data();
        writer.execute(() -> {
            try {
                if (up.out != null) up.out.write(data);
            } catch (IOException e) {
                LOGGER.error("Couldn't write {}", up.temp, e);
                closeQuietly(up);
            }
        });
    }

    private static void onEnd(ServerPlayer player, ClipsPayloads.UploadEnd end) {
        Map<Integer, Upload> theirs = uploads.get(player.getUUID());
        Upload up = theirs == null ? null : theirs.remove(end.token());
        if (up == null) return;
        if (up.received != up.size) {
            discard(up);
            return;
        }
        String name = player.getGameProfile().name();
        writer.execute(() -> {
            boolean ok = up.out != null;
            closeQuietly(up);
            try {
                if (ok) {
                    Files.move(up.temp, up.target, StandardCopyOption.ATOMIC_MOVE);
                    LOGGER.info("Saved {}'s kill clip {}", name, up.target);
                } else {
                    Files.deleteIfExists(up.temp);
                }
            } catch (IOException e) {
                LOGGER.error("Couldn't save {}", up.target, e);
            }
        });
    }

    private static void dropUploads(UUID player) {
        Map<Integer, Upload> theirs = uploads.remove(player);
        if (theirs == null) return;
        for (Iterator<Upload> it = theirs.values().iterator(); it.hasNext(); ) discard(it.next());
    }

    private static void discard(Upload up) {
        if (writer == null || writer.isShutdown()) return;
        writer.execute(() -> {
            closeQuietly(up);
            try {
                Files.deleteIfExists(up.temp);
            } catch (IOException ignored) {
            }
        });
    }

    private static void closeQuietly(Upload up) {
        try {
            if (up.out != null) up.out.close();
        } catch (IOException ignored) {
        }
        up.out = null;
    }

    /** "montage clips" in the server folder, next to the world: the montage generator reads the same layout. */
    private static Path clipsDir() {
        Path root = server != null ? server.getServerDirectory() : FabricLoader.getInstance().getGameDir();
        return root.resolve("montage clips");
    }

    private static String safe(String s) {
        String out = s.replaceAll("[^A-Za-z0-9_]", "");
        return out.isEmpty() ? "player" : out;
    }
}
