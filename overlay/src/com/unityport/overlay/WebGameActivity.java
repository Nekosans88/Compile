package com.unityport.overlay;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ComponentCallbacks2;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.hardware.input.InputManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.MimeTypeMap;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ejecuta un juego HTML5 / RPG Maker MV-MZ / TyranoScript empaquetado en assets/www (sin NW.js).
 * Incluye controles editables (cruceta o joystick), mandos inal\u00E1mbricos, contador de FPS y registro de errores.
 */
public class WebGameActivity extends Activity {
    private static final String HOST = "game.local";
    private static final int MAX_LOG = 800;

    private WebView web;
    private ControlsOverlay overlay;
    private TextView badge, fpsView;
    private SharedPreferences prefs;
    private String entry = "index.html";
    private String kind = "html5";
    private String currentRenderer = "auto";
    private boolean lowQuality;
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private int errors = 0;
    private volatile boolean fpsEnabled = false;
    private volatile boolean logEnabled = true;
    private final AtomicInteger reqCount = new AtomicInteger();
    private final AtomicInteger aliasCount = new AtomicInteger();
    private final HashMap<String, String[]> dirCache = new HashMap<>();
    private final ArrayList<String> padNames = new ArrayList<>();
    private boolean padLeft, padRight, padUp, padDown;
    private InputManager inputManager;

    // ---------- ciclo de vida ----------
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        prefs = getSharedPreferences("unityport_controls", 0);
        entry = readAsset("webgame_entry.txt", "index.html").trim();
        kind = readAsset("webgame_kind.txt", "html5").trim();
        lowQuality = readAsset("unityport_quality.txt", "medium").trim().equals("low");
        currentRenderer = prefs.contains("renderer") ? prefs.getString("renderer", "auto")
                : (lowQuality ? "canvas" : "auto");
        boolean rpg = kind.startsWith("rpg");

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(rpg ? Color.BLACK : Color.WHITE);
        web = new WebView(this);
        web.setBackgroundColor(rpg ? Color.BLACK : Color.WHITE);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setCacheMode(lowQuality ? WebSettings.LOAD_NO_CACHE : WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 26) s.setOffscreenPreRaster(false);
        WebView.setWebContentsDebuggingEnabled(!lowQuality);
        if (!lowQuality) web.clearCache(true); // evita servir archivos viejos si se vuelve a crear el APK
        web.addJavascriptInterface(new Bridge(), "UnityPortBridge");
        web.setWebViewClient(Build.VERSION.SDK_INT >= 26 ? new AssetClient26() : new AssetClient());
        web.setWebChromeClient(new Chrome());
        web.setLayerType(View.LAYER_TYPE_HARDWARE, null); // composici\u00F3n por GPU
        if (Build.VERSION.SDK_INT >= 26) web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = new ControlsOverlay(this, callbacks);
        root.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        badge = new TextView(this);
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(12);
        badge.setBackgroundColor(0x99000000);
        badge.setPadding(dp(10), dp(6), dp(10), dp(6));
        badge.setOnClickListener(v -> showLog());
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        blp.setMargins(dp(8), dp(8), 0, 0);
        root.addView(badge, blp);

        fpsView = new TextView(this);
        fpsView.setTextColor(0xFF7CFC7C);
        fpsView.setTextSize(12);
        fpsView.setBackgroundColor(0x99000000);
        fpsView.setPadding(dp(10), dp(6), dp(10), dp(6));
        fpsView.setText("-- FPS");
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        flp.setMargins(0, dp(8), 0, 0);
        root.addView(fpsView, flp);

        setContentView(root);
        hideSystemUi();
        updateBadge();
        applySettings(false);

        inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        inputManager.registerInputDeviceListener(padListener, new Handler(Looper.getMainLooper()));
        checkPads(true);

