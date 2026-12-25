package com.unityport.overlay;

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.InputDevice;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Toast;
import java.io.InputStream;
import java.util.ArrayList;

/**
 * Activity de Unity + capa de controles táctiles editables (cruceta o joystick, menú ⚙).
 * Unity ya lee los mandos por su cuenta: aquí solo se detectan para ocultar los botones táctiles.
 */
public class OverlayActivity extends com.unity3d.player.UnityPlayerActivity {
    private ControlsOverlay overlay;
    private SharedPreferences prefs;
    private InputManager inputManager;
    private final ArrayList<String> padNames = new ArrayList<>();
    private float renderScale = 1f;
    private int fixedW, fixedH, scaleTries;

    private final ControlsOverlay.Callbacks callbacks = new ControlsOverlay.Callbacks() {
        @Override public void onSettingChanged(String key) {
            runOnUiThread(() -> { applyHz(); checkPads(false); });
        }
        @Override public String padStatus() {
            return padNames.isEmpty() ? "ninguno conectado" : TextUtils.join(", ", padNames);
        }
        @Override public boolean rendererSupported() { return false; }
        @Override public boolean fpsSupported() { return false; }
        @Override public boolean logSupported() { return false; }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("unityport_controls", 0);
        String quality = readAsset("unityport_quality.txt", "medium");
        float fileScale = quality.equals("low") ? 0.75f : quality.equals("medium") ? 0.9f : 1f;
        // Si el APK se creó en otro teléfono, la GPU de este también decide la resolución interna.
        int gpuTier = GpuTier.current();
        float gpuScale = gpuTier == 0 ? 0.75f : gpuTier == 1 ? 0.9f : 1f;
        renderScale = Math.min(fileScale, gpuScale);
        overlay = new ControlsOverlay(this, callbacks);
        addContentView(overlay, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applyHz();
        inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        inputManager.registerInputDeviceListener(padListener, new Handler(Looper.getMainLooper()));
        checkPads(true);
    }

    private String readAsset(String name, String fallback) {
        try (InputStream in = getAssets().open(name)) {
            byte[] b = new byte[64];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, "UTF-8").trim() : fallback;
        } catch (Exception e) { return fallback; }
    }

    /** 60 Hz fijos ahorran batería y evitan saltos de ritmo en pantallas de 90/120 Hz. */
    private void applyHz() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.preferredRefreshRate = prefs.getBoolean("hz60", true) ? 60f : 0f;
        getWindow().setAttributes(lp);
    }

    /** En gama baja se renderiza a menos resolución y el compositor escala la imagen a pantalla completa. */
    private void applyRenderScale() {
        if (renderScale >= 0.99f) return;
        final View root = getWindow().getDecorView();
        scaleTries++;
        SurfaceView sv = findSurface(root);
        if (sv == null) {
            if (scaleTries <= 5) root.postDelayed(new Runnable() {
                @Override public void run() { applyRenderScale(); }
            }, 300);
            return;
        }
        int w = sv.getWidth(), h = sv.getHeight();
        if (w <= 0 || h <= 0) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            w = dm.widthPixels;
            h = dm.heightPixels;
        }
        int tw = Math.max(2, (int) (w * renderScale) / 2 * 2);
        int th = Math.max(2, (int) (h * renderScale) / 2 * 2);
        if (tw == fixedW && th == fixedH) return;
        try {
            sv.getHolder().setFixedSize(tw, th);
            fixedW = tw;
            fixedH = th;
        } catch (Throwable ignored) { }
    }

    private SurfaceView findSurface(View v) {
        if (v instanceof SurfaceView) return (SurfaceView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                SurfaceView s = findSurface(g.getChildAt(i));
                if (s != null) return s;
            }
        }
        return null;
    }

    private final InputManager.InputDeviceListener padListener = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) { checkPads(true); }
        @Override public void onInputDeviceRemoved(int id) { checkPads(true); }
        @Override public void onInputDeviceChanged(int id) { }
    };

    private void checkPads(boolean announce) {
        ArrayList<String> names = new ArrayList<>();
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.isVirtual()) continue;
            int src = d.getSources();
            boolean pad = (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
            if (pad) names.add(d.getName());
        }
        boolean was = !padNames.isEmpty();
        padNames.clear();
        padNames.addAll(names);
        boolean now = !padNames.isEmpty();
        overlay.setPadConnected(now && prefs.getBoolean("autohide", true));
        if (announce && was != now) {
            Toast.makeText(this, now ? "Mando detectado: " + TextUtils.join(", ", padNames) : "Mando desconectado",
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        scaleTries = 0;
        applyRenderScale();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            if (overlay != null) overlay.releaseAll();
            if (renderScale > 0.5f) {
                renderScale = 0.5f;
                fixedW = 0;
                fixedH = 0;
                scaleTries = 0;
                applyRenderScale();
            }
        }
    }

    @Override
    protected void onPause() {
        if (overlay != null) overlay.releaseAll();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (inputManager != null) inputManager.unregisterInputDeviceListener(padListener);
        super.onDestroy();
    }
}
