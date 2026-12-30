package com.unityport.overlay;

import android.os.Debug;

/**
 * HUD de rendimiento (FPS, tiempo de frame y memoria) compartido por el visor web y mkxp-z.
 * Código propio: no depende de clases del motor. El interruptor usa la preferencia "fps"
 * de SharedPreferences "unityport_controls" (menú ⚙).
 */
final class PerfHud {
    static final String PREFS = "unityport_controls";
    static final String KEY = "fps";

    private PerfHud() { }

    /** Memoria del proceso (PSS) en MB, o -1 si no se puede leer. */
    static int memoryMb() {
        try {
            Debug.MemoryInfo mi = new Debug.MemoryInfo();
            Debug.getMemoryInfo(mi);
            return Math.max(0, mi.getTotalPss() / 1024);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Línea del HUD: FPS, tiempo medio de frame (ms) y memoria (MB). */
    static String text(double fps, double frameMs) {
        String f = fps > 0 ? Long.toString(Math.round(fps)) : "--";
        String ms = frameMs > 0 ? String.format(java.util.Locale.US, "%.1f", frameMs) : "--";
        int mb = memoryMb();
        return f + " FPS · " + ms + " ms · " + (mb < 0 ? "--" : Integer.toString(mb)) + " MB";
    }

    /** Color del texto según los FPS. */
    static int color(double fps) {
        if (fps <= 0) return 0xFF7CFC7C;
        return fps >= 55 ? 0xFF7CFC7C : fps >= 30 ? 0xFFFFD54F : 0xFFFF6E6E;
    }
}