        addLog("tipo=" + kind + " entrada=" + entry + " Android " + Build.VERSION.RELEASE);
        try {
            String[] top = getAssets().list("www");
            addLog("assets/www: " + (top == null ? "NO EXISTE" : top.length + " elementos " + Arrays.toString(
                    top.length > 15 ? Arrays.copyOf(top, 15) : top)));
            getAssets().open("www/" + entry).close();
        } catch (IOException e) {
            countError("No existe assets/www/" + entry + " dentro del APK (el empaquetado no copi\u00F3 el juego)");
        }
        web.loadUrl(startUrl());
        web.requestFocus();
    }

    private String startUrl() {
        String q = "";
        if (kind.startsWith("rpg")) {
            if ("webgl".equals(currentRenderer)) q = "?webgl";
            else if ("canvas".equals(currentRenderer)) q = "?canvas";
        }
        return "https://" + HOST + "/" + entry + q;
    }

    // ---------- ajustes ----------
    private final ControlsOverlay.Callbacks callbacks = new ControlsOverlay.Callbacks() {
        @Override public void onSettingChanged(final String key) {
            runOnUiThread(() -> {
                applySettings(true);
                if (key.equals("autohide") || key.equals("reset")) checkPads(false);
            });
        }
        @Override public String padStatus() {
            return padNames.isEmpty() ? "ninguno conectado" : TextUtils.join(", ", padNames);
        }
        @Override public boolean rendererSupported() { return kind.startsWith("rpg"); }
        @Override public void onInject(String what) { addLog("entrada: " + what); }
    };

    private void applySettings(boolean allowReload) {
        boolean lite = prefs.getBoolean("lite", lowQuality);
        fpsEnabled = prefs.getBoolean("fps", false) && !lite;
        logEnabled = prefs.getBoolean("log", true) && !lite;
        fpsView.setVisibility(fpsEnabled ? View.VISIBLE : View.GONE);
        badge.setVisibility(logEnabled ? View.VISIBLE : View.GONE);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.preferredRefreshRate = prefs.getBoolean("hz60", true) ? 60f : 0f;
        getWindow().setAttributes(lp);
        String r = prefs.contains("renderer") ? prefs.getString("renderer", "auto")
                : (lowQuality ? "canvas" : "auto");
        if (allowReload && !r.equals(currentRenderer)) {
            currentRenderer = r;
            web.loadUrl(startUrl());
        }
    }

    /** Puente con JavaScript: recibe los FPS reales del bucle del juego (requestAnimationFrame). */
    private final class Bridge {
        @JavascriptInterface public boolean fpsOn() { return fpsEnabled; }
        @JavascriptInterface public void fps(final int n) {
            runOnUiThread(() -> {
                fpsView.setText(n + " FPS");
                fpsView.setTextColor(n >= 55 ? 0xFF7CFC7C : n >= 30 ? 0xFFFFD54F : 0xFFFF6E6E);
            });
        }
    }

    // ---------- mandos inal\u00E1mbricos ----------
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
            if (announce && (pad || (src & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD))
                addLog("dispositivo de entrada: " + d.getName() + " fuentes=0x" + Integer.toHexString(src) + (pad ? " [mando]" : ""));
        }
        boolean was = !padNames.isEmpty();
        padNames.clear();
        padNames.addAll(names);
        boolean now = !padNames.isEmpty();
        overlay.setPadConnected(now && prefs.getBoolean("autohide", true));
        if (announce && was != now) {
            Toast.makeText(this, now ? "Mando detectado: " + TextUtils.join(", ", padNames) : "Mando desconectado",
                    Toast.LENGTH_LONG).show();
            addLog(now ? "mando: " + TextUtils.join(", ", padNames) : "mando desconectado");
        }
    }

    private static int padMap(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: return KeyEvent.KEYCODE_ENTER;
            case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BUTTON_START: return KeyEvent.KEYCODE_ESCAPE;
            case KeyEvent.KEYCODE_BUTTON_X: return KeyEvent.KEYCODE_SHIFT_LEFT;
            case KeyEvent.KEYCODE_BUTTON_Y: return KeyEvent.KEYCODE_CTRL_LEFT;
            case KeyEvent.KEYCODE_BUTTON_L1: return KeyEvent.KEYCODE_PAGE_UP;
            case KeyEvent.KEYCODE_BUTTON_R1: return KeyEvent.KEYCODE_PAGE_DOWN;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return KeyEvent.KEYCODE_TAB;
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT: return code;
            default: return KeyEvent.KEYCODE_UNKNOWN;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int src = e.getSource();
        boolean fromPad = (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
        if (fromPad && overlay != null) {
            int m = padMap(e.getKeyCode());
            if (m != KeyEvent.KEYCODE_UNKNOWN) {
                if (e.getRepeatCount() == 0) overlay.injectCode(m, e.getAction() == KeyEvent.ACTION_DOWN);
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent ev) {
        if ((ev.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                && ev.getActionMasked() == MotionEvent.ACTION_MOVE && overlay != null) {
            float x = ev.getAxisValue(MotionEvent.AXIS_X), y = ev.getAxisValue(MotionEvent.AXIS_Y);
            float hx = ev.getAxisValue(MotionEvent.AXIS_HAT_X), hy = ev.getAxisValue(MotionEvent.AXIS_HAT_Y);
            float ax = Math.abs(hx) > 0.5f ? hx : x, ay = Math.abs(hy) > 0.5f ? hy : y;
            boolean l = ax < -0.5f, r = ax > 0.5f, u = ay < -0.5f, d = ay > 0.5f;
            if (l != padLeft) { padLeft = l; overlay.injectCode(KeyEvent.KEYCODE_DPAD_LEFT, l); }
            if (r != padRight) { padRight = r; overlay.injectCode(KeyEvent.KEYCODE_DPAD_RIGHT, r); }
            if (u != padUp) { padUp = u; overlay.injectCode(KeyEvent.KEYCODE_DPAD_UP, u); }
            if (d != padDown) { padDown = d; overlay.injectCode(KeyEvent.KEYCODE_DPAD_DOWN, d); }
            return true;
        }
        return super.dispatchGenericMotionEvent(ev);
    }

    // ---------- registro ----------
    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private void addLog(final String line) {
        runOnUiThread(() -> {
            if (log.size() >= MAX_LOG) log.removeFirst();
            log.add(line);
        });
    }

    private void countError(final String line) {
        runOnUiThread(() -> {
            errors++;
            if (log.size() >= MAX_LOG) log.removeFirst();
            log.add("ERROR: " + line);
            updateBadge();
        });
    }

    private void updateBadge() {
        badge.setText("Log (" + errors + ")");
        badge.setBackgroundColor(errors > 0 ? 0xCCB00020 : 0x99000000);
    }

    private void showLog() {
        final StringBuilder sb = new StringBuilder();
        for (String l : log) sb.append(l).append('\n');
        final String text = sb.length() == 0 ? "(sin mensajes)" : sb.toString();
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(11);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle("Registro (" + errors + " errores)").setView(sv)
                .setPositiveButton("Copiar", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("registro", text));
                })
                .setNeutralButton("Recargar", (d, w) -> web.loadUrl(startUrl()))
                .setNegativeButton("Cerrar", null).show();
    }

    // ---------- resoluci\u00F3n de archivos ----------
    private String[] listDir(String dir) {
        synchronized (dirCache) {
            String[] r = dirCache.get(dir);
            if (r == null) {
                try { r = getAssets().list(dir.isEmpty() ? "www" : "www/" + dir); } catch (IOException e) { r = null; }
                if (r == null) r = new String[0];
                dirCache.put(dir, r);
            }
            return r;
        }
    }

    private String matchDir(String dir) {
        String cur = "";
        for (String p : dir.split("/")) {
            String[] list = listDir(cur);
            String found = null;
            for (String f : list) if (f.equals(p)) { found = f; break; }
            if (found == null) for (String f : list) if (f.equalsIgnoreCase(p)) { found = f; break; }
            if (found == null) return null;
            cur = cur.isEmpty() ? found : cur + "/" + found;
        }
        return cur;
    }

    /** Windows no distingue may\u00FAsculas; Android s\u00ED. Devuelve la ruta real del archivo o null. */
    private String matchCase(String path) {
        int slash = path.lastIndexOf('/');
        String dir = slash < 0 ? "" : path.substring(0, slash);
        String name = slash < 0 ? path : path.substring(slash + 1);
        String realDir = dir.isEmpty() ? "" : matchDir(dir);
        if (realDir == null) return null;
        String[] list = listDir(realDir);
        for (String f : list) if (f.equals(name)) return realDir.isEmpty() ? f : realDir + "/" + f;
        for (String f : list) if (f.equalsIgnoreCase(name)) return realDir.isEmpty() ? f : realDir + "/" + f;
        return null;
    }

    /** RPG Maker pide .m4a en m\u00F3viles; si el juego solo trae .ogg se sirve el .ogg. */
    private String resolveAsset(String path) {
        String r = matchCase(path);
        if (r != null) return r;
        String low = path.toLowerCase();
        String alt = null;
        if (low.endsWith(".m4a")) alt = path.substring(0, path.length() - 4) + ".ogg";
        else if (low.endsWith(".rpgmvm")) alt = path.substring(0, path.length() - 7) + ".rpgmvo";
        else if (low.endsWith(".m4a_")) alt = path.substring(0, path.length() - 5) + ".ogg_";
        return alt == null ? null : matchCase(alt);
    }

    /** Qu\u00E9 teclas, toques o mandos cree RPG Maker que est\u00E1n pulsados (para cazar entradas "atascadas"). */
    private static final String INPUT_JS =
        "(function(){try{var o=[];if(window.Input&&Input._currentState){var k=[];"
        + "for(var x in Input._currentState){if(Input._currentState[x])k.push(x)}o.push('Input pulsado=['+k.join(',')+']')}"
        + "if(window.TouchInput&&TouchInput.isPressed){o.push('touch='+TouchInput.isPressed())}"
        + "o.push('gamepads='+(navigator.getGamepads?navigator.getGamepads().length:'n/d'));return o.join(' | ')}"
        + "catch(e){return 'err '+e}})()";

    private void inputSnapshot(final int ms) {
        web.postDelayed(() -> web.evaluateJavascript(INPUT_JS, v -> addLog("estado de entrada +" + (ms / 1000) + "s: " + v)), ms);
    }

    /** Si el motor RPG Maker carg\u00F3 pero la escena de arranque no se inici\u00F3, la inicia (evita la pantalla negra). */
    private static final String BOOT_JS =
        "(function(){try{if(typeof SceneManager==='undefined'||typeof Scene_Boot==='undefined')return 'sin motor';"
        + "if(SceneManager._scene)return 'escena='+SceneManager._scene.constructor.name;"
        + "if(SceneManager._nextScene)return 'iniciando';"
        + "SceneManager.run(Scene_Boot);return 'arranque forzado';}catch(e){return 'err '+e}})()";

    private void bootCheck(final int ms) {
        web.postDelayed(() -> { if (web != null) web.evaluateJavascript(BOOT_JS, v -> addLog("arranque: " + v)); }, ms);
    }

    /** WAV mudo de 0,1 s (8 kHz, 8 bits, mono). */
    private static final byte[] SILENT_WAV = buildSilentWav();

    private static byte[] buildSilentWav() {
        int n = 800;
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(44 + n).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.put("RIFF".getBytes()).putInt(36 + n).put("WAVE".getBytes()).put("fmt ".getBytes()).putInt(16)
          .putShort((short) 1).putShort((short) 1).putInt(8000).putInt(8000).putShort((short) 1).putShort((short) 8)
          .put("data".getBytes()).putInt(n);
        for (int i = 0; i < n; i++) bb.put((byte) 0x80);
        return bb.array();
    }

    /** En LOW: limita a 30 FPS y fuerza densidad 1 para aliviar GPU y memoria. */
    private static final String LOW_SNIPPET =
        "<script>(function(){try{Object.defineProperty(window,'devicePixelRatio',{get:function(){return 1}})}catch(e){}"
        + "var r=window.requestAnimationFrame;if(r){var last=0;window.requestAnimationFrame=function(cb){return r.call(window,function(t){"
        + "if(t-last>=32){last=t;cb(t)}else{window.requestAnimationFrame(cb)}})}}})();</script>";

    private static final String HEAD_SNIPPET =
        "<style>html,body{touch-action:none;overscroll-behavior:none;-webkit-user-select:none;user-select:none;"
        + "-webkit-tap-highlight-color:transparent}</style>"
        // RPG Maker MZ no tiene Html5Audio (existe en MV). Los plugins de MV lo usan y rompen el arranque.
        + "<script>(function(){if(typeof window.Html5Audio==='undefined'){var H=function(){};"
        + "H.prototype={initialize:function(){},setup:function(){},clear:function(){},isPlaying:function(){return false},"
        + "isReady:function(){return false},addLoadListener:function(){},removeLoadListener:function(){},"
        + "addErrorListener:function(){},removeErrorListener:function(){},play:function(){},stop:function(){},"
        + "seek:function(){},fadeIn:function(){},fadeOut:function(){},volume:0,pitch:1,pan:0};window.Html5Audio=H;}"
        // Android WebView bloquea el evento unload: se cambia por pagehide.
        + "var wl=window.addEventListener.bind(window);window.addEventListener=function(t,f,o){if(t==='unload'){t='pagehide'}"
        + "return wl(t,f,o)};})();</script>"
        + "<script>(function(){var a=EventTarget.prototype.addEventListener;"
        + "EventTarget.prototype.addEventListener=function(t,f,o){"
        + "if(t==='touchstart'||t==='touchmove'||t==='touchend'||t==='wheel'||t==='mousewheel'){"
        + "if(o===undefined||o===null||typeof o==='boolean'){o={capture:!!o,passive:false}}"
        + "else if(typeof o==='object'){o=Object.assign({},o,{passive:false})}}"
        + "return a.call(this,t,f,o)}})();"
        + "(function(){var n=0,t=performance.now();function f(now){n++;if(now-t>=1000){"
        + "try{if(UnityPortBridge.fpsOn())UnityPortBridge.fps(Math.round(n*1000/(now-t)))}catch(e){}"
        + "n=0;t=now}requestAnimationFrame(f)}requestAnimationFrame(f)})();"
        + "try{Object.defineProperty(navigator,'getGamepads',{value:function(){return []}})}catch(e){}</script>";

    /** Inserta el fragmento justo despu\u00E9s de <head ...> sin re-codificar el texto del juego. */
    private static byte[] injectHead(byte[] html, String snippet) {
        byte[] ins = snippet.getBytes();
        int at = 0;
        for (int i = 0; i + 5 < html.length; i++) {
            if (html[i] == '<' && (html[i + 1] | 32) == 'h' && (html[i + 2] | 32) == 'e'
                    && (html[i + 3] | 32) == 'a' && (html[i + 4] | 32) == 'd'
                    && (html[i + 5] == '>' || html[i + 5] == ' ' || html[i + 5] == '\n' || html[i + 5] == '\r' || html[i + 5] == '\t')) {
                int j = i + 5;
                while (j < html.length && html[j] != '>') j++;
                at = Math.min(html.length, j + 1);
                break;
            }
        }
        byte[] out = new byte[html.length + ins.length];
        System.arraycopy(html, 0, out, 0, at);
        System.arraycopy(ins, 0, out, at, ins.length);
        System.arraycopy(html, at, out, at + ins.length, html.length - at);
        return out;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private String readAsset(String name, String fallback) {
        try (InputStream in = getAssets().open(name)) {
            return new String(readAll(in), "UTF-8");
        } catch (Exception e) { return fallback; }
    }

    // ---------- consola y di\u00E1logos de JavaScript ----------
    private int consoleCount = 0, sameErr = 0;
    private String lastErr = "";

    private final class Chrome extends WebChromeClient {
        @Override
        public boolean onConsoleMessage(ConsoleMessage m) {
            boolean isError = m.messageLevel() == ConsoleMessage.MessageLevel.ERROR;
            if (!logEnabled && !isError) return true;
            if (!isError && ++consoleCount > 300) return true; // evita que un plugin muy hablador frene el juego
            String msg = m.message() == null ? "" : m.message();
            if (msg.contains("Unable to preventDefault inside passive") || msg.contains("willReadFrequently")) return true;
            if (isError) {
                if (msg.equals(lastErr)) { if (++sameErr > 3) return true; } else { lastErr = msg; sameErr = 0; }
            }
            String src = m.sourceId() == null ? "" : m.sourceId().replace("https://" + HOST + "/", "");
            String line = m.messageLevel() + ": " + msg + "  (" + src + ":" + m.lineNumber() + ")";
            if (isError) countError(line); else addLog(line);
            return true;
        }

        @Override
        public boolean onJsAlert(WebView view, String url, String message, final JsResult result) {
            addLog("alert: " + message);
            new AlertDialog.Builder(WebGameActivity.this).setMessage(message)
                    .setPositiveButton("OK", (d, w) -> result.confirm())
                    .setOnCancelListener(d -> result.cancel()).show();
            return true;
        }

        @Override
        public boolean onJsConfirm(WebView view, String url, String message, final JsResult result) {
            new AlertDialog.Builder(WebGameActivity.this).setMessage(message)
                    .setPositiveButton("OK", (d, w) -> result.confirm())
                    .setNegativeButton("Cancelar", (d, w) -> result.cancel())
                    .setOnCancelListener(d -> result.cancel()).show();
            return true;
        }
    }

    /** Sirve los archivos de assets/www como si fueran un sitio https, para que XHR, audio y fuentes funcionen. */
    private class AssetClient extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri u = request.getUrl();
            if (!HOST.equals(u.getHost())) return null;
            String path = u.getPath();
            if (path == null || path.equals("/")) path = "/" + entry;
            path = path.substring(1);
            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            String real = resolveAsset(path);
            if (real == null) {
                String lp = path.toLowerCase();
                // Audio opcional que el juego pide y no trae: se sirve silencio para que no falle la escena.
                if (lp.endsWith(".ogg") || lp.endsWith(".mp3") || lp.endsWith(".m4a") || lp.endsWith(".wav")) {
                    addLog("audio faltante (se usa silencio): " + path);
                    return new WebResourceResponse("audio/wav", null, 200, "OK", headers, new ByteArrayInputStream(SILENT_WAV));
                }
                if (!path.equals("favicon.ico")) countError("404 no encontrado: " + path);
                return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", headers, new ByteArrayInputStream(new byte[0]));
            }
            if (!real.equals(path) && aliasCount.incrementAndGet() <= 40) addLog("alias: " + path + " -> " + real);
            try {
                if (kind.equals("tyrano") && real.equals("data/system/Config.tjs")) {
                    try (InputStream cin = getAssets().open("www/" + real)) {
                        String t = new String(readAll(cin), "UTF-8");
                        String patched = t.replaceAll("(?m)^([ \\t]*;?[ \\t]*configSave[ \\t]*=[ \\t]*)\\S+", "$1webstorage");
                        addLog(patched.equals(t) ? "Config.tjs: configSave no se modific\u00F3" : "Config.tjs: configSave forzado a webstorage");
                        return new WebResourceResponse("text/plain", "UTF-8", 200, "OK", headers,
                                new ByteArrayInputStream(patched.getBytes("UTF-8")));
                    }
                }
                if (real.equals(entry)) {
                    try (InputStream hin = getAssets().open("www/" + real)) {
                        byte[] html = injectHead(readAll(hin), lowQuality ? LOW_SNIPPET + HEAD_SNIPPET : HEAD_SNIPPET);
                        return new WebResourceResponse("text/html", "UTF-8", 200, "OK", headers, new ByteArrayInputStream(html));
                    }
                }
                InputStream in = getAssets().open("www/" + real);
                if (reqCount.incrementAndGet() <= 150) addLog("GET " + path);
                String mime = mimeOf(real);
                boolean text = mime.startsWith("text/") || mime.equals("application/javascript") || mime.equals("application/json");
                headers.put("Cache-Control", "max-age=86400"); // el visor reutiliza im\u00E1genes y audio ya cargados
                return new WebResourceResponse(mime, text ? "UTF-8" : null, 200, "OK", headers, in);
            } catch (IOException e) {
                countError("No se pudo leer " + real + ": " + e);
                return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", headers, new ByteArrayInputStream(new byte[0]));
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            countError(error.getDescription() + " <- " + request.getUrl());
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            addLog("p\u00E1gina cargada: " + url);
            inputSnapshot(2000); inputSnapshot(6000); inputSnapshot(12000);
            bootCheck(6000);
        }

    }

    /** onRenderProcessGone existe desde API 26: se a\u00EDsla para no cargar esta clase en Android 7. */
    private final class AssetClient26 extends AssetClient {
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            countError("El proceso del WebView termin\u00F3 (fallo=" + detail.didCrash() + "). Reinicia el juego.");
            return true;
        }
    }

    private static String mimeOf(String p) {
        String l = p.toLowerCase();
        int i = l.lastIndexOf('.');
        String ext = i >= 0 ? l.substring(i + 1) : "";
        switch (ext) {
            case "html": case "htm": return "text/html";
            case "js": case "mjs": return "application/javascript";
            case "json": return "application/json";
            case "css": return "text/css";
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "svg": return "image/svg+xml";
            case "ogg": return "audio/ogg";
            case "m4a": return "audio/mp4";
            case "mp3": return "audio/mpeg";
            case "wav": return "audio/wav";
            case "webm": return "video/webm";
            case "mp4": return "video/mp4";
            case "woff": return "font/woff";
            case "woff2": return "font/woff2";
            case "ttf": return "font/ttf";
            case "otf": return "font/otf";
            case "wasm": return "application/wasm";
            case "txt": return "text/plain";
            default:
                String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                return m != null ? m : "application/octet-stream";
        }
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi(); else if (overlay != null) overlay.releaseAll();
    }

    @Override public void onBackPressed() { overlay.tap("Esc"); }
    @Override protected void onPause() { if (overlay != null) overlay.releaseAll(); super.onPause(); web.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); hideSystemUi(); }

    @SuppressWarnings("deprecation")
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            if (overlay != null) overlay.releaseAll();
            if (web != null) {
                web.freeMemory();
                web.clearCache(true);
            }
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (inputManager != null) inputManager.unregisterInputDeviceListener(padListener);
        web.destroy();
    }
}
