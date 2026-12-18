package com.unityport.overlay;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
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
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Ejecuta un juego HTML5 / RPG Maker MV-MZ empaquetado en assets/www (sin NW.js), con controles editables
 * y un registro visible de errores (botón "Log" arriba a la izquierda).
 */
public class WebGameActivity extends Activity {
    private static final String HOST = "game.local";
    private static final int MAX_LOG = 300;

    private WebView web;
    private ControlsOverlay overlay;
    private TextView badge;
    private String entry = "index.html";
    private String kind = "html5";
    private final ArrayList<String> log = new ArrayList<>();
    private int errors = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        entry = readAsset("webgame_entry.txt", "index.html").trim();
        kind = readAsset("webgame_kind.txt", "html5").trim();
        boolean rpg = kind.startsWith("rpg");

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(rpg ? Color.BLACK : Color.WHITE);
        web = new WebView(this);
        // RPG Maker pinta su propio fondo negro; una página HTML genérica debe verse con fondo claro.
        web.setBackgroundColor(rpg ? Color.BLACK : Color.WHITE);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        WebView.setWebContentsDebuggingEnabled(true);
        web.setWebViewClient(new AssetClient());
        web.setWebChromeClient(new Chrome());
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = new ControlsOverlay(this);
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
        updateBadge();

        setContentView(root);
        hideSystemUi();

        addLog("tipo=" + kind + " entrada=" + entry + " Android " + Build.VERSION.RELEASE);
        try {
            String[] top = getAssets().list("www");
            addLog("assets/www: " + (top == null ? "NO EXISTE" : top.length + " elementos " + Arrays.toString(
                    top.length > 15 ? Arrays.copyOf(top, 15) : top)));
            getAssets().open("www/" + entry).close();
        } catch (IOException e) {
            countError("No existe assets/www/" + entry + " dentro del APK (el empaquetado no copi\u00F3 el juego)");
        }
        web.loadUrl("https://" + HOST + "/" + entry);
        web.requestFocus();
    }

    // ---------- registro ----------
    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private void addLog(final String line) {
        runOnUiThread(() -> {
            if (log.size() >= MAX_LOG) log.remove(0);
            log.add(line);
        });
    }

    private void countError(final String line) {
        runOnUiThread(() -> {
            errors++;
            if (log.size() >= MAX_LOG) log.remove(0);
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
                .setNeutralButton("Recargar", (d, w) -> web.loadUrl("https://" + HOST + "/" + entry))
                .setNegativeButton("Cerrar", null).show();
    }

    private String readAsset(String name, String fallback) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[1024]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (Exception e) { return fallback; }
    }

    // ---------- consola y di\u00E1logos de JavaScript ----------
    private final class Chrome extends WebChromeClient {
        @Override
        public boolean onConsoleMessage(ConsoleMessage m) {
            String src = m.sourceId() == null ? "" : m.sourceId().replace("https://" + HOST + "/", "");
            String line = m.messageLevel() + ": " + m.message() + "  (" + src + ":" + m.lineNumber() + ")";
            if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) countError(line); else addLog(line);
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
    private final class AssetClient extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri u = request.getUrl();
            if (!HOST.equals(u.getHost())) return null;
            String path = u.getPath();
            if (path == null || path.equals("/")) path = "/" + entry;
            path = path.substring(1);
            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            try {
                InputStream in = getAssets().open("www/" + path);
                String mime = mimeOf(path);
                boolean text = mime.startsWith("text/") || mime.equals("application/javascript") || mime.equals("application/json");
                return new WebResourceResponse(mime, text ? "UTF-8" : null, 200, "OK", headers, in);
            } catch (IOException e) {
                if (!path.equals("favicon.ico")) countError("404 no encontrado: " + path);
                return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", headers, new ByteArrayInputStream(new byte[0]));
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            countError(error.getDescription() + " <- " + request.getUrl());
        }

        @Override
        public void onPageFinished(WebView view, String url) { addLog("p\u00E1gina cargada: " + url); }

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
        if (hasFocus) hideSystemUi();
    }

    @Override public void onBackPressed() { overlay.tap("Esc"); }
    @Override protected void onPause() { super.onPause(); web.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); hideSystemUi(); }
    @Override protected void onDestroy() { super.onDestroy(); web.destroy(); }
}
