package dev.flashclips.net;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.file.Files;
import java.nio.file.Path;

/** Server settings, stored in config/clips-server.json on the server. */
public class ClipsServerConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** Tell players with Clips when they kill someone, so their game saves a clip of it from their point of view. */
    public boolean clipKills = true;
    /** Players' games send their kill clips here, into "montage clips/PLAYER" in the server folder. */
    public boolean collectClips = true;
    /** Upload speed per player, in 30 KB pieces per tick (4 = about 2.4 MB/s). */
    public int uploadPartsPerTick = 4;
    /** A clip bigger than this is refused. */
    public int maxClipMegabytes = 150;
    /** Stop taking clips when the disk has less free space than this. */
    public int keepFreeGigabytes = 2;

    public static ClipsServerConfig load(Path configDir) {
        Path file = configDir.resolve("clips-server.json");
        ClipsServerConfig config = null;
        try {
            if (Files.exists(file)) config = GSON.fromJson(Files.readString(file), ClipsServerConfig.class);
        } catch (Exception e) {
            ClipsServer.LOGGER.error("Couldn't read {}, using the defaults", file, e);
        }
        if (config == null) config = new ClipsServerConfig();
        config.uploadPartsPerTick = Math.max(1, Math.min(40, config.uploadPartsPerTick));
        try {
            Files.createDirectories(configDir);
            Files.writeString(file, GSON.toJson(config));
        } catch (Exception e) {
            ClipsServer.LOGGER.error("Couldn't write {}", file, e);
        }
        return config;
    }
}
