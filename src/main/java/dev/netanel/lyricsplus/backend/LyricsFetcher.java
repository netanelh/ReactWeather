package dev.netanel.lyricsplus.backend;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds lyrics on LRCLIB, trying hard: exact match, field search, free-text search and
 * YouTube-style "Artist - Song (Official Video)" cleanup. Synced lyrics win; if a song only
 * has plain lyrics, they are spread over the song with estimated timing.
 */
public final class LyricsFetcher {

    /** failed = nothing could be checked (network down, rate limited): worth retrying later. */
    public record Result(List<LyricsLine> lines, boolean estimated, boolean failed) {
        public static final Result NONE = new Result(List.of(), false, false);
        public static final Result FAILED = new Result(List.of(), false, true);
    }

    // per-fetch bookkeeping (fetch() only runs on the single fetch thread)
    private int answered;
    private boolean transientError;
    /** Set when the server can't be reached or asks us to slow down: stop this lookup at once. */
    private boolean abort;

    static final String USER_AGENT = "LyricsPlus/" + net.fabricmc.loader.api.FabricLoader.getInstance()
            .getModContainer("lyricsplus").map(c -> c.getMetadata().getVersion().getFriendlyString())
            .orElse("dev") + " (Minecraft Fabric mod)";

    /** " - Live", " - Acoustic 2011", ' - From "Movie"': says which version it is, not the song name. */
    private static final java.util.regex.Pattern VERSION_SUFFIX = java.util.regex.Pattern.compile(
            "\\s+[-–—]\\s+(?:(?:live|acoustic|demo|unplugged|bonus track|לייב|הופעה חיה|בהופעה|אקוסטי)"
                    + "|live (?:at|from|in|on|session|\\d{4}).*|(?:acoustic|demo) \\d{4}|from [\"“'‘].*)$",
            java.util.regex.Pattern.CASE_INSENSITIVE);
    /** A dash followed by one of these is not an "Artist - Song" title. */
    private static final Set<String> VERSION_WORDS = Set.of(
            "live", "acoustic", "demo", "instrumental", "karaoke", "אינסטרומנטלי", "קריוקי");

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .build();
    private final LyricsManager parser = new LyricsManager();

    public Result fetch(String artist, String title, String album, long durationSec) {
        return fetch(artist, title, album, durationSec, () -> false);
    }

    /** cancelled is checked before every request, so skipping songs never queues up stale lookups. */
    public Result fetch(String artist, String title, String album, long durationSec,
                        java.util.function.BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            return Result.FAILED;
        }
        answered = 0;
        transientError = false;
        abort = false;
        // Music videos are often longer than the song itself (intro, outro), so allow more slack.
        String lowArtist = artist.toLowerCase(java.util.Locale.ROOT);
        boolean video = !cleanTitle(title).equals(title) || indexOfDash(title) > 0
                || lowArtist.endsWith("vevo") || lowArtist.endsWith("- topic");
        // A live version has its own timing, so it gets no extra slack.
        long maxDiff = video && !VERSION_SUFFIX.matcher(title).find() ? 20 : 8;
        String plainFallback = null;

        // 1. exact match (also tried as "Artist - Song" split out of a YouTube title)
        List<String[]> exacts = new ArrayList<>();
        exacts.add(new String[]{artist, title, album});
        String ctitle = cleanTitle(title);
        int ydash = splitDash(ctitle);
        if (ydash > 0) {
            String yArtist = ctitle.substring(0, ydash).trim();
            String yTitle = ctitle.substring(ydash + 3).trim();
            if (!yArtist.isEmpty() && !yTitle.isEmpty()) exacts.add(new String[]{yArtist, yTitle, null});
        }
        for (int ei = 0; ei < exacts.size(); ei++) {
        String[] ex = exacts.get(ei);
        if (cancelled.getAsBoolean() || abort) {
            return Result.FAILED;
        }
        try {
            JsonObject exact = getObject(exactUrl(ex[0], ex[1], ex[2],
                    ei == 0 ? durationSec : 0)); // a video's length rarely matches the song's
            if (exact != null) {
                if (exact.has("instrumental") && !exact.get("instrumental").isJsonNull()
                        && exact.get("instrumental").getAsBoolean()) {
                    return new Result(List.of(new LyricsLine(0, "")), false, false); // shows the ♪ dots
                }
                String synced = field(exact, "syncedLyrics");
                if (synced != null) {
                    return synced(synced);
                }
                if (plainFallback == null) plainFallback = field(exact, "plainLyrics");
            }
        } catch (Exception e) {
            System.err.println("[Lyrics Plus] exact lookup failed: " + e.getMessage());
        }
        }

