package com.natan.vortex.module.render;

import com.natan.vortex.module.Category;
import com.natan.vortex.module.Module;

public class NoWeather extends Module {
    public NoWeather() { super("NoWeather", "Hides rain, snow and thunder on your screen", Category.RENDER); }

    @Override
    public void onTick() {
        if (!inGame()) return;
        float r = mc.level.getRainLevel(1f);
        if (r > 0) rain = r; // the server only sends changes, so remember the real value
        mc.level.setRainLevel(0);
        mc.level.setThunderLevel(0);
    }

    private float rain;
    @Override public void onWorldChange() { rain = 0; }
    @Override public void onDisable() { if (inGame() && rain > 0) mc.level.setRainLevel(rain); rain = 0; }
}
