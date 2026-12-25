package dev.netanel.lyricsplus.backend;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lyrics kept on disk between game sessions, so a song played before shows its lyrics at once.
 * Call only from the lyrics fetch thread: it reads and writes a file.
 * Any error is treated as "not in the cache".
 */
public final class LyricsCache {
    private static final long MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000;
    private static final int MAX_ENTRIES = 500;
    private static final Gson GSON = new Gson();
    private static final Type TYPE = new TypeToken<LinkedHashMap<String, Entry>>() { }.getType();

    /** One saved song. */
    private static final class Entry {
        long t;
        boolean est;
        List<LyricsLine> lines;
    }

    private static LinkedHashMap<String, Entry> map;

    private LyricsCache() {
    }

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("lyricsplus-cache.json");
    }

    private static LinkedHashMap<String, Entry> load() {
        if (map != null) {
            return map;
        }
        map = new LinkedHashMap<>();
        try {
            Path p = path();
            if (Files.exists(p)) {
                LinkedHashMap<String, Entry> read = GSON.fromJson(Files.readString(p, StandardCharsets.UTF_8), TYPE);
                if (read != null) {
                    long now = System.currentTimeMillis();
                    for (Map.Entry<String, Entry> e : read.entrySet()) {
                        Entry v = e.getValue();
                        if (e.getKey() != null && v != null && v.lines != null && !v.lines.isEmpty()
                                && now - v.t < MAX_AGE_MS && valid(v.lines)) {
                            map.put(e.getKey(), v);
                        }
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[Lyrics Plus] Could not read the lyrics cache: " + e.getMessage());
            map.clear();
        }
        return map;
    }

    private static boolean valid(List<LyricsLine> lines) {
        for (LyricsLine l : lines) {
            if (l == null || l.getText() == null) {
                return false;
            }
        }
        return true;
    }

    public static synchronized LyricsFetcher.Result get(String key) {
        try {
            Entry e = load().get(key);
            if (e == null || System.currentTimeMillis() - e.t >= MAX_AGE_MS) {
                return null;
            }
            return new LyricsFetcher.Result(List.copyOf(e.lines), e.est, false);
        } catch (Exception ex) {
            return null;
        }
    }

    public static synchronized void put(String key, LyricsFetcher.Result result) {
        if (key == null || key.isEmpty() || result == null || result.failed() || result.lines().isEmpty()) {
            return;
        }
        try {
            LinkedHashMap<String, Entry> m = load();
            Entry e = new Entry();
            e.t = System.currentTimeMillis();
            e.est = result.estimated();
            e.lines = new ArrayList<>(result.lines());
            m.remove(key); // re-insert so the newest song is last
            m.put(key, e);
            while (m.size() > MAX_ENTRIES) {
                m.remove(m.keySet().iterator().next());
            }
            save(m);
        } catch (Exception ex) {
            System.err.println("[Lyrics Plus] Could not save the lyrics cache: " + ex.getMessage());
        }
    }

    public static synchronized void remove(String key) {
        try {
            LinkedHashMap<String, Entry> m = load();
            if (m.remove(key) != null) {
                save(m);
            }
        } catch (Exception ex) {
            System.err.println("[Lyrics Plus] Could not save the lyrics cache: " + ex.getMessage());
        }
    }

    private static void save(LinkedHashMap<String, Entry> m) throws Exception {
        Path p = path();
        Files.createDirectories(p.getParent());
        // Write a temp file first so a crash mid-save never leaves a broken cache.
        Path tmp = p.resolveSibling("lyricsplus-cache.json.tmp");
        Files.writeString(tmp, GSON.toJson(m, TYPE), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
