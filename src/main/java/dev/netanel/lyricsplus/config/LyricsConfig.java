package dev.netanel.lyricsplus.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** All user settings. Saved to config/lyricsplus.json. */
public final class LyricsConfig {

    public enum DisplayMode { SIDE, SUBTITLE, CENTER, WORLD, SKY }

    public enum RevealMode { LINE, WORD, KARAOKE }

    public enum SidePosition { TOP_LEFT, TOP_RIGHT, MIDDLE_LEFT, MIDDLE_RIGHT }

    public enum WorldStyle { WORDS, SCATTER, LINE, BIG }

    public enum ScatterFrom { CENTER, SIDES, BELOW, ABOVE, PLAYER }

    /** Lyric font styles. id = font json under assets/lyricsplus/font, null = vanilla. */
    public enum FontStyle {
        MINECRAFT(null, true), ROUND("round", true), BOLD("bold", true), HANDWRITTEN("handwritten", true),
        ELEGANT("elegant", true), SCRIPT("script", false), COMIC("comic", false), TALL("tall", false);

        public final String id;
        public final boolean hebrew;

        FontStyle(String id, boolean hebrew) {
            this.id = id;
            this.hebrew = hebrew;
        }
    }

    public enum PanelPosition { CENTER, LEFT, RIGHT }

    public enum WordAnimation { POP, RISE, DROP, SPIN, ZOOM, NONE }

    public enum WordColors { HIGHLIGHT, SINGLE, RAINBOW, RANDOM }

    /** Quick-pick swatches shown in the panel. */
    public static final int[] SWATCHES = {
            0xFFFFFF, 0xFFE066, 0xFFAA00, 0xFF8C42, 0xFF5555, 0xFF77C8,
            0xB57BFF, 0x7C83FF, 0x55AAFF, 0x55FFFF, 0x55FF77, 0x1ED760, 0xAAAAAA, 0x222222
    };

    public DisplayMode displayMode = DisplayMode.SIDE;
    public RevealMode revealMode = RevealMode.KARAOKE;
    public SidePosition sidePosition = SidePosition.TOP_LEFT;
    public int textColor = 0xFFFFFF;
    public boolean textRainbow = false;
    public int highlightColor = 0x1ED760;
    public boolean highlightRainbow = false;
    public float scale = 1.0f;
    /** Push the HUD down / up to make room for boss bars, effects and the action bar. */
    public int topOffset = 0;
    public int bottomOffset = 0;
    /** Delay for all songs in ms: positive = lyrics later, negative = earlier. */
    public int delayMs = 0;
    /** Extra delay remembered per song ("artist - title" -> ms). */
    public java.util.Map<String, Integer> songDelays = new java.util.HashMap<>();
    public boolean enabled = true;
    public boolean titleCard = true;
    public boolean showContextLines = true;
    public boolean background = true;
    public float backgroundOpacity = 0.45f;
    public boolean shadow = true;
    public boolean progressBar = true;
    public boolean nowPlaying = true;
    public boolean animations = true;
    public boolean instrumentalDots = true;
    public float worldDistance = 3.5f;
    public WorldStyle worldStyle = WorldStyle.WORDS;
    public boolean worldFollow = true;
    public float wordScale = 1.4f;
    public float currentWordScale = 1.3f;
    public float wordSpacing = 1.0f;
    public float worldHeight = 0.0f;
    public WordAnimation wordAnimation = WordAnimation.POP;
    public WordColors wordColors = WordColors.HIGHLIGHT;
    public float scatterSpread = 1.0f;
    public ScatterFrom scatterFrom = ScatterFrom.CENTER;
    public float scatterTilt = 15f;
    public float scatterSizeVariation = 0.3f;
    public FontStyle font = FontStyle.ROUND;
    public float skyDistance = 26f;
    public float skyHeight = 9f;
    public boolean albumArt = true;
    public boolean albumColors = false;
    public PanelPosition panelPosition = PanelPosition.CENTER;
    public boolean hideWhenPaused = true;
    public boolean seeThrough = true;
    public boolean seenIntro = false;

    // ---- persistence ----

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static LyricsConfig instance;

