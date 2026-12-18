package com.unityport.overlay;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Botones táctiles sobre el juego. Estado por defecto: assets/touch_layout.json (el diseñado en UnityPort).
 * Cambios del jugador: SharedPreferences "unityport_controls" (menú ⚙ dentro del juego).
 */
final class ControlsOverlay extends FrameLayout {

    static final class Btn {
        String label, key; float x, y, size;
        Btn(String label, String key, float x, float y, float size) {
            this.label = label; this.key = key; this.x = x; this.y = y; this.size = size;
        }
    }

    interface IntCb { void run(int v); }

    private final Activity act;
    private final SharedPreferences prefs;
    private final List<Btn> btns = new ArrayList<>();
    private final TextView gear;
    private final LinearLayout bar;
    private boolean editing, hidden;
    private float scale = 1f, alpha = 0.6f;

    ControlsOverlay(Activity a) {
        super(a);
        act = a;
        prefs = a.getSharedPreferences("unityport_controls", 0);
        setMotionEventSplittingEnabled(true);
        scale = prefs.getFloat("scale", 1f);
        alpha = prefs.getFloat("alpha", 0.6f);
        hidden = prefs.getBoolean("hidden", false);
        loadButtons();

        gear = new TextView(a);
        gear.setText("\u2699");
        gear.setTextSize(22);
        gear.setTextColor(Color.WHITE);
        gear.setGravity(Gravity.CENTER);
        gear.setBackgroundColor(0x66000000);
        gear.setAlpha(0.6f);
        gear.setOnClickListener(v -> showMenu());
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.END);
        glp.setMargins(0, dp(8), dp(8), 0);
        addView(gear, glp);

        bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xCC000000);
        bar.setPadding(dp(12), dp(6), dp(12), dp(6));
        TextView t = new TextView(a);
        t.setText("Modo edici\u00F3n: arrastra \u00B7 toca un bot\u00F3n para editarlo  ");
        t.setTextColor(Color.WHITE);
        t.setTextSize(13);
        Button done = new Button(a);
        done.setText("Listo");
        done.setOnClickListener(v -> setEditing(false));
        bar.addView(t);
        bar.addView(done);
        bar.setVisibility(View.GONE);
        addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        rebuild();
    }

    // ---------- datos ----------
    private void loadButtons() {
        btns.clear();
        String json = prefs.getString("layout", null);
        if (json == null) json = readAsset("touch_layout.json");
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                btns.add(new Btn(o.optString("label", "?"), o.optString("key", "Fire1"),
                        (float) o.optDouble("x", 0.5), (float) o.optDouble("y", 0.5), (float) o.optDouble("size", 0.12)));
            }
        } catch (Exception e) {
            btns.add(new Btn("A", "Fire1", 0.85f, 0.70f, 0.12f));
            btns.add(new Btn("B", "Jump", 0.92f, 0.55f, 0.12f));
        }
    }

    private String readAsset(String name) {
        try (InputStream in = act.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (Exception e) { return "[]"; }
    }

    private void save() {
        try {
            JSONArray arr = new JSONArray();
            for (Btn b : btns) {
                JSONObject o = new JSONObject();
                o.put("label", b.label); o.put("key", b.key);
                o.put("x", b.x); o.put("y", b.y); o.put("size", b.size);
                arr.put(o);
            }
            prefs.edit().putString("layout", arr.toString()).putFloat("scale", scale)
                    .putFloat("alpha", alpha).putBoolean("hidden", hidden).apply();
        } catch (Exception ignored) { }
    }

    // ---------- vista ----------
    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private void rebuild() {
        for (int i = getChildCount() - 1; i >= 0; i--) if (getChildAt(i) instanceof BtnView) removeViewAt(i);
        if (!hidden || editing) {
            for (Btn b : btns) {
                BtnView v = new BtnView(b);
                addView(v, new FrameLayout.LayoutParams(dp(60), dp(60), Gravity.TOP | Gravity.LEFT));
                place(v);
            }
        }
        gear.bringToFront();
        bar.bringToFront();
    }

    private void place(BtnView v) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        int s = Math.max(dp(36), (int) (v.b.size * Math.min(w, h) * scale));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
        lp.width = s; lp.height = s;
        lp.leftMargin = clamp((int) (v.b.x * w), 0, Math.max(0, w - s));
        lp.topMargin = clamp((int) (v.b.y * h), 0, Math.max(0, h - s));
        v.setLayoutParams(lp);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        for (int i = 0; i < getChildCount(); i++) if (getChildAt(i) instanceof BtnView) place((BtnView) getChildAt(i));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) { return editing; } // en edición no se filtran toques al juego

    private void setEditing(boolean on) {
        editing = on;
        bar.setVisibility(on ? View.VISIBLE : View.GONE);
        gear.setVisibility(on ? View.GONE : View.VISIBLE);
        if (!on) save();
        rebuild();
    }

    private void inject(String key, boolean down) {
        int code = KeyMap.code(key);
        if (code == KeyEvent.KEYCODE_UNKNOWN) return;
        long now = SystemClock.uptimeMillis();
        KeyEvent ev = new KeyEvent(now, now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        act.dispatchKeyEvent(ev);
    }

    /** Pulsación breve (la usa el botón Atrás del visor web). */
    void tap(final String key) {
        inject(key, true);
        postDelayed(new Runnable() { @Override public void run() { inject(key, false); } }, 90);
    }

    // ---------- botón ----------
    private final class BtnView extends View {
        final Btn b;
        boolean pressed, moved;
        float sx, sy; int sl, st;
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);

        BtnView(Btn b) {
            super(act);
            this.b = b;
            fill.setColor(Color.WHITE);
            ring.setColor(Color.WHITE); ring.setStyle(Paint.Style.STROKE); ring.setStrokeWidth(dp(2));
            text.setColor(Color.BLACK); text.setTextAlign(Paint.Align.CENTER); text.setFakeBoldText(true);
            setAlpha(alpha);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), r = w / 2f;
            fill.setAlpha(pressed ? 230 : 90);
            c.drawCircle(r, r, r - dp(2), fill);
            c.drawCircle(r, r, r - dp(2), ring);
            text.setTextSize(w * 0.38f);
            c.drawText(b.label, r, r - (text.ascent() + text.descent()) / 2f, text);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressed = true; moved = false;
                    if (editing) { sx = e.getRawX(); sy = e.getRawY(); sl = lp.leftMargin; st = lp.topMargin; }
                    else inject(b.key, true);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (editing) {
                        float dx = e.getRawX() - sx, dy = e.getRawY() - sy;
                        if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) moved = true;
                        if (moved) {
                            lp.leftMargin = clamp((int) (sl + dx), 0, Math.max(0, ControlsOverlay.this.getWidth() - getWidth()));
                            lp.topMargin = clamp((int) (st + dy), 0, Math.max(0, ControlsOverlay.this.getHeight() - getHeight()));
                            setLayoutParams(lp);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    pressed = false;
                    if (editing) {
                        if (moved) {
                            b.x = lp.leftMargin / (float) ControlsOverlay.this.getWidth();
                            b.y = lp.topMargin / (float) ControlsOverlay.this.getHeight();
                            save();
                        } else if (e.getActionMasked() == MotionEvent.ACTION_UP) editButton(b);
                    } else inject(b.key, false);
                    invalidate();
                    return true;
                default:
                    return true;
            }
        }
    }

    // ---------- menús ----------
    private void showMenu() {
        String[] items = {
            "Editar posiciones", "Tama\u00F1o de botones", "Transparencia", "A\u00F1adir bot\u00F3n",
            "Restablecer valores por defecto", hidden ? "Mostrar controles" : "Ocultar controles"
        };
        new AlertDialog.Builder(act).setTitle("Controles").setItems(items, (d, i) -> {
            switch (i) {
                case 0: setEditing(true); break;
                case 1: slider("Tama\u00F1o", 50, 200, (int) (scale * 100), v -> { scale = v / 100f; relayout(); }); break;
                case 2: slider("Transparencia", 10, 100, (int) (alpha * 100), v -> { alpha = v / 100f; applyAlpha(); }); break;
                case 3: addButton(); break;
                case 4: prefs.edit().clear().apply(); scale = 1f; alpha = 0.6f; hidden = false; loadButtons(); rebuild(); break;
                case 5: hidden = !hidden; save(); rebuild(); break;
                default:
            }
        }).setNegativeButton("Cerrar", null).show();
    }

    private void relayout() {
        for (int i = 0; i < getChildCount(); i++) if (getChildAt(i) instanceof BtnView) place((BtnView) getChildAt(i));
    }

    private void applyAlpha() {
        for (int i = 0; i < getChildCount(); i++) if (getChildAt(i) instanceof BtnView) getChildAt(i).setAlpha(alpha);
    }

    private void slider(String title, int min, int max, int cur, IntCb cb) {
        SeekBar sb = new SeekBar(act);
        sb.setMax(max - min);
        sb.setProgress(Math.max(0, cur - min));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { cb.run(p + min); }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        LinearLayout box = new LinearLayout(act);
        box.setPadding(dp(24), dp(16), dp(24), 0);
        box.addView(sb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(act).setTitle(title).setView(box)
                .setPositiveButton("OK", (d, w) -> save()).show();
    }

    private void addButton() {
        new AlertDialog.Builder(act).setTitle("Tecla del nuevo bot\u00F3n").setItems(KeyMap.NAMES, (d, i) -> {
            String key = KeyMap.NAMES[i];
            btns.add(new Btn(KeyMap.shortLabel(key), key, 0.45f, 0.45f, 0.12f));
            save();
            setEditing(true);
        }).show();
    }

    private void editButton(Btn b) {
        String[] items = {"Cambiar tecla", "Cambiar etiqueta", "Eliminar"};
        new AlertDialog.Builder(act).setTitle("Bot\u00F3n " + b.label + " (" + b.key + ")").setItems(items, (d, i) -> {
            if (i == 0) {
                new AlertDialog.Builder(act).setTitle("Tecla").setItems(KeyMap.NAMES, (d2, j) -> {
                    b.key = KeyMap.NAMES[j]; save(); rebuild();
                }).show();
            } else if (i == 1) {
                EditText et = new EditText(act);
                et.setText(b.label);
                new AlertDialog.Builder(act).setTitle("Etiqueta").setView(et)
                        .setPositiveButton("OK", (d2, w) -> {
                            String s = et.getText().toString().trim();
                            if (!s.isEmpty()) { b.label = s.length() > 3 ? s.substring(0, 3) : s; save(); rebuild(); }
                        }).show();
            } else {
                btns.remove(b); save(); rebuild();
            }
        }).setNegativeButton("Cancelar", null).show();
    }
}
