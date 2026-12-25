package dev.netanel.lyricsplus.render;

import com.mojang.math.Transformation;
import dev.netanel.lyricsplus.LyricsEngine.Snapshot;
import dev.netanel.lyricsplus.LyricsEngine.Status;
import dev.netanel.lyricsplus.config.LyricsConfig;
import dev.netanel.lyricsplus.config.LyricsConfig.DisplayMode;
import dev.netanel.lyricsplus.config.LyricsConfig.WorldStyle;
import dev.netanel.lyricsplus.mixin.DisplayAccessor;
import dev.netanel.lyricsplus.mixin.TextDisplayAccessor;
import dev.netanel.lyricsplus.render.LineFormatter.Paint;
import dev.netanel.lyricsplus.render.LineFormatter.WordTiming;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Brightness;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * "Floating in the world" mode. Each word (or the whole line) is a client-only text
 * display entity in front of the player. Words pop in as they are sung, can follow the
 * player, and float away when the line ends.
 */
public final class WorldLyrics {

    /** Text displays render at 1/40 block per font pixel. */
    private static final float PX = 0.025f;
    private static final int RETIRE_TICKS = 14;
    private static final int[] RANDOM_PALETTE = {
            0xFF5555, 0xFFAA00, 0xFFE066, 0x55FF77, 0x55FFFF, 0x55AAFF, 0xB57BFF, 0xFF77C8
    };
    private static int nextId = -1_900_000;

    private static final class Piece {
        final Display.TextDisplay entity;
        final float lateral; // blocks along the line, from its center
        final float row;     // blocks below the first row
        final float depth;   // blocks toward (-) or away from (+) the player
        final float tilt;    // radians, scatter mode only
        final float sizeMul;
        final int index;
        int age;
        int retiredAge = -1;
        Vec3 base;  // where it was last placed, so a finished line stays there
        Vec3 right;

        Piece(Display.TextDisplay entity, float lateral, float row, int index) {
            this(entity, lateral, row, 0f, 0f, 1f, index);
        }

        Piece(Display.TextDisplay entity, float lateral, float row, float depth, float tilt, float sizeMul, int index) {
            this.entity = entity;
            this.lateral = lateral;
            this.row = row;
            this.depth = depth;
            this.tilt = tilt;
            this.sizeMul = sizeMul;
            this.index = index;
        }
    }

    /** Layout of the current line, computed once when the line starts. */
    private static String lineKey = "";
    private static String[] words = new String[0];
    private static float[] laterals = new float[0];
    private static float[] rows = new float[0];
    private static float[] depths = new float[0];
    private static float[] tilts = new float[0];
    private static float[] sizes = new float[0];
    private static boolean scatter;
    private static Piece[] spawned = new Piece[0];
    private static Vec3 fixedBase;
    private static Vec3 fixedRight;
    private static final List<Piece> retiring = new ArrayList<>();
    private static ClientLevel lastLevel;
    private static final double FOLLOW_SMOOTHING = 0.18;
    private static Vec3 smoothBase;
    private static Vec3 smoothRight;
    /** Last transformation sent per entity id, so unchanged words are left alone (no jitter). */
    private static final java.util.Map<Integer, float[]> lastTransform = new java.util.HashMap<>();
    private static long lastPlayingAt = System.currentTimeMillis();

    private WorldLyrics() {
    }