    public static LyricsConfig get() {
        if (instance == null) {
            instance = load();
        }
        return instance;
    }

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("lyricsplus.json");
    }

    private static LyricsConfig load() {
        try {
            Path p = path();
            if (Files.exists(p)) {
                String json = Files.readString(p, StandardCharsets.UTF_8);
                if (json.contains("\"textColor\": \"")) { // v1.0 stored colors as names; start fresh
                    return new LyricsConfig();
                }
                LyricsConfig c = GSON.fromJson(json, LyricsConfig.class);
                // Up to v2.2 "offsetMs" meant the opposite (positive = earlier).
                com.google.gson.JsonObject raw = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
                if (c != null && raw.has("offsetMs") && !raw.has("delayMs")) {
                    c.delayMs = -raw.get("offsetMs").getAsInt();
                }
                if (c != null) {
                    c.sanitize();
                    return c;
                }
            }
        } catch (Exception e) {
            // Keep a copy so the next save doesn't wipe the player's settings for good.
            try {
                if (Files.size(path()) > 0) Files.copy(path(), path().resolveSibling("lyricsplus.json.bak"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception ignored) {
            }
            System.err.println("[Lyrics Plus] Could not read config, using defaults (old file kept as lyricsplus.json.bak): " + e.getMessage());
        }
        return new LyricsConfig();
    }

    public void save() {
        try {
            Files.createDirectories(path().getParent());
            // Write a temp file first so a crash mid-save never leaves an empty config.
            Path tmp = path().resolveSibling("lyricsplus.json.tmp");
            Files.writeString(tmp, GSON.toJson(this), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                Files.move(tmp, path(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            System.err.println("[Lyrics Plus] Could not save config: " + e.getMessage());
        }
    }

    private void sanitize() {
        if (displayMode == null) displayMode = DisplayMode.SIDE;
        if (revealMode == null) revealMode = RevealMode.KARAOKE;
        if (sidePosition == null) sidePosition = SidePosition.TOP_LEFT;
        if (worldStyle == null) worldStyle = WorldStyle.WORDS;
        if (wordAnimation == null) wordAnimation = WordAnimation.POP;
        if (wordColors == null) wordColors = WordColors.HIGHLIGHT;
        if (scatterFrom == null) scatterFrom = ScatterFrom.CENTER;
        if (font == null) font = FontStyle.ROUND;
        if (panelPosition == null) panelPosition = PanelPosition.CENTER;
        skyDistance = Math.max(10f, Math.min(60f, skyDistance));
        skyHeight = Math.max(0f, Math.min(30f, skyHeight));
        scatterSpread = Math.max(0.3f, Math.min(3f, scatterSpread));
        scatterTilt = Math.max(0f, Math.min(45f, scatterTilt));
        scatterSizeVariation = Math.max(0f, Math.min(0.8f, scatterSizeVariation));
        textColor &= 0xFFFFFF;
        highlightColor &= 0xFFFFFF;
        wordScale = Math.max(0.5f, Math.min(4f, wordScale));
        currentWordScale = Math.max(1f, Math.min(2f, currentWordScale));
        wordSpacing = Math.max(0.3f, Math.min(3f, wordSpacing));
        worldHeight = Math.max(-1.5f, Math.min(1.5f, worldHeight));
        scale = Math.max(0.5f, Math.min(3.0f, scale));
        topOffset = Math.max(0, Math.min(80, topOffset));
        bottomOffset = Math.max(0, Math.min(80, bottomOffset));
        delayMs = Math.max(-5000, Math.min(5000, delayMs));
        if (songDelays == null) songDelays = new java.util.HashMap<>();
        songDelays.values().removeIf(java.util.Objects::isNull);
        backgroundOpacity = Math.max(0f, Math.min(1f, backgroundOpacity));
        worldDistance = Math.max(2f, Math.min(8f, worldDistance));
    }

    /** One-click looks. Each only changes the fields it cares about. */
    public enum Preset { SKY_SHOW, BIG_SKY, KARAOKE, MINIMAL }

    public void apply(Preset p) {
        enabled = true;
        switch (p) {
            case SKY_SHOW -> {
                displayMode = DisplayMode.SKY;
                worldStyle = WorldStyle.WORDS;
                font = FontStyle.SCRIPT;
                highlightColor = 0xB57BFF;
                highlightRainbow = false;
                textColor = 0xFFFFFF;
                textRainbow = false;
                albumColors = true;
                wordAnimation = WordAnimation.POP;
                wordColors = WordColors.HIGHLIGHT;
                worldFollow = true;
                titleCard = true;
                nowPlaying = true;
                background = false;
                shadow = true;
                animations = true;
            }
            case BIG_SKY -> {
                // The "huge words in the sky" look: one giant word at a time.
                displayMode = DisplayMode.SKY;
                worldStyle = WorldStyle.BIG;
                font = FontStyle.BOLD;
                textColor = 0xFFFFFF;
                textRainbow = false;
                highlightColor = 0xFFE066;
                highlightRainbow = false;
                albumColors = true;
                wordColors = WordColors.HIGHLIGHT;
                wordAnimation = WordAnimation.POP;
                wordScale = Math.max(wordScale, 1.8f);
                worldFollow = true;
                background = false;
                shadow = true;
                seeThrough = true;
                titleCard = true;
                nowPlaying = true;
                animations = true;
            }
            case KARAOKE -> {
                displayMode = DisplayMode.SUBTITLE;
                revealMode = RevealMode.KARAOKE;
                font = FontStyle.ROUND;
                highlightColor = 0x1ED760;
                highlightRainbow = false;
                textColor = 0xFFFFFF;
                textRainbow = false;
                albumColors = false;
                background = true;
                backgroundOpacity = 0.45f;
                scale = 1.2f;
                showContextLines = true;
                titleCard = true;
                nowPlaying = true;
                animations = true;
            }
            case MINIMAL -> {
                displayMode = DisplayMode.SIDE;
                sidePosition = SidePosition.MIDDLE_LEFT; // the server scoreboard sits on the right
                revealMode = RevealMode.LINE;
                font = FontStyle.MINECRAFT;
                textColor = 0xFFFFFF;
                textRainbow = false;
                showContextLines = false;
                titleCard = false;
                background = false;
                nowPlaying = false;
                progressBar = false;
                scale = 0.8f;
            }
        }
    }

    /** Videos can have a long intro before the song starts. */
    public static final int MAX_SONG_DELAY = 60_000;

    public int songDelay(String trackKey) {
        return trackKey == null || trackKey.isEmpty() ? 0 : songDelays.getOrDefault(trackKey, 0);
    }

    /** Nudge the current song (or everything, if no song is known) by deltaMs. */
    public void nudge(String trackKey, int deltaMs) {
        if (trackKey == null || trackKey.isEmpty()) {
            delayMs = Math.max(-5000, Math.min(5000, delayMs + deltaMs));
            return;
        }
        int v = Math.max(-MAX_SONG_DELAY, Math.min(MAX_SONG_DELAY, songDelay(trackKey) + deltaMs));
        if (v == 0) songDelays.remove(trackKey);
        else songDelays.put(trackKey, v);
    }

    public static <E extends Enum<E>> E next(E value) {
        E[] all = value.getDeclaringClass().getEnumConstants();
        return all[(value.ordinal() + 1) % all.length];
    }
}
