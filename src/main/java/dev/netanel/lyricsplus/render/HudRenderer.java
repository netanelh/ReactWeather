package dev.netanel.lyricsplus.render;

import dev.netanel.lyricsplus.LyricsEngine.Snapshot;
import dev.netanel.lyricsplus.LyricsEngine.Status;
import dev.netanel.lyricsplus.LyricsPlusClient;
import dev.netanel.lyricsplus.config.LyricsConfig;
import dev.netanel.lyricsplus.config.LyricsConfig.SidePosition;
import dev.netanel.lyricsplus.config.LyricsConfig.DisplayMode;
import dev.netanel.lyricsplus.backend.AlbumArt;
import dev.netanel.lyricsplus.render.LineFormatter.Paint;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/** Draws every 2D part of the mod: lyrics, title card, progress bar, status. */
public final class HudRenderer {

    private static final int MARGIN = 10;
    private static final int PAD = 4;

    private HudRenderer() {
    }

    public static void render(GuiGraphicsExtractor g, DeltaTracker delta) {
        LyricsConfig cfg = LyricsConfig.get();
        if (!cfg.enabled || Minecraft.getInstance().gui.hud.isHidden()) {
            return; // F1 hides every lyric
        }
        Snapshot s = LyricsPlusClient.engine().snapshot();
        if (s.status() == Status.NO_PLAYER || s.status() == Status.AD || s.title().isBlank()) {
            return;
        }
        Font font = Minecraft.getInstance().font;

        boolean world = cfg.displayMode == DisplayMode.WORLD || cfg.displayMode == DisplayMode.SKY;
        boolean card = cfg.titleCard && s.msSinceTrackChange() < 4500 && !world;
        if (card) {
            drawTitleCard(g, font, s, cfg);
        }

        Component current = currentComponent(s, cfg);
        switch (cfg.displayMode) {
            case SIDE -> drawSide(g, font, s, cfg, current);
            case SUBTITLE -> drawSubtitle(g, font, s, cfg, current);
            case CENTER -> {
                if (!card) {
                    drawCenter(g, font, s, cfg, current);
                }
            }
            case WORLD, SKY -> { } // drawn in 3D by WorldLyrics
        }
        if (cfg.nowPlaying && !card) {
            drawNowPlayingPill(g, font, s, cfg);
        }
    }

    /** What to show as the "current" line, including status and instrumental states. */
    static Component currentComponent(Snapshot s, LyricsConfig cfg) {
        return switch (s.status()) {
            case LOADING -> Component.translatable("lyricsplus.status.loading").withStyle(LineFormatter.style(0xAAAAAA));
            case NOT_FOUND -> s.msSinceStatusChange() < 6000
                    ? Component.translatable("lyricsplus.status.not_found").withStyle(LineFormatter.style(0xAAAAAA))
                    : Component.empty();
            case READY -> {
                if (s.instrumental()) {
                    yield cfg.instrumentalDots ? dots(s, cfg) : Component.empty();
                }
                yield LineFormatter.current(s, cfg);
            }
            default -> Component.empty();
        };
    }

    static Component dots(Snapshot s, LyricsConfig cfg) {
        int n = 1 + (int) ((s.positionMs() / 500) % 3);
        return LineFormatter.colorize("♪ ".repeat(n).trim(), Paint.highlight(cfg), 0);
    }

    // ------------------------------------------------------------------ modes

