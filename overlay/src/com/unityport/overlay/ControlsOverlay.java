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
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Botones t\u00E1ctiles (o joystick) sobre el juego. Estado por defecto: assets/touch_layout.json.
 * Cambios del jugador: SharedPreferences "unityport_controls" (men\u00FA \u2699 dentro del juego).
 */
final class ControlsOverlay extends FrameLayout {

    /** Ajustes que dependen de la actividad (FPS, registro, renderizador, mandos). Puede ser null. */
    interface Callbacks {
        void onSettingChanged(String key);
        String padStatus();
        boolean rendererSupported();
        /** Unity no expone sus FPS reales ni tiene bot\u00F3n de registro: esas actividades devuelven false. */
        default boolean fpsSupported() { return true; }
        default boolean logSupported() { return true; }
        /** Diagn\u00F3stico: avisa de las primeras teclas inyectadas. */
        default void onInject(String what) { }
    }

    static final class Btn {
        String label, key; float x, y, size;
        Btn(String label, String key, float x, float y, float size) {
            this.label = label; this.key = key; this.x = x; this.y = y; this.size = size;
        }
    }

    interface IntCb { void run(int v); }
    private interface Act { void run(); }

    private final Activity act;
    private final SharedPreferences prefs;
    private final Callbacks cb;
    private final java.util.HashSet<Integer> held = new java.util.HashSet<>();
    private int injectLogged = 0;
    private final List<Btn> btns = new ArrayList<>();
    private final TextView gear;
    private final LinearLayout bar;
    private boolean editing, hidden, stickMode, padConnected;
    private float scale = 1f, alpha = 0.6f;

    ControlsOverlay(Activity a) { this(a, null); }

