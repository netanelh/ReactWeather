package com.natan.vortex.module.render;

import com.natan.vortex.module.Category;
import com.natan.vortex.module.Module;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.world.phys.Vec3;

/** HUD element (drawn by HudElements): stats for the current session in this world. */
public class SessionHud extends Module {
    private long ticks;
    private double distance;
    private int deaths, xpGained, lastXp = -1;
    private boolean wasDead;
    private Vec3 lastPos;
    private static int blocksMined;

    public SessionHud() { super("Session", "Playtime, distance, blocks mined, XP and deaths this session", Category.RENDER); showInHud = false; }

    /** MultiPlayerGameModeMixin: a block was broken by us. */
    public static void onBlockBroken() { blocksMined++; }

    @Override
    public void onTick() {
        if (!inGame()) return;
        var p = mc.player;
        ticks++;
        Vec3 pos = p.position();
        if (lastPos != null) {
            double dx = pos.x - lastPos.x, dz = pos.z - lastPos.z;
            double d = Math.sqrt(dx * dx + dz * dz);
            if (d < 10) distance += d; // bigger jumps are teleports / respawns
        }
        lastPos = pos;
        boolean dead = mc.gui.screen() instanceof DeathScreen;
        if (dead && !wasDead) deaths++;
        wasDead = dead;
        int xp = p.totalExperience;
        if (lastXp >= 0 && xp > lastXp) xpGained += xp - lastXp;
        lastXp = xp;
    }

    private Object lastConn;
    @Override public void onEnable() { reset(); lastConn = mc.getConnection(); }
    /** Dimension changes and respawns keep the same connection: only a new join resets the stats. */
    @Override public void onWorldChange() {
        lastPos = null;
        Object c = mc.getConnection();
        if (c != null && c != lastConn) { lastConn = c; reset(); }
    }

    private void reset() { ticks = 0; distance = 0; deaths = 0; xpGained = 0; lastXp = -1; lastPos = null; wasDead = false; blocksMined = 0; }

    public String line1() {
        long s = ticks / 20;
        String time = s >= 3600 ? String.format("%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60) : String.format("%d:%02d", s / 60, s % 60);
        String dist = distance >= 1000 ? String.format("%.1fkm", distance / 1000) : Math.round(distance) + "m";
        return time + "  §7" + dist;
    }

    public String line2() { return blocksMined + " mined  §7" + xpGained + " xp  " + deaths + " deaths"; }
}
