package dev.flashclips;

import dev.flashclips.net.ClipsPayloads;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/**
 * The client half of Clips on a server (see dev.flashclips.net.ClipsServer). On a server with Clips:
 * the server says who you killed (so kills are spotted exactly, chat and hit guessing are switched off),
 * and if it collects clips, each saved kill clip is sent to it in small pieces in the background.
 */
public final class ServerLink {
    private static volatile boolean connected;
    private static volatile boolean collect;
    private static volatile int partsPerTick = 4;
    /** Server kills waiting for their clip to be saved: when, and the server's token. */
    private static final List<long[]> pendingKills = new ArrayList<>();
    private static final ArrayDeque<Outgoing> queue = new ArrayDeque<>();
    private static Outgoing current;
    private static int generation;

    private record Outgoing(int token, byte[] data, String extension, int generation) {}

    private ServerLink() {}

    static void register() {
        ClientPlayNetworking.registerGlobalReceiver(ClipsPayloads.Hello.TYPE, (p, ctx) -> {
            connected = true;
            collect = p.collect();
            partsPerTick = Math.max(1, Math.min(40, p.partsPerTick()));
            if (collect && FlashClips.CONFIG.sendKillClipsToServers) {
                FlashClips.message(Component.literal("This server keeps a copy of every kill clip. Yours are sent to it too (you can turn that off in the Clips settings)."),
                        ChatFormatting.GRAY);
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(ClipsPayloads.Kill.TYPE, (p, ctx) -> {
            synchronized (pendingKills) {
                pendingKills.add(new long[]{ScreenClips.nowMs(), p.token()});
            }
            KillTracker.onServerKill(p.victim(), p.victimName());
        });
    }

    /** True on a server with Clips: it reports kills, so the client doesn't guess them. */
    public static boolean serverReportsKills() {
        return connected;
    }

    static void reset() {
        connected = false;
        collect = false;
        synchronized (pendingKills) {
            pendingKills.clear();
        }
        synchronized (queue) {
            queue.clear();
            current = null;
            generation++;
        }
    }

    /** Writer thread: a clip covering [startMs, endMs] was saved. Sends it if it shows a kill the server told us about. */
    static void onClipSaved(Path file, long startMs, long endMs) {
        if (!connected || !collect || !FlashClips.CONFIG.sendKillClipsToServers) return;
        int token = 0;
        boolean found = false;
        synchronized (pendingKills) {
            for (Iterator<long[]> it = pendingKills.iterator(); it.hasNext(); ) {
                long[] k = it.next();
                if (k[0] >= startMs - 1000 && k[0] <= endMs + 1000) {
                    if (!found) token = (int) k[1];
                    found = true;
                    it.remove();
                } else if (ScreenClips.nowMs() - k[0] > 60_000) {
                    it.remove();
                }
            }
        }
        if (!found) return;
        try {
            byte[] data = Files.readAllBytes(file);
            String name = file.getFileName().toString();
            String ext = name.endsWith(".mkv") ? "mkv" : "mp4";
            synchronized (queue) {
                queue.add(new Outgoing(token, data, ext, generation));
            }
        } catch (Exception e) {
            FlashClips.LOGGER.warn("Couldn't read {} to send it to the server", file, e);
        }
    }

    private static int sent;

    /** Main thread, every tick: send a few pieces of the clip being uploaded. */
    static void tick() {
        if (!connected) return;
        Outgoing up;
        synchronized (queue) {
            if (current == null) {
                current = queue.poll();
                if (current == null) return;
                if (current.generation() != generation) {
                    current = null;
                    return;
                }
                sent = 0;
                ClientPlayNetworking.send(new ClipsPayloads.UploadStart(current.token(), current.data().length, current.extension()));
            }
            up = current;
        }
        byte[] data = up.data();
        for (int i = 0; i < partsPerTick && sent < data.length; i++) {
            int end = Math.min(data.length, sent + ClipsPayloads.PART_BYTES);
            ClientPlayNetworking.send(new ClipsPayloads.UploadPart(up.token(), Arrays.copyOfRange(data, sent, end)));
            sent = end;
        }
        if (sent >= data.length) {
            ClientPlayNetworking.send(new ClipsPayloads.UploadEnd(up.token()));
            synchronized (queue) {
                if (current == up) current = null;
            }
        }
    }
}