    public static void tick(Snapshot s) {
        Minecraft mc = Minecraft.getInstance();
        LyricsConfig cfg = LyricsConfig.get();
        ClientLevel level = mc.level;
        Player player = mc.player;

        if (s.playing() || s.demo()) {
            lastPlayingAt = System.currentTimeMillis();
        }
        boolean pausedLong = cfg.hideWhenPaused && System.currentTimeMillis() - lastPlayingAt > 3000;
        boolean active = cfg.enabled && !mc.gui.hud.isHidden() && !pausedLong
                && (cfg.displayMode == DisplayMode.WORLD || cfg.displayMode == DisplayMode.SKY)
                && level != null && player != null && s.status() != Status.NO_PLAYER && s.status() != Status.AD;
        if (!active) {
            clearAll();
            return;
        }
        if (level != lastLevel) { // world changed: old entities are gone with it
            lastLevel = level;
            spawned = new Piece[0];
            retiring.clear();
            card.clear();
            cardKey = "";
            lineKey = "";
            smoothBase = null;
            lastTransform.clear();
        }

        boolean realLine = s.status() == Status.READY && s.hasLine() && !s.instrumental();
        boolean wordMode = realLine && cfg.worldStyle != WorldStyle.LINE;
        String key = s.title() + "|" + s.index() + "|" + s.status() + "|" + wordMode + cfg.worldStyle + "|" + (realLine ? "" : s.instrumental())
                + "|" + cfg.displayMode + "|" + cfg.wordScale + "|" + cfg.wordSpacing + "|" + dist(cfg);

        if (!key.equals(lineKey)) {
            lineKey = key;
            retireCurrent();
            layout(s, cfg, wordMode, player);
        }

        Vec3 base;
        Vec3 right;
        if (cfg.worldFollow) {
            // Glide after the player instead of snapping every tick (snapping looks like shaking).
            Vec3 target = anchor(player, cfg);
            Vec3 targetRight = rightOf(player);
            if (smoothBase == null || smoothBase.distanceTo(target) > dist(cfg) * 2 + 4) {
                smoothBase = target;
                smoothRight = targetRight;
            } else {
                smoothBase = smoothBase.add(target.subtract(smoothBase).scale(FOLLOW_SMOOTHING));
                Vec3 r = smoothRight.add(targetRight.subtract(smoothRight).scale(FOLLOW_SMOOTHING));
                smoothRight = r.lengthSqr() < 1.0E-4 ? targetRight : r.normalize();
            }
            base = smoothBase;
            right = smoothRight;
        } else {
            base = fixedBase;
            right = fixedRight;
        }
        if (!cfg.worldFollow && base.distanceTo(anchor(player, cfg)) > dist(cfg) * 1.5 + 6) {
            fixedBase = anchor(player, cfg); // walked away: bring the line back
            fixedRight = rightOf(player);
            base = fixedBase;
            right = fixedRight;
        }

        tickCard(s, cfg, level, base, right);
        if (wordMode) {
            tickWords(s, cfg, level, base, right);
        } else {
            tickLine(s, cfg, level, base, right);
        }
        tickRetiring(cfg, level, base, right);
    }

    // ------------------------------------------------------------------ layout

    /** Word times; "One big word" joins very short words so each one stays long enough to read. */
    private static WordTiming wordTiming(Snapshot s, LyricsConfig cfg) {
        WordTiming t = LineFormatter.timing(s);
        return cfg.worldStyle == WorldStyle.BIG ? LineFormatter.chunk(t, 380, 12) : t;
    }

    private static void layout(Snapshot s, LyricsConfig cfg, boolean wordMode, Player player) {
        scatter = wordMode && cfg.worldStyle == WorldStyle.SCATTER;
        fixedBase = anchor(player, cfg);
        fixedRight = rightOf(player);
        var font = Minecraft.getInstance().font;

        if (!wordMode) {
            words = new String[]{""};
            laterals = new float[]{0f};
            rows = new float[]{0f};
            spawned = new Piece[1];
            return;
        }

        WordTiming t = wordTiming(s, cfg);
        words = t.words();
        int n = words.length;
        laterals = new float[n];
        rows = new float[n];
        depths = new float[n];
        tilts = new float[n];
        sizes = new float[n];
        java.util.Arrays.fill(sizes, 1f);
        spawned = new Piece[n];
        if (scatter) {
            scatterLayout(s, cfg, n);
            return;
        }

        float scale = wscale(cfg);
        float space = font.width(" ") * PX * scale * 1.6f * cfg.wordSpacing;
        float maxRow = Math.max(2.5f, dist(cfg) * 1.3f);
        if (cfg.worldStyle == WorldStyle.BIG) {
            // One huge word at a time, centered, as wide as the row allows, slightly tilted.
            java.util.Random rnd = new java.util.Random((s.title() + "#" + s.index()).hashCode());
            for (int i = 0; i < n; i++) {
                tilts[i] = (float) Math.toRadians((rnd.nextFloat() * 2f - 1f) * 6f);
                sizes[i] = Math.min(2.4f, maxRow / Math.max(0.01f, font.width(words[i]) * PX * scale));
            }
            return;
        }
        float rowHeight = font.lineHeight * PX * scale * 1.35f;
        boolean rtl = LineFormatter.isRtl(s.line(0));

        // Greedy wrap into rows, then center each row.
        List<int[]> rowRanges = new ArrayList<>();
        float[] widths = new float[n];
        int start = 0;
        float rowW = 0;
        for (int i = 0; i < n; i++) {
            widths[i] = font.width(words[i]) * PX * scale;
            float add = (i == start ? 0 : space) + widths[i];
            if (i > start && rowW + add > maxRow) {
                rowRanges.add(new int[]{start, i});
                start = i;
                rowW = widths[i];
            } else {
                rowW += add;
            }
        }
        if (n > 0) rowRanges.add(new int[]{start, n});

        float totalRows = rowRanges.size();
        for (int r = 0; r < rowRanges.size(); r++) {
            int a = rowRanges.get(r)[0], b = rowRanges.get(r)[1];
            float w = 0;
            for (int i = a; i < b; i++) w += widths[i] + (i > a ? space : 0);
            float cursor = -w / 2f;
            for (int v : LineFormatter.visualOrder(java.util.Arrays.copyOfRange(words, a, b), rtl)) {
                int i = a + v;
                laterals[i] = cursor + widths[i] / 2f;
                rows[i] = (r - (totalRows - 1) / 2f) * rowHeight;
                cursor += widths[i] + space;
            }
        }
    }