        // 2. searches, best guesses first
        String titleOnly = titleOnlyQuery(title);
        String titleOnlyUrl = textSearch(titleOnly);
        String wantTitle = norm(titleOnly);
        String wantFull = norm(cleanTitle(title));
        Set<String> artists = artistCandidates(artist, title);
        for (String url : searchUrls(artist, title)) {
            if (cancelled.getAsBoolean() || abort) {
                return Result.FAILED;
            }
            // A title-only search can return any song with that name: insist the title matches.
            boolean needMatch = url.equals(titleOnlyUrl) && !wantTitle.isEmpty();
            // A free-text search can return another song by the same artist: the title must match too.
            boolean loose = url.startsWith("https://lrclib.net/api/search?q=") && !wantFull.isEmpty();
            try {
                JsonArray results = getArray(url);
                if (results == null) {
                    continue;
                }
                JsonObject bestSynced = null;
                long bestDiff = Long.MAX_VALUE;
                for (JsonElement el : results) {
                    if (!el.isJsonObject()) continue;
                    JsonObject o = el.getAsJsonObject();
                    if (needMatch && !titleMatches(wantTitle, field(o, "trackName"))) continue;
                    if (needMatch && !artistMatches(artists, field(o, "artistName"))
                            && !sameSongOtherScript(o, artist, wantTitle, durationSec)) continue;
                    if (loose && !titleMatches(wantFull, field(o, "trackName"))
                            && (wantTitle.isEmpty() || !titleMatches(wantTitle, field(o, "trackName")))) continue;
                    if (field(o, "syncedLyrics") != null) {
                        long diff = durationSec > 0 && o.has("duration") && !o.get("duration").isJsonNull()
                                ? Math.abs(Math.round(o.get("duration").getAsDouble()) - durationSec) : 0;
                        if (diff < bestDiff) {
                            bestDiff = diff;
                            bestSynced = o;
                        }
                    } else if (plainFallback == null) {
                        plainFallback = field(o, "plainLyrics");
                    }
                }
                // Accept a synced version only if its length roughly matches the song.
                if (bestSynced != null && (durationSec <= 0 || bestDiff <= maxDiff)) {
                    return synced(field(bestSynced, "syncedLyrics"));
                }
                if (bestSynced != null && plainFallback == null) {
                    plainFallback = stripTimestamps(field(bestSynced, "syncedLyrics"));
                }
            } catch (Exception e) {
                System.err.println("[Lyrics Plus] search failed: " + e.getMessage());
            }
        }

