package com.unityport.overlay;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.GLES20;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Nivel orientativo de la GPU del teléfono (0 muy débil, 1 débil, 2 medio, 3 fuerte, 4 alto; -1 desconocido).
 * Se usa al abrir el juego para bajar la calidad si el APK se creó en otro teléfono y el que juega tiene una GPU débil.
 */
final class GpuTier {
    private static final Map<String, Integer> MALI = new HashMap<>();
    static {
        for (String m : new String[]{"31", "51", "52", "57", "310"}) MALI.put(m, 0);
        for (String m : new String[]{"71", "72", "68", "510"}) MALI.put(m, 1);
        for (String m : new String[]{"76", "77", "78", "610", "615", "620"}) MALI.put(m, 2);
        for (String m : new String[]{"710", "715", "720", "725"}) MALI.put(m, 3);
        MALI.put("925", 4);
    }
    private static final Pattern NUM = Pattern.compile("(\\d{3})");
    private static final Pattern MALI_MODEL = Pattern.compile("mali-g(\\d+)(?!\\d)");
    private static final Pattern CORES = Pattern.compile("(?:MC|MP)(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PVR = Pattern.compile("\\b(bxm|bxe|dxt)-");
    private static final Pattern MALI_T = Pattern.compile("mali-t\\d");

    private GpuTier() { }

    /** Nivel de la GPU actual; -1 si no se puede leer. */
    static int current() {
        String gpu = renderer();
        return gpu == null ? -1 : tier(gpu);
    }

    private static String renderer() {
        try {
            android.opengl.EGLDisplay dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver = new int[2];
            if (dpy == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(dpy, ver, 0, ver, 1)) return null;
            int[] cfgAttr = {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE};
            EGLConfig[] cfg = new EGLConfig[1];
            int[] n = new int[1];
            EGL14.eglChooseConfig(dpy, cfgAttr, 0, cfg, 0, 1, n, 0);
            int[] ctxAttr = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
            android.opengl.EGLContext ctx = n[0] > 0
                    ? EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, ctxAttr, 0) : EGL14.EGL_NO_CONTEXT;
            int[] surfAttr = {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE};
            android.opengl.EGLSurface surf = ctx != EGL14.EGL_NO_CONTEXT
                    ? EGL14.eglCreatePbufferSurface(dpy, cfg[0], surfAttr, 0) : EGL14.EGL_NO_SURFACE;
            try {
                if (ctx != EGL14.EGL_NO_CONTEXT && surf != EGL14.EGL_NO_SURFACE
                        && EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) return GLES20.glGetString(GLES20.GL_RENDERER);
                return null;
            } finally {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf);
                if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx);
                EGL14.eglTerminate(dpy);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    static int tier(String gpu) {
        if (gpu == null || gpu.trim().isEmpty()) return -1;
        String n = gpu.toLowerCase().replace("(tm)", "").replaceAll("\\s+", " ").trim();
        Matcher nm = NUM.matcher(n);
        int num = nm.find() ? Integer.parseInt(nm.group(1)) : 0;
        int t;
        if (n.contains("adreno")) {
            if (num >= 300 && num <= 512) t = 0;
            else if (num == 530) t = 1;
            else if (num == 540) t = 2;
            else if (num >= 600 && num <= 612) t = 0;
            else if (num >= 613 && num <= 620) t = 1;
            else if (num >= 630 && num <= 644) t = 2;
            else if (num >= 650 && num <= 699) t = 3;
            else if (num >= 702 && num <= 712) t = 1;
            else if (num >= 720 && num <= 729) t = 2;
            else if (num >= 730 && num <= 739) t = 3;
            else if (num >= 740 && num <= 999) t = 4;
            else t = -1;
        } else if (n.contains("powervr") || PVR.matcher(n).find()) {
            t = n.contains("dxt") ? 2 : (n.contains("bxm") ? 1 : 0);
        } else if (MALI_T.matcher(n).find()) t = 0;
        else if (n.contains("immortalis")) t = 4;
        else if (n.contains("mali-g1-ultra")) t = 4;
        else if (n.contains("mali-g1-premium")) t = 3;
        else if (n.contains("mali-g1-pro")) t = 2;
        else if (n.contains("mali")) {
            Matcher mm = MALI_MODEL.matcher(n);
            Integer v = mm.find() ? MALI.get(mm.group(1)) : null;
            t = v != null ? v : -1;
        } else if (n.contains("xclipse")) {
            t = num >= 500 && num <= 599 ? 1 : (num >= 900 && num <= 929 ? 3 : (num >= 930 && num <= 999 ? 4 : -1));
        } else if (n.contains("maleoon")) t = 2;
        else t = -1;
        if (t >= 0 && n.contains("mali")) {
            Matcher cm = CORES.matcher(gpu);
            int cores = cm.find() ? Integer.parseInt(cm.group(1)) : 0;
            if (cores >= 1 && cores <= 2 && t > 0) t--;
            else if (cores >= 10 && t < 4) t++;
        }
        return t;
    }
}