    /** Random, non-overlapping spots in front of the player, stable for the whole line. */
    private static void scatterLayout(Snapshot s, LyricsConfig cfg, int n) {
        java.util.Random rnd = new java.util.Random((s.title() + "#" + s.index()).hashCode());
        // Tighter cloud: about a quarter of the distance sideways, an eighth up/down.
        float spreadX = cfg.scatterSpread * dist(cfg) * 0.25f;
        float spreadY = cfg.scatterSpread * dist(cfg) * 0.12f;
        float minGap = 0.35f * wscale(cfg);
        spreadX *= 1f; // distances already scale with dist(cfg)
        for (int i = 0; i < n; i++) {
            float bx = 0, by = 0;
            for (int attempt = 0; attempt < 14; attempt++) {
                bx = (rnd.nextFloat() * 2f - 1f) * spreadX;
                by = (rnd.nextFloat() * 2f - 1f) * spreadY;
                boolean ok = true;
                for (int j = 0; j < i; j++) {
                    float dx = (bx - laterals[j]) * 0.6f; // words are wide: horizontal gaps matter less
                    float dy = by + rows[j];
                    if (dx * dx + dy * dy < minGap * minGap) {
                        ok = false;
                        break;
                    }
                }
                if (ok) break;
            }
            laterals[i] = bx;
            rows[i] = -by;
            depths[i] = (rnd.nextFloat() * 2f - 1f) * 0.25f * cfg.scatterSpread * factor(cfg);
            tilts[i] = (float) Math.toRadians((rnd.nextFloat() * 2f - 1f) * cfg.scatterTilt);
            sizes[i] = 1f + (rnd.nextFloat() * 2f - 1f) * cfg.scatterSizeVariation;
        }
    }

    // ------------------------------------------------------------------ ticking

    private static void tickWords(Snapshot s, LyricsConfig cfg, ClientLevel level, Vec3 base, Vec3 right) {
        WordTiming t = wordTiming(s, cfg);
        int reached = t.reached(s.positionMs());
        boolean lineSung = s.positionMs() >= t.singEndMs();
        boolean big = cfg.worldStyle == WorldStyle.BIG;

        for (int i = 0; i < spawned.length && i < t.words().length; i++) {
            if (big && spawned[i] != null && reached >= 0 && i != reached) {
                // "One big word": the previous word floats away when the next one is sung.
                spawned[i].retiredAge = spawned[i].age;
                retiring.add(spawned[i]);
                spawned[i] = null;
                continue;
            }
            if (spawned[i] == null && (big ? i == reached : i <= reached)) {
                spawned[i] = new Piece(spawn(level, base), laterals[i], rows[i], depths[i], tilts[i], sizes[i], i);
            }
            Piece p = spawned[i];
            if (p == null) continue;
            p.age++;

            boolean current = i == reached && !lineSung;
            Paint paint = switch (cfg.wordColors) {
                case SINGLE -> Paint.text(cfg);
                case HIGHLIGHT -> current ? Paint.highlight(cfg) : Paint.text(cfg);
                case RAINBOW -> new Paint(0, true);
                case RANDOM -> new Paint(RANDOM_PALETTE[Math.floorMod(words[i].hashCode() + i, RANDOM_PALETTE.length)], false);
            };
            Component c = Component.literal(t.words()[i]).withStyle(LineFormatter.style(paint.at(i), s.line(0)));
            float size = wscale(cfg) * p.sizeMul * (current && !big ? cfg.currentWordScale : 1f);
            apply(p, c, cfg, base, right, size, 0f, 255);
        }
    }