        if (abort) {
            return Result.FAILED; // retried later, with backoff
        }
        // 3. plain lyrics with estimated timing
        if (plainFallback != null) {
            List<LyricsLine> est = estimate(plainFallback, durationSec);
            if (!est.isEmpty()) {
                return new Result(est, true, false);
            }
        }
        // Any timeout / rate limit means we never got a full answer: let the engine retry later
        // instead of caching "not found" for the whole session.
        return transientError ? Result.FAILED : Result.NONE;
    }

    private Result synced(String lrc) {
        List<LyricsLine> lines = LyricsManager.addPauses(parser.parseLyrics(lrc));
        return lines.isEmpty() ? Result.NONE : new Result(lines, false, false);
    }

    // ------------------------------------------------------------------ query building

    private static String exactUrl(String artist, String title, String album, long durationSec) {
        StringBuilder url = new StringBuilder("https://lrclib.net/api/get?artist_name=").append(enc(artist))
                .append("&track_name=").append(enc(title));
        if (album != null && !album.isBlank()) url.append("&album_name=").append(enc(album));
        if (durationSec > 0) url.append("&duration=").append(durationSec);
        return url.toString();
    }

    private static List<String> searchUrls(String artist, String title) {
        Set<String> urls = new LinkedHashSet<>();
        String cleanArtist = cleanArtist(artist);
        String cleanTitle = cleanTitle(title);

        // YouTube style: "Artist - Song (Official Video)"
        String ytArtist = null;
        String ytTitle = null;
        int dash = splitDash(cleanTitle);
        if (dash > 0) {
            ytArtist = cleanTitle.substring(0, dash).trim();
            ytTitle = cleanTitle.substring(dash + 3).trim();
        }

        // With no artist a field search is a title-only search with no artist check: skip it.
        if (!cleanArtist.isBlank()) {
            urls.add(fieldSearch(cleanArtist, cleanTitle));
            String primary = primaryArtist(cleanArtist);
            if (!primary.isEmpty() && !primary.equals(cleanArtist)) {
                urls.add(fieldSearch(primary, cleanTitle)); // "A & B" / "A x B" / "A feat. B" -> "A"
            }
        }
        if (ytArtist != null && !ytTitle.isEmpty()) {
            urls.add(fieldSearch(ytArtist, ytTitle));
            urls.add(fieldSearch(ytTitle, ytArtist)); // Israeli uploads often use "Song - Artist"
            urls.add(textSearch(ytArtist + " " + ytTitle));
        }
        urls.add(textSearch(cleanArtist + " " + cleanTitle));
        urls.add(textSearch(titleOnlyQuery(title)));
        return new ArrayList<>(urls);
    }

    /** The song name alone, used for the last-resort title-only search. */
    private static String titleOnlyQuery(String title) {
        String cleanTitle = cleanTitle(title);
        int dash = splitDash(cleanTitle);
        if (dash > 0) {
            String ytTitle = cleanTitle.substring(dash + 3).trim();
            if (!ytTitle.isEmpty()) return ytTitle;
        }
        return cleanTitle;
    }

    /** Lowercase, no Hebrew vowel points, letters and digits only. */
    static String norm(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        s.toLowerCase(java.util.Locale.ROOT).codePoints().forEach(c -> {
            if (c >= 0x0591 && c <= 0x05C7) return;
            if (Character.isLetterOrDigit(c)) b.appendCodePoint(c);
        });
        return b.toString();
    }

    private static boolean titleMatches(String wantNorm, String trackName) {
        String got = norm(trackName);
        return !got.isEmpty() && (got.contains(wantNorm) || wantNorm.contains(got));
    }

    /** Every name that may be the artist: the player's artist and both halves of "Artist - Song". */
    static Set<String> artistCandidates(String artist, String title) {
        Set<String> out = new LinkedHashSet<>();
        out.add(norm(cleanArtist(artist)));
        out.add(norm(primaryArtist(cleanArtist(artist))));
        String t = cleanTitle(title);
        int dash = splitDash(t);
        if (dash > 0) {
            out.add(norm(t.substring(0, dash)));
            out.add(norm(t.substring(dash + 3)));
        }
        out.remove("");
        return out;
    }

    static boolean artistMatches(Set<String> candidates, String artistName) {
        String got = norm(artistName);
        if (got.isEmpty()) return false;
        for (String c : candidates) {
            if (got.equals(c) || (Math.min(got.length(), c.length()) >= 3 && (got.contains(c) || c.contains(got)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The artist name differs, but it may only be written in other letters ("Omer Adam" / "עומר אדם").
     * Accept that only for synced lyrics with the very same title and length.
     */
    private static boolean sameSongOtherScript(JsonObject o, String artist, String wantTitle, long durationSec) {
        if (field(o, "syncedLyrics") == null || !norm(field(o, "trackName")).equals(wantTitle)
                || durationSec <= 0 || !o.has("duration") || o.get("duration").isJsonNull()
                || Math.abs(Math.round(o.get("duration").getAsDouble()) - durationSec) > 2) {
            return false;
        }
        String got = field(o, "artistName");
        return artist.isBlank() || hasHebrew(artist) != hasHebrew(got == null ? "" : got);
    }

    private static boolean hasHebrew(String s) {
        return s.codePoints().anyMatch(c -> c >= 0x0590 && c <= 0x05FF);
    }

    private static String fieldSearch(String artist, String title) {
        return "https://lrclib.net/api/search?artist_name=" + enc(artist) + "&track_name=" + enc(title);
    }

    private static String textSearch(String q) {
        return "https://lrclib.net/api/search?q=" + enc(q.trim());
    }

    private static int indexOfDash(String s) {
        for (String d : new String[]{" - ", " – ", " — ", " | "}) {
            int i = s.indexOf(d);
            if (i > 0) return i;
        }
        return -1;
    }

    /** Like indexOfDash, but "Song - Instrumental" is not an "Artist - Song" title. */
    private static int splitDash(String s) {
        int i = indexOfDash(s);
        return i > 0 && VERSION_WORDS.contains(norm(s.substring(i + 3))) ? -1 : i;
    }

    /** "Song (feat. X) [Official Music Video] - Remastered 2011 | HD" -> "Song" */
    static String cleanTitle(String title) {
        String t = title;
        t = t.replaceAll("(?i)[(\\[](feat\\.?|ft\\.?|with|prod\\.?|מארח|מארחת|מארחים|בהשתתפות)(?!\\p{L})[^)\\]]*[)\\]]", "");
        // Whole words only, so "(Alive)" or "(Deliver Me)" stay part of the title.
        t = t.replaceAll("(?i)[(\\[][^)\\]]*\\b(official|video|audio|lyrics?|visuali[sz]er|clip|hd|4k|hq|live|remaster\\w*|mv|m/v)\\b[^)\\]]*[)\\]]", "");
        t = t.replaceAll("[(\\[][^)\\]]*(קליפ|רשמי|מילים|לייב|הופעה|אודיו)[^)\\]]*[)\\]]", "");
        t = VERSION_SUFFIX.matcher(t).replaceAll("");
        t = t.replaceAll("(?i)\\s+-\\s+[^-]*(remaster|version|edit|mix)[^-]*$", "");
        t = t.replaceAll("(?i)\\b(official (music )?video|official audio|lyric video|lyrics|hd|4k)\\b", "");
        t = t.replaceAll("(?i)\\s+(feat\\.?|ft\\.?)\\s+.*$", "");
        // \\b ignores Hebrew letters, so match the Hebrew "official clip" by spaces instead.
        t = t.replaceAll("(?:^|\\s)(הקליפ הרשמי|קליפ רשמי)(?=\\s|$)", " ");
        t = t.replaceAll("\\s{2,}", " ").replaceAll("[\\s|\\-–—]+$", "").replaceAll("^[\\s|\\-–—]+", "").trim();
        return t.isEmpty() ? title : t;
    }

    /** "A & B", "A x B", "A feat. B" -> "A" (only used as an extra search, never replaces the artist). */
    static String primaryArtist(String a) {
        String[] parts = a.split("(?i)\\s+(?:&|x|feat\\.?|ft\\.?)\\s+");
        return parts.length == 0 ? a : parts[0].trim();
    }

    /** "ArtistVEVO", "Artist - Topic", "Artist Official" -> "Artist" */
    static String cleanArtist(String artist) {
        String a = artist.replaceAll("(?i)vevo$", "").replaceAll("(?i)\\s*-\\s*topic$", "")
                .replaceAll("(?i)\\s+official$", "").trim();
        int comma = a.indexOf(", ");
        if (comma > 0) a = a.substring(0, comma); // "A, B" -> "A"
        return a.isEmpty() ? artist : a;
    }

    // ------------------------------------------------------------------ estimated timing

    /** Spread plain lines over the song, longer lines get more time, blank lines are pauses. */
    static List<LyricsLine> estimate(String plain, long durationSec) {
        String[] raw = plain.split("\\R");
        List<String> lines = new ArrayList<>();
        for (String l : raw) {
            String t = LyricsManager.clean(l);
            if (t.startsWith("[") && t.endsWith("]")) continue; // [Chorus] etc.
            if (t.isEmpty() && (lines.isEmpty() || lines.getLast().isEmpty())) continue;
            lines.add(t);
        }
        while (!lines.isEmpty() && lines.getLast().isEmpty()) lines.removeLast();
        if (lines.isEmpty()) return List.of();

        long durMs = (durationSec > 0 ? durationSec : 210) * 1000L;
        long start = Math.max(6000, durMs * 8 / 100);
        long end = durMs - Math.max(6000, durMs * 6 / 100);
        if (end <= start) end = start + 1000L * lines.size();

        double total = 0;
        double[] w = new double[lines.size()];
        for (int i = 0; i < w.length; i++) {
            w[i] = lines.get(i).isEmpty() ? 18 : lines.get(i).length() + 10;
            total += w[i];
        }
        List<LyricsLine> out = new ArrayList<>();
        out.add(new LyricsLine(0, ""));
        double acc = 0;
        for (int i = 0; i < w.length; i++) {
            long ts = start + Math.round((end - start) * (acc / total));
            out.add(new LyricsLine(ts, lines.get(i)));
            acc += w[i];
        }
        return out;
    }

    private static String stripTimestamps(String lrc) {
        return lrc == null ? null : lrc.replaceAll("(?m)^\\s*(\\[[0-9:.]+\\])+\\s*", "")
                .replaceAll("<\\d+:\\d+(?:\\.\\d+)?>", "");
    }

    // ------------------------------------------------------------------ http

    private JsonObject getObject(String url) throws Exception {
        String body = get(url);
        if (body == null) return null;
        JsonElement el = JsonParser.parseString(body);
        return el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private JsonArray getArray(String url) throws Exception {
        String body = get(url);
        if (body == null) return null;
        JsonElement el = JsonParser.parseString(body);
        return el.isJsonArray() ? el.getAsJsonArray() : null;
    }

    private String get(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", USER_AGENT)
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            transientError = true;
            if (e instanceof java.net.ConnectException || e instanceof java.net.http.HttpConnectTimeoutException) {
                abort = true; // offline: the next requests would fail the same way
            }
            throw e;
        }
        int code = response.statusCode();
        if (code == 200 || code == 404) {
            answered++;
        } else if (code == 429) {
            transientError = true;
            abort = true; // rate limited: more requests now only make it worse
        } else if (code >= 500) {
            transientError = true;
        }
        return code == 200 ? response.body() : null;
    }

    private static String field(JsonObject json, String name) {
        if (!json.has(name) || json.get(name).isJsonNull()) return null;
        String s = json.get(name).getAsString();
        return s.isBlank() ? null : s;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }
}