    ControlsOverlay(Activity a, Callbacks callbacks) {
        super(a);
        act = a;
        cb = callbacks;
        prefs = a.getSharedPreferences("unityport_controls", 0);
        setMotionEventSplittingEnabled(true);
        scale = prefs.getFloat("scale", 1f);
        alpha = prefs.getFloat("alpha", 0.6f);
        hidden = prefs.getBoolean("hidden", false);
        stickMode = prefs.getBoolean("stick", false);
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
    private static boolean isDir(String k) { return k.equals("Up") || k.equals("Down") || k.equals("Left") || k.equals("Right"); }

    private void rebuild() {
        releaseAll();
        for (int i = getChildCount() - 1; i >= 0; i--) {
            View c = getChildAt(i);
            if (c instanceof BtnView || c instanceof StickView) removeViewAt(i);
        }
        boolean showTouch = editing || (!hidden && !padConnected);
        if (showTouch) {
            boolean useStick = stickMode && !editing && hasDirButtons();
            for (Btn b : btns) {
                if (useStick && isDir(b.key)) continue;
                BtnView v = new BtnView(b);
                addView(v, new FrameLayout.LayoutParams(dp(60), dp(60), Gravity.TOP | Gravity.LEFT));
                place(v);
            }
            if (useStick) {
                StickView sv = new StickView();
                addView(sv, new FrameLayout.LayoutParams(dp(120), dp(120), Gravity.TOP | Gravity.LEFT));
                placeStick(sv);
            }
        }
        gear.bringToFront();
        bar.bringToFront();
    }

    private boolean hasDirButtons() {
        for (Btn b : btns) if (isDir(b.key)) return true;
        return false;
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

    /** El joystick ocupa el \u00E1rea que ocupar\u00EDa la cruceta (caja que encierra los 4 botones direccionales). */
    private void placeStick(StickView v) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -1, bt = -1;
        for (Btn b : btns) {
            if (!isDir(b.key)) continue;
            float s = Math.max(dp(36), b.size * Math.min(w, h) * scale);
            float x = b.x * w, y = b.y * h;
            l = Math.min(l, x); t = Math.min(t, y); r = Math.max(r, x + s); bt = Math.max(bt, y + s);
        }
        int d = Math.max(dp(110), (int) Math.max(r - l, bt - t));
        int cx = (int) ((l + r) / 2), cy = (int) ((t + bt) / 2);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
        lp.width = d; lp.height = d;
        lp.leftMargin = clamp(cx - d / 2, 0, Math.max(0, w - d));
        lp.topMargin = clamp(cy - d / 2, 0, Math.max(0, h - d));
        v.setLayoutParams(lp);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        relayout();
    }

    private void relayout() {
        for (int i = 0; i < getChildCount(); i++) {
            View c = getChildAt(i);
            if (c instanceof BtnView) place((BtnView) c);
            else if (c instanceof StickView) placeStick((StickView) c);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) { return editing; } // en edici\u00F3n no se filtran toques al juego

    private void setEditing(boolean on) {
        releaseAll();
        editing = on;
        bar.setVisibility(on ? View.VISIBLE : View.GONE);
        gear.setVisibility(on ? View.GONE : View.VISIBLE);
        if (!on) save();
        rebuild();
    }

    /** Un mando conectado oculta los controles t\u00E1ctiles (si el jugador lo permite). */
    void setPadConnected(boolean connected) {
        if (padConnected != connected) { padConnected = connected; rebuild(); }
    }

    void injectCode(int code, boolean down) {
        if (code == KeyEvent.KEYCODE_UNKNOWN) return;
        if (down) held.add(code); else held.remove(code);
        if (cb != null && injectLogged < 40) {
            injectLogged++;
            cb.onInject(KeyEvent.keyCodeToString(code) + (down ? " abajo" : " arriba"));
        }
        long now = SystemClock.uptimeMillis();
        KeyEvent ev = new KeyEvent(now, now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        act.dispatchKeyEvent(ev);
    }

    /** Suelta todas las teclas que sigan "pulsadas" (foco perdido, men\u00FA abierto o botones reconstruidos). */
    void releaseAll() {
        if (held.isEmpty()) return;
        for (Integer c : new ArrayList<>(held)) injectCode(c, false);
        held.clear();
    }

    @Override
    protected void onDetachedFromWindow() {
        releaseAll();
        super.onDetachedFromWindow();
    }

    private void inject(String key, boolean down) { injectCode(KeyMap.code(key), down); }

    /** Pulsaci\u00F3n breve (la usa el bot\u00F3n Atr\u00E1s del visor web). */
    void tap(final String key) {
        inject(key, true);
        postDelayed(new Runnable() { @Override public void run() { inject(key, false); } }, 90);
    }

    // ---------- bot\u00F3n ----------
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

    // ---------- joystick ----------
    /** Joystick anal\u00F3gico que env\u00EDa las flechas del teclado (8 direcciones). */
    private final class StickView extends View {
        private int pointerId = -1;
        private float kx, ky;
        private boolean up, down, left, right;
        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        StickView() {
            super(act);
            basePaint.setColor(Color.WHITE); basePaint.setAlpha(45);
            ringPaint.setColor(Color.WHITE); ringPaint.setStyle(Paint.Style.STROKE); ringPaint.setStrokeWidth(dp(2));
            knobPaint.setColor(Color.WHITE);
            setAlpha(alpha);
        }

        @Override
        protected void onDraw(Canvas c) {
            float r = getWidth() / 2f;
            c.drawCircle(r, r, r - dp(2), basePaint);
            c.drawCircle(r, r, r - dp(2), ringPaint);
            knobPaint.setAlpha(pointerId >= 0 ? 220 : 140);
            c.drawCircle(r + kx, r + ky, r * 0.38f, knobPaint);
        }

        private void update(float x, float y) {
            float r = getWidth() / 2f;
            float dx = x - r, dy = y - r;
            float dist = (float) Math.hypot(dx, dy), max = r * 0.55f;
            if (dist > max && dist > 0) { dx = dx / dist * max; dy = dy / dist * max; }
            kx = dx; ky = dy;
            float dz = r * 0.22f;
            apply(dx < -dz, dx > dz, dy < -dz, dy > dz);
            invalidate();
        }

        private void apply(boolean l, boolean r, boolean u, boolean d) {
            if (l != left) { left = l; injectCode(KeyEvent.KEYCODE_DPAD_LEFT, l); }
            if (r != right) { right = r; injectCode(KeyEvent.KEYCODE_DPAD_RIGHT, r); }
            if (u != up) { up = u; injectCode(KeyEvent.KEYCODE_DPAD_UP, u); }
            if (d != down) { down = d; injectCode(KeyEvent.KEYCODE_DPAD_DOWN, d); }
        }

        private void release() {
            pointerId = -1; kx = 0; ky = 0;
            apply(false, false, false, false);
            invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN:
                    if (pointerId == -1) {
                        int idx = e.getActionIndex();
                        pointerId = e.getPointerId(idx);
                        update(e.getX(idx), e.getY(idx));
                    }
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int idx = e.findPointerIndex(pointerId);
                    if (idx >= 0) update(e.getX(idx), e.getY(idx));
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP: {
                    if (e.getPointerId(e.getActionIndex()) == pointerId) release();
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    release();
                    return true;
                default:
                    return true;
            }
        }
    }

    // ---------- men\u00FAs ----------
    private boolean flag(String key, boolean def) { return prefs.getBoolean(key, def); }
    private static String onOff(boolean v) { return v ? "activado" : "desactivado"; }

    private void toggle(String key, boolean def) {
        prefs.edit().putBoolean(key, !prefs.getBoolean(key, def)).apply();
        if (cb != null) cb.onSettingChanged(key);
    }

    private void showMenu() {
        releaseAll();
        final List<String> labels = new ArrayList<>();
        final List<Act> acts = new ArrayList<>();

        labels.add("Editar posiciones");
        acts.add(() -> setEditing(true));
        labels.add("Tama\u00F1o de botones");
        acts.add(() -> slider("Tama\u00F1o", 50, 200, (int) (scale * 100), v -> { scale = v / 100f; relayout(); }));
        labels.add("Transparencia");
        acts.add(() -> slider("Transparencia", 10, 100, (int) (alpha * 100), v -> { alpha = v / 100f; applyAlpha(); }));
        labels.add("A\u00F1adir bot\u00F3n");
        acts.add(this::addButton);
        labels.add("Direccional: " + (stickMode ? "JOYSTICK (tocar para cambiar a cruceta)" : "CRUCETA (tocar para cambiar a joystick)"));
        acts.add(() -> {
            stickMode = !stickMode;
            prefs.edit().putBoolean("stick", stickMode).apply();
            rebuild();
        });

        if (cb != null) {
            if (cb.fpsSupported()) {
                labels.add("HUD de rendimiento (FPS, tiempo de frame, memoria): " + onOff(flag("fps", false)));
            acts.add(() -> toggle("fps", false));
            }
            if (cb.logSupported()) {
                labels.add("Bot\u00F3n de registro (Log): " + onOff(flag("log", true)));
            acts.add(() -> toggle("log", true));
            }
            if (cb.fpsSupported()) {
                labels.add("Modo ligero (sin HUD ni registros, m\u00E1s fluido): " + onOff(flag("lite", false)));
                acts.add(() -> toggle("lite", false));
            }
            labels.add("Limitar a 60 Hz (ahorra bater\u00EDa): " + onOff(flag("hz60", true)));
            acts.add(() -> toggle("hz60", true));
            if (cb.rendererSupported()) {
                final String r = prefs.getString("renderer", "auto");
                labels.add("Renderizador (RPG Maker): " + r + " \u2192 cambiar (recarga el juego)");
                acts.add(() -> {
                    String next = r.equals("auto") ? "webgl" : r.equals("webgl") ? "canvas" : "auto";
                    prefs.edit().putString("renderer", next).apply();
                    cb.onSettingChanged("renderer");
                });
            }
            labels.add("Ocultar controles t\u00E1ctiles con mando: " + (flag("autohide", true) ? "s\u00ED" : "no"));
            acts.add(() -> toggle("autohide", true));
            labels.add("Mandos: " + cb.padStatus());
            acts.add(() -> Toast.makeText(act, "Mandos: " + cb.padStatus(), Toast.LENGTH_LONG).show());
        }

        labels.add("Restablecer valores por defecto");
        acts.add(() -> {
            prefs.edit().clear().apply();
            scale = 1f; alpha = 0.6f; hidden = false; stickMode = false;
            loadButtons(); rebuild();
            if (cb != null) cb.onSettingChanged("reset");
        });
        labels.add(hidden ? "Mostrar controles" : "Ocultar controles");
        acts.add(() -> { hidden = !hidden; save(); rebuild(); });

        new AlertDialog.Builder(act).setTitle("Controles y opciones")
                .setItems(labels.toArray(new String[0]), (d, i) -> acts.get(i).run())
                .setNegativeButton("Cerrar", null).show();
    }

    private void applyAlpha() {
        for (int i = 0; i < getChildCount(); i++) {
            View c = getChildAt(i);
            if (c instanceof BtnView || c instanceof StickView) c.setAlpha(alpha);
        }
    }

    private void slider(String title, int min, int max, int cur, IntCb callback) {
        SeekBar sb = new SeekBar(act);
        sb.setMax(max - min);
        sb.setProgress(Math.max(0, cur - min));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { callback.run(p + min); }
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