    private static void tickLine(Snapshot s, LyricsConfig cfg, ClientLevel level, Vec3 base, Vec3 right) {
        Component text = HudRenderer.currentComponent(s, cfg);
        if (text.getString().isBlank()) {
            retireCurrent(); // e.g. "not found" message timed out
            return;
        }
        if (spawned.length == 0) {
            spawned = new Piece[1];
        }
        if (spawned[0] == null) {
            spawned[0] = new Piece(spawn(level, base), 0f, 0f, 0);
        }
        Piece p = spawned[0];
        p.age++;
        apply(p, text, cfg, base, right, wscale(cfg) * 0.8f, 0f, 255);
    }

    private static final List<Piece> card = new ArrayList<>();
    private static String cardKey = "";

    /** Big song title in the world when a track starts: title, a line, the artist. */
    private static void tickCard(Snapshot s, LyricsConfig cfg, ClientLevel level, Vec3 base, Vec3 right) {
        String key = s.title() + "|" + s.artist();
        boolean show = cfg.titleCard && !s.title().isBlank() && s.msSinceTrackChange() < 4500;
        if (!show || !key.equals(cardKey)) {
            for (Piece p : card) {
                p.retiredAge = p.age;
                retiring.add(p);
            }
            card.clear();
            if (!show) {
                return;
            }
        }
        float f = wscale(cfg);
        if (card.isEmpty()) {
            cardKey = key;
            Paint hl = Paint.highlight(cfg);
            float top = -0.75f * f - (s.hasLine() ? 0.3f * f : 0f);
            card.add(cardPiece(level, base, LineFormatter.colorize(s.title(), Paint.text(cfg), 0), top, 1.6f));
            card.add(cardPiece(level, base, Component.literal("━━━━━━━━━━").withStyle(LineFormatter.style(hl.at(0))),
                    top + 0.36f * f, 0.9f));
            card.add(cardPiece(level, base, Component.literal(s.artist()).withStyle(LineFormatter.style(0xBBBBBB, s.artist())),
                    top + 0.62f * f, 0.85f));
        }
        for (Piece p : card) {
            p.age++;
            placeFinished(p, base, right, cfg);
            float k = cfg.animations ? Math.min(1f, p.age / 8f) : 1f;
            float ease = 1f - (1f - k) * (1f - k);
            transform(p.entity, f * p.sizeMul * (0.6f + 0.4f * ease), new Vector3f(0, (1f - ease) * 0.3f * factor(cfg), 0), 0f);
            ((TextDisplayAccessor) p.entity).lyricsplus$setTextOpacity((byte) Math.max(26, Math.round(255 * ease)));
        }
    }

    private static Piece cardPiece(ClientLevel level, Vec3 base, Component text, float row, float size) {
        Piece p = new Piece(spawn(level, base), 0f, row, 0f, 0f, size, -1);
        TextDisplayAccessor td = (TextDisplayAccessor) p.entity;
        td.lyricsplus$setText(text);
        td.lyricsplus$setBackgroundColor(0);
        td.lyricsplus$setFlags(flags(LyricsConfig.get(), true));
        return p;
    }

