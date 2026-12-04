package com.natan.vortex.module.render;

import com.natan.vortex.hud.Box3D;
import com.natan.vortex.module.Category;
import com.natan.vortex.module.Module;
import com.natan.vortex.setting.NumberSetting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/** Marks dark floor spots where hostile mobs can spawn (block light 0). Red = always dark, yellow = dark at night. */
public class LightLevels extends Module {
    private final NumberSetting range = add(new NumberSetting("Range", "Scan radius in blocks", 16, 4, 32, 1));
    private final NumberSetting maxMarks = add(new NumberSetting("Max Marks", "Cap on drawn spots (performance)", 512, 64, 2048, 64));

    /** x, y, z, skyLit(0/1) per spot; rebuilt every 10 ticks on the client thread. */
    private List<int[]> spots = new ArrayList<>();
    private int timer;

    public LightLevels() { super("LightLevels", "Show dark spots where mobs can spawn", Category.RENDER); }

    @Override
    public void onTick() {
        if (!inGame() || timer-- > 0) return;
        timer = 10;
        int r = range.i(), cap = maxMarks.i();
        BlockPos me = mc.player.blockPosition();
        List<int[]> found = new ArrayList<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(), below = new BlockPos.MutableBlockPos();
        outer:
        for (int dy = -r / 2; dy <= r / 2; dy++) {
            for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                if (dx * dx + dz * dz > r * r) continue;
                pos.set(me.getX() + dx, me.getY() + dy, me.getZ() + dz);
                BlockState cell = mc.level.getBlockState(pos);
                if (!cell.isAir()) continue;
                below.set(pos.getX(), pos.getY() - 1, pos.getZ());
                if (!mc.level.getBlockState(below).isSolidRender()) continue;
                if (mc.level.getBrightness(LightLayer.BLOCK, pos) > 0) continue;
                int sky = mc.level.getBrightness(LightLayer.SKY, pos) > 0 ? 1 : 0;
                found.add(new int[]{pos.getX(), pos.getY(), pos.getZ(), sky});
                if (found.size() >= cap) break outer;
            }
        }
        spots = found;
    }

    @Override public void onWorldChange() { spots = new ArrayList<>(); }
    @Override public void onDisable() { spots = new ArrayList<>(); }

    /** Called from HudRenderer (same thread as onTick). */
    public void renderSpots(GuiGraphicsExtractor g) {
        if (!isEnabled() || mc.player == null || spots.isEmpty()) return;
        int w = g.guiWidth(), h = g.guiHeight();
        for (int[] s : spots) {
            int col = s[3] == 1 ? 0xC0FFDD33 : 0xC0FF3333;
            double y = s[1] + 0.02, x0 = s[0] + 0.2, x1 = s[0] + 0.8, z0 = s[2] + 0.2, z1 = s[2] + 0.8;
            Box3D.line(g, x0, y, z0, x1, y, z1, col, w, h, 1);
            Box3D.line(g, x1, y, z0, x0, y, z1, col, w, h, 1);
        }
    }
}
