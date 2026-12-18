package dev.netanel.lyricsplus.backend;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses LRC text: several time tags per line, [offset:N], and enhanced &lt;mm:ss.xx&gt; word tags. */
public class LyricsManager {

    /**
     * Removes characters that show up as boxes or misplaced dots in game fonts: invisible
     * direction marks, zero-width spaces, and Hebrew vowel points (nikud). Hebrew punctuation stays.
     */
    public static String clean(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length());
        s.codePoints().forEach(c -> {
            if (c == 0x00A0 || c == 0x202F) {
                b.append(' ');
                return;
            }
            if (c == 0x00AD || c == 0xFEFF || (c >= 0x200B && c <= 0x200F)
                    || (c >= 0x202A && c <= 0x202E) || (c >= 0x2066 && c <= 0x2069)) {
                return;
            }
            if (c >= 0x0591 && c <= 0x05C7 && c != 0x05BE && c != 0x05C0 && c != 0x05C3 && c != 0x05C6) {
                return;
            }
            b.appendCodePoint(c);
        });
        return b.toString().replaceAll("\\s{2,}", " ").trim();
    }

    /** Singing speed used when a song does not tell us its own. */
    public static final long DEFAULT_PACE = 75;

    /** How long this song takes to sing one letter (ms), measured from its own line times. */
    public static long paceMsPerChar(List<LyricsLine> lines) {
        if (lines == null) {
            return DEFAULT_PACE;
        }
        List<Long> samples = new ArrayList<>();
        for (int i = 0; i + 1 < lines.size(); i++) {
            int len = lines.get(i).getText().trim().length();
            long gap = lines.get(i + 1).getTimeStamp() - lines.get(i).getTimeStamp();
            if (len >= 6 && gap > 0) {
                samples.add(gap / len);
            }
        }
        if (samples.size() < 5) {
            return DEFAULT_PACE;
        }
        samples.sort(null);
        // Below the middle: pauses between lines only make some samples too long.
        return Math.clamp(samples.get((int) (samples.size() * 0.4)), 55L, 220L);
    }

    /** Adds an empty line where a long solo starts and after the last line, so old words do not hang. */
    public static List<LyricsLine> addPauses(List<LyricsLine> lines) {
        long pace = paceMsPerChar(lines);
        List<LyricsLine> out = new ArrayList<>(lines.size() + 4);
        for (int i = 0; i < lines.size(); i++) {
            LyricsLine l = lines.get(i);
            out.add(l);
            String text = l.getText().trim();
            if (text.isEmpty()) {
                continue;
            }
            // Generous, so a long held note is not cut.
            long end = l.getTimeStamp() + Math.max(2500, text.length() * pace * 3 / 2) + 2500;
            if (i + 1 == lines.size() || lines.get(i + 1).getTimeStamp() - end >= 4000) {
                out.add(new LyricsLine(end, ""));
            }
        }
        return out;
    }

    private static final Pattern TIME_TAG = Pattern.compile("^\\[(\\d+):(\\d+)(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern OFFSET_TAG = Pattern.compile("^\\[offset:\\s*([+-]?\\d+)\\s*\\]$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WORD_TAG = Pattern.compile("<\\d+:\\d+(?:[.:]\\d+)?>");

    public List<LyricsLine> parseLyrics(String syncedLyrics) {
        List<LyricsLine> lyrics = new ArrayList<>();
        if (syncedLyrics == null || syncedLyrics.isBlank()) {
            return lyrics;
        }

        long offset = 0;
        for (String raw : syncedLyrics.split("\\R")) {
            Matcher off = OFFSET_TAG.matcher(raw.trim());
            if (off.matches()) {
                try {
                    offset = Long.parseLong(off.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }

        for (String raw : syncedLyrics.split("\\R")) {
            String line = raw.trim();
            List<Long> stamps = new ArrayList<>(2);
            Matcher m = TIME_TAG.matcher(line);
            try {
                while (m.find()) {
                    long minutes = Long.parseLong(m.group(1));
                    long seconds = Long.parseLong(m.group(2));
                    long ms = 0;
                    String frac = m.group(3);
                    if (frac != null) {
                        ms = switch (frac.length()) {
                            case 1 -> Long.parseLong(frac) * 100;
                            case 2 -> Long.parseLong(frac) * 10;
                            default -> Long.parseLong(frac);
                        };
                    }
                    stamps.add((minutes * 60 + seconds) * 1000 + ms);
                    line = line.substring(m.end()).trim();
                    m = TIME_TAG.matcher(line);
                }
            } catch (NumberFormatException e) {
                continue; // invalid timestamp: skip the line
            }
            if (stamps.isEmpty()) {
                continue; // metadata like [ar:..] or plain text
            }
            String text = clean(WORD_TAG.matcher(line).replaceAll(""));
            for (long ts : stamps) {
                // positive offset = lyrics come earlier
                lyrics.add(new LyricsLine(Math.max(0, ts - offset), text));
            }
        }

        lyrics.sort(Comparator.comparingLong(LyricsLine::getTimeStamp)); // stable: equal times keep file order
        return lyrics;
    }
}