    private static void tickRetiring(LyricsConfig cfg, ClientLevel level, Vec3 base, Vec3 right) {
        Iterator<Piece> it = retiring.iterator();
        while (it.hasNext()) {
            Piece p = it.next();
            p.age++;
            int t = p.age - p.retiredAge;
            // "One big word": get out of the way fast so the next word stands alone.
            boolean fast = cfg.worldStyle == WorldStyle.BIG && p.index >= 0;
            int dur = fast ? 7 : RETIRE_TICKS;
            if (t > dur || !cfg.animations) {
                remove(level, p);
                it.remove();
                continue;
            }
            float k = t / (float) dur;
            placeFinished(p, base, right, cfg);
            transform(p.entity, wscale(cfg) * p.sizeMul * (fast ? 1f - 0.5f * k : 1f - 0.4f * k),
                    new Vector3f(0, k * (fast ? 1.6f : 0.8f) * factor(cfg), 0), p.tilt);
            ((TextDisplayAccessor) p.entity).lyricsplus$setTextOpacity((byte) Math.max(26, Math.round(255 * (1f - k))));
        }
    }

    // ------------------------------------------------------------------ entity helpers

    private static void apply(Piece p, Component text, LyricsConfig cfg, Vec3 base, Vec3 right,
                              float size, float extraRise, int opacity) {
        TextDisplayAccessor td = (TextDisplayAccessor) p.entity;
        td.lyricsplus$setText(text);
        td.lyricsplus$setBackgroundColor(cfg.background ? Math.round(cfg.backgroundOpacity * 255) << 24 : 0);
        td.lyricsplus$setFlags(flags(cfg, cfg.shadow));
        td.lyricsplus$setTextOpacity((byte) opacity);
        place(p, base, right, cfg);

        // Entry animation, measured in ticks since the word appeared.
        float k = cfg.animations ? Math.min(1f, p.age / 5f) : 1f;
        float ease = 1f - (1f - k) * (1f - k);
        Vector3f offset = new Vector3f(0, extraRise, 0);
        float scale = size;
        float spin = 0f;
        switch (cfg.wordAnimation) {
            case POP -> scale = size * (k < 1f ? 0.2f + 1.0f * ease + 0.15f * (float) Math.sin(k * Math.PI) : 1f);
            case RISE -> offset.y -= (1f - ease) * 0.5f * factor(cfg);
            case DROP -> offset.y += (1f - ease) * 0.7f * factor(cfg);
            case SPIN -> spin = (1f - ease) * (float) Math.PI * 2f;
            case ZOOM -> scale = size * (1f + 1.2f * (1f - ease));
            case NONE -> { }
        }
        if (!cfg.animations) {
            offset.y = extraRise;
            scale = size;
            spin = 0f;
        }
        transform(p.entity, scale, offset, spin + p.tilt);
    }

    /** Without "follow me", a finished line or title stays where it was instead of jumping along. */
    private static void placeFinished(Piece p, Vec3 base, Vec3 right, LyricsConfig cfg) {
        if (!cfg.worldFollow && p.base != null) {
            place(p, p.base, p.right, cfg);
        } else {
            place(p, base, right, cfg);
        }
    }

    private static void place(Piece p, Vec3 base, Vec3 right, LyricsConfig cfg) {
        p.base = base;
        p.right = right;
        Vec3 forward = new Vec3(right.z, 0, -right.x);
        Vec3 pos = base.add(right.scale(p.lateral)).add(0, -p.row, 0).add(forward.scale(p.depth));

        // Scatter mode: fly from the chosen origin to the word's spot.
        if (scatter && p.index >= 0 && cfg.animations && p.retiredAge < 0 && p.age < 7) {
            float k = p.age / 7f;
            float ease = 1f - (1f - k) * (1f - k) * (1f - k);
            Vec3 from = switch (cfg.scatterFrom) {
                case CENTER -> base;
                case SIDES -> base.add(right.scale(Math.signum(p.lateral == 0 ? 1 : p.lateral) * (dist(cfg) + 2)));
                case BELOW -> pos.add(0, -2.5 * factor(cfg), 0);
                case ABOVE -> pos.add(0, 2.5 * factor(cfg), 0);
                case PLAYER -> base.subtract(forward.scale(dist(cfg) - 0.8)).add(0, -0.4, 0);
            };
            pos = from.add(pos.subtract(from).scale(ease));
        }
        p.entity.setPos(pos.x, pos.y, pos.z);
    }

