package dev.netanel.lyricsplus.render;

import dev.netanel.lyricsplus.LyricsEngine.Snapshot;
import dev.netanel.lyricsplus.config.LyricsConfig;
import dev.netanel.lyricsplus.config.LyricsConfig.RevealMode;
import dev.netanel.lyricsplus.backend.AlbumArt;
import dev.netanel.lyricsplus.backend.LyricsLine;
import dev.netanel.lyricsplus.backend.LyricsManager;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.resources.Identifier;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

/**
 * Turns a lyric line into one styled Component. The whole line is always a single
 * Component (one styled segment per word), so Minecraft's bidi reordering keeps
 * Hebrew/Arabic lines in the right order.
 */
public final class LineFormatter {

    /** A color choice: a fixed RGB, or an animated rainbow. */
    public record Paint(int rgb, boolean rainbow) {
        public static final Paint GRAY = new Paint(0xAAAAAA, false);

        public static Paint text(LyricsConfig cfg) {
            return new Paint(cfg.textColor, cfg.textRainbow);
        }

        public static Paint highlight(LyricsConfig cfg) {
            if (cfg.albumColors && !cfg.highlightRainbow && AlbumArt.dominant() >= 0) {
                return new Paint(AlbumArt.dominant(), false);
            }
            return new Paint(cfg.highlightColor, cfg.highlightRainbow);
        }

        public int at(int index) {
            return rainbow ? rainbowRgb(index) : rgb;
        }
    }

    private LineFormatter() {
    }

    /** Words of the current line and the time (ms) each one starts being sung. */
    public record WordTiming(String[] words, long[] starts, long singEndMs) {
        /** Index of the last word that has started, or -1. */
        public int reached(long positionMs) {
            int r = -1;
            for (int i = 0; i < starts.length; i++) {
                if (starts[i] <= positionMs) r = i;
            }
            return r;
        }
    }

    private static java.util.List<LyricsLine> paceLines;
    private static long pace = LyricsManager.DEFAULT_PACE;

    /** Letter speed of the current song, measured once per song. */
    private static long pace(Snapshot s) {
        if (s.demo() || s.estimated() || s.lines() == null) {
            return LyricsManager.DEFAULT_PACE;
        }
        if (s.lines() != paceLines) {
            paceLines = s.lines();
            pace = LyricsManager.paceMsPerChar(paceLines);
        }
        return pace;
    }

    /** Joins words that are sung too fast to read alone ("I am the"), for the one-big-word style. */
    public static WordTiming chunk(WordTiming t, long minMs, int maxChars) {
        int n = t.words().length;
        java.util.List<String> words = new java.util.ArrayList<>();
        java.util.List<Long> starts = new java.util.ArrayList<>();
        int i = 0;
        while (i < n) {
            String w = t.words()[i];
            long start = t.starts()[i];
            int next = i + 1;
            while (next < n && t.starts()[next] - start < minMs
                    && w.length() + 1 + t.words()[next].length() <= maxChars) {
                w += " " + t.words()[next++];
            }
            int last = words.size() - 1;
            if (next == n && last >= 0 && t.singEndMs() - start < minMs
                    && words.get(last).length() + 1 + w.length() <= maxChars) {
                words.set(last, words.get(last) + " " + w);
            } else {
                words.add(w);
                starts.add(start);
            }
            i = next;
        }
        return new WordTiming(words.toArray(new String[0]),
                starts.stream().mapToLong(Long::longValue).toArray(), t.singEndMs());
    }

    public static WordTiming timing(Snapshot s) {
        String text = s.line(0).trim();
        String[] words = text.isEmpty() ? new String[0] : text.split("\\s+");
        long lineLen = Math.max(1, s.lineEndMs() - s.lineStartMs());
        long singLen = Math.min(lineLen, Math.max(700, text.length() * pace(s)));
        int total = 0;
        for (String w : words) total += w.length() + 1;
        long[] starts = new long[words.length];
        int chars = 0;
        for (int i = 0; i < words.length; i++) {
            starts[i] = s.lineStartMs() + (total == 0 ? 0 : singLen * chars / total);
            chars += words[i].length() + 1;
        }
        return new WordTiming(words, starts, s.lineStartMs() + singLen);
    }

    /** Current line, styled according to the reveal mode. */
    public static Component current(Snapshot s, LyricsConfig cfg) {
        String text = s.line(0);
        if (text.isBlank()) {
            return Component.empty();
        }
        if (cfg.revealMode == RevealMode.LINE) {
            return colorize(text, Paint.text(cfg), 0);
        }

        WordTiming t = timing(s);
        int reached = Math.max(0, t.reached(s.positionMs()));
        MutableComponent out = Component.empty();
        for (int i = 0; i < t.words().length; i++) {
            boolean started = i <= reached;
            if (cfg.revealMode == RevealMode.WORD && !started) {
                break;
            }
            Paint paint = cfg.revealMode == RevealMode.KARAOKE && started ? Paint.highlight(cfg) : Paint.text(cfg);
            if (i > 0) {
                out.append(Component.literal(" "));
            }
            out.append(Component.literal(t.words()[i]).withStyle(style(paint.at(i), text)));
        }
        return out;
    }