    private static void drawSide(GuiGraphicsExtractor g, Font font, Snapshot s, LyricsConfig cfg, Component current) {
        float sc = cfg.scale;
        int lineH = Math.round((font.lineHeight + 3) * sc);
        boolean context = cfg.showContextLines && s.status() == Status.READY && !s.instrumental();

        List<Component> rows = new ArrayList<>();
        List<Integer> alphas = new ArrayList<>();
        List<String> raws = new ArrayList<>(); // raw text per row, to right-align Hebrew lines
        if (context && !s.line(-1).isBlank()) {
            rows.add(LineFormatter.plain(s.line(-1), cfg));
            alphas.add(0x80);
            raws.add(s.line(-1));
        }
        int currentRow = rows.size();
        rows.add(current);
        alphas.add(0xFF);
        String cur = s.status() == Status.READY && !s.instrumental() ? s.line(0) : "";
        raws.add(cur == null ? "" : cur);
        if (context && !s.line(1).isBlank()) {
            rows.add(LineFormatter.plain(s.line(1), cfg));
            alphas.add(0x80);
            raws.add(s.line(1));
        }

        int maxW = 0;
        for (Component c : rows) {
            maxW = Math.max(maxW, Math.round(font.width(c) * sc));
        }
        if (maxW == 0) {
            return;
        }
        // Long lines: shrink to fit the screen instead of running off the edge.
        int avail = g.guiWidth() - 2 * MARGIN - 2 * PAD;
        if (maxW > avail && avail > 0) {
            sc *= avail / (float) maxW;
            lineH = Math.round((font.lineHeight + 3) * sc);
            maxW = avail;
        }
        maxW = Math.max(maxW, 90);

        int extra = cfg.progressBar ? 6 : 0;
        int boxH = rows.size() * lineH + extra;
        boolean right = cfg.sidePosition == SidePosition.TOP_RIGHT || cfg.sidePosition == SidePosition.MIDDLE_RIGHT;
        boolean middle = cfg.sidePosition == SidePosition.MIDDLE_LEFT || cfg.sidePosition == SidePosition.MIDDLE_RIGHT;
        int x = right ? g.guiWidth() - MARGIN - maxW : MARGIN;
        int y = middle ? g.guiHeight() / 2 - boxH / 2 : MARGIN + cfg.topOffset + (cfg.nowPlaying ? 26 : 0);

        background(g, cfg, x - PAD, y - PAD, x + maxW + PAD, y + boxH + PAD - 2);

        int cy = y;

        long intoLine = s.positionMs() - s.lineStartMs();
        float anim = cfg.animations ? Math.clamp(intoLine / 180f, 0f, 1f) : 1f;
        for (int i = 0; i < rows.size(); i++) {
            Component c = rows.get(i);
            int w = Math.round(font.width(c) * sc);
            int rx = right || LineFormatter.isRtl(raws.get(i)) ? x + maxW - w : x;
            int slide = Math.round((1f - anim) * lineH * 0.5f);
            int alpha = i == currentRow ? Math.max(0x20, Math.round(0xFF * anim)) : alphas.get(i);
            drawScaled(g, font, c, rx, cy + slide, sc, (alpha << 24) | 0xFFFFFF, cfg.shadow);
            cy += lineH;
        }

        if (cfg.progressBar) {
            progressBar(g, font, s, cfg, x, cy + 1, maxW, right);
        }
    }

    private static void drawSubtitle(GuiGraphicsExtractor g, Font font, Snapshot s, LyricsConfig cfg, Component current) {
        float sc = cfg.scale * 1.25f;
        sc = Math.min(sc, (g.guiWidth() - 40) / (float) Math.max(1, font.width(current)));
        int cx = g.guiWidth() / 2;
        int y = g.guiHeight() - 72 - cfg.bottomOffset - Math.round(font.lineHeight * sc);

        long intoLine = s.positionMs() - s.lineStartMs();
        float anim = cfg.animations ? Math.clamp(intoLine / 200f, 0f, 1f) : 1f;
        int alpha = Math.max(0x20, Math.round(0xFF * anim));

        int w = Math.round(font.width(current) * sc);
        if (w > 0) {
            background(g, cfg, cx - w / 2 - PAD, y - PAD, cx + w / 2 + PAD, y + Math.round(font.lineHeight * sc) + PAD - 1);
            drawScaled(g, font, current, cx - w / 2, y, sc, (alpha << 24) | 0xFFFFFF, cfg.shadow);
        }

        if (cfg.showContextLines && s.status() == Status.READY && !s.line(1).isBlank()) {
            Component next = LineFormatter.plain(s.line(1), cfg);
            float ns = Math.min(cfg.scale * 0.85f, (g.guiWidth() - 40) / (float) Math.max(1, font.width(next)));
            int nw = Math.round(font.width(next) * ns);
            drawScaled(g, font, next, cx - nw / 2, y + Math.round(font.lineHeight * sc) + 6, ns, 0x80FFFFFF, cfg.shadow);
        }
        if (cfg.progressBar && s.durationMs() > 0) {
            int bw = 160;
            progressBar(g, font, s, cfg, cx - bw / 2, y - 14, bw, false);
        }
    }