    private static Display.TextDisplay spawn(ClientLevel level, Vec3 at) {
        Display.TextDisplay e = new Display.TextDisplay(EntityTypes.TEXT_DISPLAY, level);
        e.setPos(at.x, at.y, at.z);
        e.setId(nextId--);
        DisplayAccessor d = (DisplayAccessor) e;
        d.lyricsplus$setBillboardConstraints(Display.BillboardConstraints.CENTER);
        d.lyricsplus$setBrightnessOverride(Brightness.FULL_BRIGHT);
        d.lyricsplus$setTransformationInterpolationDuration(1);
        d.lyricsplus$setViewRange(4f); // keep far sky words visible
        ((TextDisplayAccessor) e).lyricsplus$setLineWidth(400);
        level.addEntity(e);
        return e;
    }

    private static boolean sky(LyricsConfig cfg) {
        return cfg.displayMode == DisplayMode.SKY;
    }

    /** How much bigger everything is in the sky, so words keep the same apparent size. */
    private static float factor(LyricsConfig cfg) {
        return sky(cfg) ? cfg.skyDistance / 3.5f : 1f;
    }

    private static float dist(LyricsConfig cfg) {
        if (!sky(cfg)) return cfg.worldDistance;
        // Far sky words vanish when they are past the render distance, so keep them inside it.
        float limit = Math.max(10f, Minecraft.getInstance().options.getEffectiveRenderDistance() * 16 - 8);
        return Math.min(cfg.skyDistance, limit);
    }

    private static float heightOf(LyricsConfig cfg) {
        return sky(cfg) ? cfg.skyHeight : cfg.worldHeight;
    }

    private static float wscale(LyricsConfig cfg) {
        return cfg.wordScale * factor(cfg);
    }

    private static Vec3 anchor(Player player, LyricsConfig cfg) {
        Vec3 flat = flatLook(player);
        return player.getEyePosition().add(flat.scale(dist(cfg))).add(0, 0.1 + heightOf(cfg), 0);
    }

    private static Vec3 rightOf(Player player) {
        Vec3 f = flatLook(player);
        return new Vec3(-f.z, 0, f.x);
    }

    private static Vec3 flatLook(Player player) {
        Vec3 look = player.getLookAngle();
        Vec3 flat = new Vec3(look.x, 0, look.z);
        return flat.lengthSqr() < 1.0E-4 ? new Vec3(0, 0, 1) : flat.normalize();
    }

    /** Text display flags: 1 = shadow, 2 = visible through blocks. */
    private static byte flags(LyricsConfig cfg, boolean shadow) {
        return (byte) ((shadow ? 1 : 0) | (cfg.seeThrough ? 2 : 0));
    }

    private static void transform(Display.TextDisplay e, float scale, Vector3f offset, float spin) {
        float[] last = lastTransform.get(e.getId());
        if (last != null && Math.abs(last[0] - scale) < 0.002f && Math.abs(last[1] - offset.y) < 0.002f
                && Math.abs(last[2] - spin) < 0.002f) {
            return; // nothing changed: restarting interpolation would only make it twitch
        }
        lastTransform.put(e.getId(), new float[]{scale, offset.y, spin});
        DisplayAccessor d = (DisplayAccessor) e;
        d.lyricsplus$setTransformation(new Transformation(
                offset, new Quaternionf().rotateZ(spin), new Vector3f(scale, scale, scale), new Quaternionf()));
        d.lyricsplus$setUpdateStartTick(true);
    }

    private static void retireCurrent() {
        for (Piece p : spawned) {
            if (p != null) {
                p.retiredAge = p.age;
                retiring.add(p);
            }
        }
        spawned = new Piece[0];
    }

    private static void remove(ClientLevel level, Piece p) {
        lastTransform.remove(p.entity.getId());
        if (level != null && p.entity.level() == level && level.getEntity(p.entity.getId()) == p.entity) {
            level.removeEntity(p.entity.getId(), Entity.RemovalReason.DISCARDED);
        }
    }

    public static void clearAll() {
        ClientLevel level = Minecraft.getInstance().level;
        for (Piece p : spawned) {
            if (p != null) remove(level, p);
        }
        for (Piece p : retiring) {
            remove(level, p);
        }
        for (Piece p : card) {
            remove(level, p);
        }
        card.clear();
        cardKey = "";
        spawned = new Piece[0];
        retiring.clear();
        scatter = false;
        lastLevel = null;
        smoothBase = null;
        smoothRight = null;
        lastTransform.clear();
        lineKey = "";
    }
}
