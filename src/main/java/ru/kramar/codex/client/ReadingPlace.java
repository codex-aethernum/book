package ru.kramar.codex.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/** Только положение интерфейса. Не читает и не записывает игровой прогресс. */
final class ReadingPlace {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FMLPaths.CONFIGDIR.get().resolve("codex-reading.json");
    private static Map<String, Place> places;

    static final class Place {
        String map = "", page = "";
        int scroll;
        boolean contents;
    }

    static String context() {
        var mc = Minecraft.getInstance();
        String world = mc.getSingleplayerServer() != null
                ? mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().toString()
                : mc.getCurrentServer() == null ? "local" : mc.getCurrentServer().ip;
        String player = mc.player == null ? "" : mc.player.getUUID().toString();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((world + "\n" + player).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static Map<String, Place> all() {
        if (places != null) return places;
        places = new HashMap<>();
        try {
            if (Files.isRegularFile(FILE)) {
                var root = com.google.gson.JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
                root.entrySet().forEach(e -> {
                    try {
                        Place p = JSON.fromJson(e.getValue(), Place.class);
                        if (p != null && p.map != null && p.page != null) places.put(e.getKey(), p);
                    } catch (RuntimeException ignored) { /* Повреждённая запись не мешает остальным мирам. */ }
                });
            }
        } catch (Exception ex) { LoggerFactory.getLogger("codex").warn("Кодекс: место чтения не загрузилось", ex); }
        return places;
    }

    static Place current() { return all().get(context()); }

    static void save(String context, String map, String page, int scroll, boolean contents) {
        Place p = new Place(); p.map = map; p.page = page; p.scroll = Math.max(0, scroll); p.contents = contents;
        all().put(context, p);
        try {
            Files.createDirectories(FILE.getParent());
            Path tmp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
            Files.writeString(tmp, JSON.toJson(places), StandardCharsets.UTF_8);
            try { Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException ex) { Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING); }
        } catch (Exception ex) { LoggerFactory.getLogger("codex").warn("Кодекс: место чтения не сохранилось", ex); }
    }
}