    private static void drawCenter(GuiGraphicsExtractor g, Font font, Snapshot s, LyricsConfig cfg, Component current) {
        long intoLine = s.positionMs() - s.lineStartMs();
        float pop = cfg.animations ? 0.8f + 0.2f * Math.clamp(intoLine / 160f, 0f, 1f) : 1f;
        float sc = cfg.scale * 2.0f * pop;
        sc = Math.min(sc, (g.guiWidth() - 40) / (float) Math.max(1, font.width(current)));
        int cx = g.guiWidth() / 2;
        int y = Math.round(g.guiHeight() * 0.30f);

        int w = Math.round(font.width(current) * sc);
        int h = Math.round(font.lineHeight * sc);
        if (w > 0) {
            background(g, cfg, cx - w / 2 - PAD * 2, y - PAD, cx + w / 2 + PAD * 2, y + h + PAD);
            drawScaled(g, font, current, cx - w / 2, y, sc, 0xFFFFFFFF, cfg.shadow);
        }
        if (cfg.showContextLines && s.status() == Status.READY && !s.line(1).isBlank()) {
            Component next = LineFormatter.plain(s.line(1), cfg);
            float ns = Math.min(cfg.scale * 1.1f, (g.guiWidth() - 40) / (float) Math.max(1, font.width(next)));
            int nw = Math.round(font.width(next) * ns);
            drawScaled(g, font, next, cx - nw / 2, y + h + 8, ns, 0x70FFFFFF, cfg.shadow);
        }
        if (cfg.progressBar && s.durationMs() > 0) {
            int bw = 200;
            progressBar(g, font, s, cfg, cx - bw / 2, y - 16, bw, false);
        }
    }

    // ------------------------------------------------------------- title card

    private static void drawTitleCard(GuiGraphicsExtractor g, Font font, Snapshot s, LyricsConfig cfg) {
        long t = s.msSinceTrackChange();
        float a = 1f;
        if (cfg.animations) {
            if (t < 400) a = t / 400f;
            else if (t > 3700) a = Math.max(0f, (4500 - t) / 800f);
        }
        int alpha = Math.round(a * 255);
        if (alpha < 8) {
            return;
        }

        int cx = g.guiWidth() / 2;
        int y = Math.round(g.guiHeight() * 0.22f);
        float rise = cfg.animations ? (1f - Math.min(1f, t / 400f)) * 10f : 0f;
        y += Math.round(rise);

        Component label = Component.translatable("lyricsplus.card.now_playing")
                .withStyle(LineFormatter.style(Paint.highlight(cfg).at(0)));
        Component title = LineFormatter.colorize(s.title(), Paint.text(cfg), 0);
        Component artist = Component.literal(s.artist()).withStyle(LineFormatter.style(0xAAAAAA, s.artist()));

        // Leave room for the album cover on both sides so it never goes off-screen.
        int avail = Math.max(40, g.guiWidth() - 60 - (cfg.albumArt ? 130 : 0));
        float ts = Math.min(2.4f, avail / (float) Math.max(1, font.width(title)));
        float as = Math.min(1.3f, avail / (float) Math.max(1, font.width(artist)));
        int titleW = Math.round(font.width(title) * ts);
        int maxW = Math.max(titleW, Math.round(font.width(artist) * as));
        int boxH = 8 + Math.round(font.lineHeight * ts) + 4 + Math.round(font.lineHeight * as);

        if (cfg.background) {
            int bgA = Math.round(cfg.backgroundOpacity * a * 255);
            g.fill(cx - maxW / 2 - 12, y - 6, cx + maxW / 2 + 12, y + boxH + 6, bgA << 24);
            int accent = (alpha << 24) | Paint.highlight(cfg).at(0);
            g.fill(cx - maxW / 2 - 12, y + boxH + 5, cx + maxW / 2 + 12, y + boxH + 6, accent);
        }

        int argb = (alpha << 24) | 0xFFFFFF;
        if (cfg.albumArt && AlbumArt.ready() && alpha > 200) {
            int artS = boxH;
            int ax = Math.max(2, cx - maxW / 2 - 12 - artS - 6);
            g.fill(ax - 1, y - 1, ax + artS + 1, y + artS + 1, 0x60000000);
            g.blit(AlbumArt.TEXTURE, ax, y, ax + artS, y + artS, 0f, 1f, 0f, 1f);
        }
        int lw = Math.round(font.width(label) * 0.75f);
        drawScaled(g, font, label, cx - lw / 2, y, 0.75f, argb, cfg.shadow);
        drawScaled(g, font, title, cx - titleW / 2, y + 8, ts, argb, true);
        int aw = Math.round(font.width(artist) * as);
        drawScaled(g, font, artist, cx - aw / 2, y + 12 + Math.round(font.lineHeight * ts), as, argb, cfg.shadow);
    }

