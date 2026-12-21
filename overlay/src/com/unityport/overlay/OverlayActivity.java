package com.unityport.overlay;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.InputDevice;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Toast;
import java.util.ArrayList;

/**
 * Activity de Unity + capa de controles t\u00E1ctiles editables (cruceta o joystick, men\u00FA \u2699).
 * Unity ya lee los mandos por su cuenta: aqu\u00ED solo se detectan para ocultar los botones t\u00E1ctiles.
 */
public class OverlayActivity extends com.unity3d.player.UnityPlayerActivity {
    private ControlsOverlay overlay;
    private SharedPreferences prefs;
    private InputManager inputManager;
    private final ArrayList<String> padNames = new ArrayList<>();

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
        overlay = new ControlsOverlay(this, callbacks);
        addContentView(overlay, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applyHz();
        inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        inputManager.registerInputDeviceListener(padListener, new Handler(Looper.getMainLooper()));
        checkPads(true);
    }

    /** 60 Hz fijos ahorran bater\u00EDa y evitan saltos de ritmo en pantallas de 90/120 Hz. */
    private void applyHz() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.preferredRefreshRate = prefs.getBoolean("hz60", true) ? 60f : 0f;
        getWindow().setAttributes(lp);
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
