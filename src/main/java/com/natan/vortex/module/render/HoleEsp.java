package com.natan.vortex.module.render;

import com.natan.vortex.hud.Box3D;
import com.natan.vortex.module.Category;
import com.natan.vortex.module.Module;
import com.natan.vortex.module.world.HoleFiller;
import com.natan.vortex.setting.BoolSetting;
import com.natan.vortex.setting.NumberSetting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;

/** Marks safe 1x1 holes near you: green when bedrock on every side, yellow otherwise. */
public class HoleEsp extends Module {
    private final NumberSetting range = add(new NumberSetting("Range", "Search radius in blocks", 8, 4, 16, 1));
    private final BoolSetting bedrockOnly = add(new BoolSetting("Bedrock Only", "Only show holes made fully of bedrock", false));

    private final List<BlockPos> holes = new ArrayList<>();
    private final List<Boolean> bedrock = new ArrayList<>();
    private int timer;

    public HoleEsp() { super("HoleESP", "Highlights safe 1x1 holes around you", Category.RENDER); }

    @Override
    public void onTick() {
        if (!inGame() || timer-- > 0) return;
        timer = 10;
        holes.clear(); bedrock.clear();
        int r = range.i();
        BlockPos me = mc.player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(me.offset(-r, -4, -r), me.offset(r, 4, r))) {
            if (holes.size() >= 64) break;
            if (!HoleFiller.isHole(p)) continue;
            boolean br = mc.level.getBlockState(p.below()).is(Blocks.BEDROCK);
            for (Direction d : Direction.Plane.HORIZONTAL) if (!mc.level.getBlockState(p.relative(d)).is(Blocks.BEDROCK)) br = false;
            if (bedrockOnly.on() && !br) continue;
            holes.add(p.immutable()); bedrock.add(br);
        }
    }

    @Override public void onWorldChange() { holes.clear(); bedrock.clear(); }
    @Override public void onDisable() { holes.clear(); bedrock.clear(); }

    /** Called from HudRenderer (same thread as onTick). */
    public void renderHoles(GuiGraphicsExtractor g) {
        if (!isEnabled() || mc.player == null || holes.isEmpty()) return;
        int w = g.guiWidth(), h = g.guiHeight();
        for (int i = 0; i < holes.size(); i++) {
            BlockPos p = holes.get(i);
            int col = bedrock.get(i) ? 0xFF55FF55 : 0xFFFFFF55;
            Box3D.box(g, new AABB(p.getX(), p.getY(), p.getZ(), p.getX() + 1, p.getY() + 0.1, p.getZ() + 1), col, w, h);
        }
    }
}