    /** Small rounded-looking pill at the top: cover, title — artist, thin progress line. */
    private static void drawNowPlayingPill(GuiGraphicsExtractor g, Font font, Snapshot s, LyricsConfig cfg) {
        Component text = Component.literal((s.playing() ? "" : "❚❚ ") + s.title() + "  ·  " + s.artist());
        float ts = 0.75f;
        int maxText = 200;
        int textW = Math.min(maxText, Math.round(font.width(text) * ts));
        boolean art = cfg.albumArt && AlbumArt.ready();
        int h = 20;
        int w = (art ? 22 : 12) + textW + 10;
        int x = g.guiWidth() / 2 - w / 2;
        int y = 4 + cfg.topOffset;
        g.fill(x + 1, y, x + w - 1, y + h, 0xC0101014);
        g.fill(x, y + 1, x + w, y + h - 1, 0xC0101014);
        int tx = x + 8;
        if (art) {
            g.blit(AlbumArt.TEXTURE, x + 3, y + 3, x + 17, y + 17, 0f, 1f, 0f, 1f);
            tx = x + 22;
        } else {
            g.text(font, Component.literal("♪"), x + 4, y + 6, 0xFF000000 | Paint.highlight(cfg).at(0), false);
            tx = x + 13;
        }
        g.enableScissor(tx, y, tx + textW, y + h);
        int fullW = Math.round(font.width(text) * ts);
        int scrollX = 0;
        if (fullW > textW) { // marquee for long titles
            long period = (fullW - textW) * 40L + 3000;
            long t = System.currentTimeMillis() % period;
            scrollX = (int) Math.max(0, Math.min(fullW - textW, (t - 1500) / 40));
            if (LineFormatter.isRtl(s.title())) {
                scrollX = (fullW - textW) - scrollX; // Hebrew starts on the right
            }
        }
        drawScaled(g, font, text, tx - scrollX, y + 7, ts, 0xFFFFFFFF, false);
        g.disableScissor();
        if (s.durationMs() > 0) {
            float p = Math.clamp(s.playerPositionMs() / (float) s.durationMs(), 0f, 1f);
            g.fill(x + 4, y + h - 2, x + 4 + Math.round((w - 8) * p), y + h - 1, 0xFF000000 | Paint.highlight(cfg).at(0));
        }
    }

    // ---------------------------------------------------------------- helpers

    private static Component nowPlaying(Snapshot s) {
        String prefix = s.playing() ? "▶ " : "⏸ ";
        return Component.literal(prefix + s.title() + " — " + s.artist());
    }

    private static void progressBar(GuiGraphicsExtractor g, Font font, Snapshot s, LyricsConfig cfg,
                                    int x, int y, int w, boolean alignRight) {
        if (s.durationMs() <= 0) {
            return;
        }
        String times = LineFormatter.time(s.playerPositionMs()) + " / " + LineFormatter.time(s.durationMs());
        int tw = Math.round(font.width(times) * 0.5f) + 4;
        int barW = Math.max(20, w - tw);
        int bx = alignRight ? x + tw : x;
        float p = Math.clamp(s.playerPositionMs() / (float) s.durationMs(), 0f, 1f);
        g.fill(bx, y + 1, bx + barW, y + 3, 0x55FFFFFF);
        g.fill(bx, y + 1, bx + Math.round(barW * p), y + 3, 0xFF000000 | Paint.highlight(cfg).at(0));
        int textX = alignRight ? x : bx + barW + 4;
        drawScaled(g, font, Component.literal(times), textX, y, 0.5f, 0xCCFFFFFF, false);
    }

    private static void background(GuiGraphicsExtractor g, LyricsConfig cfg, int x1, int y1, int x2, int y2) {
        if (!cfg.background || cfg.backgroundOpacity <= 0.01f) {
            return;
        }
        int a = Math.round(cfg.backgroundOpacity * 255);
        g.fill(x1, y1, x2, y2, a << 24);
    }

    static void drawScaled(GuiGraphicsExtractor g, Font font, Component c, int x, int y, float scale, int argb, boolean shadow) {
        g.pose().pushMatrix();
        g.pose().translate(x, y);
        g.pose().scale(scale, scale);
        g.text(font, c, 0, 0, argb, shadow);
        g.pose().popMatrix();
    }
}
