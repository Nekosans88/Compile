package com.unityport.overlay;

import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Actividad del APK de mkxp-z: usa el motor tal cual (com.hatkid.mkxpz.MainActivity) y añade
 * encima el HUD de rendimiento con su interruptor en el menú ⚙. Si el motor no informa FPS,
 * el HUD muestra guiones y la memoria; nunca lanza errores al motor.
 */
public class MkxpHudActivity extends com.hatkid.mkxpz.MainActivity {
    private PerfHudOverlay hud;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            hud = new PerfHudOverlay(this);
            addContentView(hud, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable ignored) {
            hud = null;
        }
    }

    /** El motor llama a este método una vez por segundo con los FPS reales del bucle Ruby. */
    @Override
    public void reportFps(String fps) {
        super.reportFps(fps);
        try {
            if (hud != null && fps != null) {
                double v = Double.parseDouble(fps.trim().replace(',', '.'));
                if (v > 0) hud.onFps(v, 1000.0 / v);
            }
        } catch (Throwable ignored) { }
    }
}
