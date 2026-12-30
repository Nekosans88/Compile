package com.unityport.overlay;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Capa con el HUD de rendimiento y su botón ⚙ para el APK de mkxp-z.
 * No toca los controles del motor: solo añade una vista encima y lee los FPS que el motor informa.
 */
final class PerfHudOverlay extends FrameLayout {
    private final Activity act;
    private final SharedPreferences prefs;
    private final TextView hud, gear;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private double fps = -1, frameMs = -1;
    private boolean ticker;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!ticker) return;
            updateText();
            handler.postDelayed(this, 1000); // refresca la memoria aunque no lleguen FPS nuevos
        }
    };

    PerfHudOverlay(Activity a) {
        super(a);
        act = a;
        prefs = a.getSharedPreferences(PerfHud.PREFS, 0);
        setClickable(false);
        setFocusable(false);

        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        hud = new TextView(a);
        hud.setTextSize(12);
        hud.setTextColor(0xFF7CFC7C);
        hud.setBackgroundColor(0x99000000);
        hud.setPadding(dp(8), dp(4), dp(8), dp(4));
        row.addView(hud);

        gear = new TextView(a);
        gear.setText("\u2699");
        gear.setTextSize(20);
        gear.setTextColor(Color.WHITE);
        gear.setGravity(Gravity.CENTER);
        gear.setBackgroundColor(0x66000000);
        gear.setOnClickListener(v -> showMenu());
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(40), dp(40));
        glp.leftMargin = dp(4);
        row.addView(gear, glp);

        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        lp.setMargins(dp(8), dp(8), 0, 0);
        addView(row, lp);
        render();
    }

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private boolean enabled() { return prefs.getBoolean(PerfHud.KEY, false); }

    /** Recibe los FPS reales del motor (puede llamarse desde otro hilo). */
    void onFps(final double f, final double ms) {
        post(() -> {
            fps = f;
            frameMs = ms;
            if (enabled()) updateText();
        });
    }

    private void updateText() {
        hud.setText(PerfHud.text(fps, frameMs));
        hud.setTextColor(PerfHud.color(fps));
    }

    private void render() {
        boolean on = enabled();
        hud.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) {
            updateText();
            if (!ticker) {
                ticker = true;
                handler.postDelayed(tick, 1000);
            }
        } else {
            ticker = false;
            handler.removeCallbacks(tick);
        }
    }

    private void showMenu() {
        final boolean on = enabled();
        new AlertDialog.Builder(act).setTitle("Rendimiento")
                .setItems(new String[]{"HUD de rendimiento (FPS, tiempo de frame, memoria): " + (on ? "activado" : "desactivado")},
                        (d, w) -> {
                            prefs.edit().putBoolean(PerfHud.KEY, !on).apply();
                            render();
                        })
                .setNegativeButton("Cerrar", null).show();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        render();
    }

    @Override
    protected void onDetachedFromWindow() {
        ticker = false;
        handler.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }
}