    /** A plain context line (previous / next), always in the text color. */
    public static Component plain(String text, LyricsConfig cfg) {
        return colorize(text, Paint.text(cfg), 0);
    }

    public static Component colorize(String text, Paint paint, int seed) {
        if (!paint.rainbow()) {
            return Component.literal(text).withStyle(style(paint.rgb(), text));
        }
        MutableComponent out = Component.empty();
        String[] words = text.split(" ", -1);
        for (int i = 0; i < words.length; i++) {
            if (i > 0) {
                out.append(Component.literal(" "));
            }
            out.append(Component.literal(words[i]).withStyle(style(paint.at(seed + i), text)));
        }
        return out;
    }

    /** Color + the chosen lyrics font. */
    public static Style style(int rgb) {
        return withFont(Style.EMPTY.withColor(TextColor.fromRgb(rgb & 0xFFFFFF)), LyricsConfig.get().font);
    }

    /**
     * Color + font for a specific piece of text: if the chosen font has no Hebrew glyphs and
     * the text is Hebrew/Arabic, use the Round font so the line doesn't mix two fonts.
     */
    public static Style style(int rgb, String text) {
        LyricsConfig.FontStyle f = LyricsConfig.get().font;
        if (!f.hebrew && containsRtl(text)) {
            f = LyricsConfig.FontStyle.ROUND;
        }
        return withFont(Style.EMPTY.withColor(TextColor.fromRgb(rgb & 0xFFFFFF)), f);
    }

    public static boolean containsRtl(String text) {
        for (int i = 0; i < text.length(); i++) {
            byte d = Character.getDirectionality(text.charAt(i));
            if (d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) {
                return true;
            }
        }
        return false;
    }

    public static Style withFont(Style style, LyricsConfig.FontStyle font) {
        if (font == null || font.id == null) {
            return style;
        }
        return style.withFont(new FontDescription.Resource(Identifier.fromNamespaceAndPath("lyricsplus", font.id)));
    }

    public static int rainbowRgb(int index) {
        float hue = ((System.currentTimeMillis() % 4000L) / 4000f + index * 0.08f) % 1f;
        return hsv(hue, 0.65f, 1f);
    }

    public static int hsv(float h, float s, float v) {
        h = ((h % 1f) + 1f) % 1f;
        int i = (int) (h * 6) % 6;
        float f = h * 6 - (int) (h * 6);
        float p = v * (1 - s);
        float q = v * (1 - f * s);
        float t = v * (1 - (1 - f) * s);
        float r, g, b;
        switch (i) {
            case 0 -> { r = v; g = t; b = p; }
            case 1 -> { r = q; g = v; b = p; }
            case 2 -> { r = p; g = v; b = t; }
            case 3 -> { r = p; g = q; b = v; }
            case 4 -> { r = t; g = p; b = v; }
            default -> { r = v; g = p; b = q; }
        }
        return ((int) (r * 255) << 16) | ((int) (g * 255) << 8) | (int) (b * 255);
    }

    /**
     * Left-to-right screen order of the words of one row. Each word is drawn on its own, so this
     * does what Minecraft does for whole lines: English phrases inside Hebrew stay readable.
     */
    public static int[] visualOrder(String[] words, boolean rtl) {
        int k = words.length;
        if (k == 0) {
            return new int[0];
        }
        java.text.Bidi bidi = new java.text.Bidi(String.join(" ", words), rtl
                ? java.text.Bidi.DIRECTION_RIGHT_TO_LEFT : java.text.Bidi.DIRECTION_LEFT_TO_RIGHT);
        int len = 2 * k - 1; // words and the spaces between them
        byte[] levels = new byte[len];
        Integer[] idx = new Integer[len];
        int at = 0;
        for (int i = 0; i < k; i++) {
            int strong = 0;
            for (int c = 0; c < words[i].length(); c++) {
                if (Character.isLetterOrDigit(words[i].charAt(c))) {
                    strong = c;
                    break;
                }
            }
            levels[2 * i] = (byte) bidi.getLevelAt(at + strong);
            at += words[i].length();
            if (i + 1 < k) {
                levels[2 * i + 1] = (byte) bidi.getLevelAt(at++);
            }
        }
        for (int i = 0; i < len; i++) idx[i] = i;
        java.text.Bidi.reorderVisually(levels, 0, idx, 0, len);
        int[] out = new int[k];
        int o = 0;
        for (Integer v : idx) {
            if (v % 2 == 0) out[o++] = v / 2;
        }
        return out;
    }

    /** True if the text is written right-to-left (Hebrew, Arabic...). */
    public static boolean isRtl(String text) {
        for (int i = 0; i < text.length(); i++) {
            byte d = Character.getDirectionality(text.charAt(i));
            if (d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) {
                return true;
            }
            if (d == Character.DIRECTIONALITY_LEFT_TO_RIGHT) {
                return false;
            }
        }
        return false;
    }

    public static String time(long ms) {
        long sec = Math.max(0, ms) / 1000;
        return String.format("%d:%02d", sec / 60, sec % 60);
    }
}
