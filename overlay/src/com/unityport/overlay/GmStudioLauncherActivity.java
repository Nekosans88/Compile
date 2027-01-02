package com.unityport.overlay;

import android.app.Activity;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Entrada de un APK de GameMaker: Studio / GameMaker 2 con el motor gmrunner incluido.
 * En el primer arranque copia el juego (assets/game) a la carpeta privada, escribe el nombre y el
 * icono elegidos en gmrunner.ini y abre org.gmrunner.app.GameActivity con la carpeta del juego.
 */
public class GmStudioLauncherActivity extends Activity {
    private static final String ENGINE_GAME = "org.gmrunner.app.GameActivity";
    private static final String LOG_NAME = "unityport_gmstudio.log";
    private TextView status;
    private ProgressBar bar;
    private int total;
    private int copied;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.BLACK);
        box.setPadding(64, 64, 64, 64);

        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        try (InputStream in = getAssets().open("unityport_icon.png")) {
            icon.setImageBitmap(BitmapFactory.decodeStream(in));
            int s = (int) (96 * getResources().getDisplayMetrics().density);
            box.addView(icon, new LinearLayout.LayoutParams(s, s));
        } catch (Exception ignored) { }

        TextView title = new TextView(this);
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 32, 0, 12);
        title.setText(titleOf());
        box.addView(title);

        status = new TextView(this);
        status.setTextColor(0xFFB0B0B0);
        status.setTextSize(14);
        status.setGravity(Gravity.CENTER);
        status.setText("Iniciando...");
        box.addView(status);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setIndeterminate(true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                (int) (280 * getResources().getDisplayMetrics().density),
                LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = 32;
        box.addView(bar, blp);

        setContentView(box);
        new Thread(new Runnable() { @Override public void run() { prepareAndLaunch(); } }).start();
    }

    private String titleOf() {
        try {
            JSONObject meta = new JSONObject(readText("unityport_gmstudio.json"));
            return meta.optString("title", "Juego");
        } catch (Exception e) { return "Juego"; }
    }

    private void setStatus(final String s) {
        runOnUiThread(new Runnable() { @Override public void run() { status.setText(s); } });
    }

    private void setProgress(final int pct, final String s) {
        runOnUiThread(new Runnable() { @Override public void run() {
            bar.setIndeterminate(false);
            bar.setProgress(pct);
            status.setText(s);
        } });
    }

    private void log(String msg) {
        try {
            File f = new File(getFilesDir(), LOG_NAME);
            FileOutputStream fos = new FileOutputStream(f, true);
            fos.write((msg + "\n").getBytes("UTF-8"));
            fos.close();
        } catch (Exception ignored) { }
    }

    private String readText(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private void prepareAndLaunch() {
        try {
            JSONObject meta = new JSONObject(readText("unityport_gmstudio.json"));
            final String id = meta.optString("id", "game");
            final String title = meta.optString("title", "Juego");
            String version = meta.optString("version", "1");

            final File gameDir = new File(getFilesDir(), "games/" + id);
            File marker = new File(gameDir, ".unityport_" + version);
            if (!marker.exists()) {
                setStatus("Preparando el juego (solo la primera vez)...");
                total = countAssets("game");
                copied = 0;
                bar.post(new Runnable() { @Override public void run() { bar.setIndeterminate(false); } });
                copyAssets("game", gameDir);
                gameDir.mkdirs();
                marker.createNewFile();
                log("Juego copiado a " + gameDir.getAbsolutePath() + " (" + copied + " archivos)");
            }

            // Icono y nombre del juego dentro del menú y del menú del motor (gmrunner.ini).
            try {
                File iconOut = new File(gameDir, "gmrunner-icon.png");
                if (!iconOut.exists()) {
                    try (InputStream in = getAssets().open("unityport_icon.png")) {
                        iconOut.getParentFile().mkdirs();
                        try (OutputStream out = new FileOutputStream(iconOut)) {
                            byte[] buf = new byte[8192]; int n;
                            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        }
                    }
                    ensureIniKey(gameDir, "icon", iconOut.getName());
                }
            } catch (Exception e) {
                log("Sin icono para gmrunner.ini: " + e);
            }
            ensureIniKey(gameDir, "title", title);

            setProgress(100, "Abriendo el motor...");
            log("Lanzando gmrunner con juego=" + gameDir.getAbsolutePath() + " titulo=" + title);
            final Intent intent = new Intent();
            intent.setClassName(getPackageName(), ENGINE_GAME);
            intent.putExtra("game", gameDir.getAbsolutePath());
            runOnUiThread(new Runnable() { @Override public void run() { startActivity(intent); finish(); } });
        } catch (Exception e) {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            log("ERROR: " + sw.toString());
            runOnUiThread(new Runnable() { @Override public void run() {
                bar.setIndeterminate(false);
                bar.setProgress(0);
                status.setText("No se pudo preparar el juego:\n" + e + "\nRevisa files/" + LOG_NAME);
            } });
        }
    }

    /** Escribe una clave en gmrunner.ini solo si todavía no existe (respeta los cambios del jugador). */
    private void ensureIniKey(File dir, String key, String value) throws IOException {
        File ini = new File(dir, "gmrunner.ini");
        List<String> lines = new ArrayList<>();
        boolean found = false;
        if (ini.isFile()) {
            try (BufferedReader r = new BufferedReader(new FileReader(ini))) {
                String line;
                while ((line = r.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq > 0 && line.substring(0, eq).trim().equals(key)) found = true;
                    lines.add(line);
                }
            }
        }
        if (found) return;
        lines.add(key + " = " + value);
        dir.mkdirs();
        try (FileOutputStream out = new FileOutputStream(ini)) {
            StringBuilder sb = new StringBuilder();
            for (String l : lines) sb.append(l).append('\n');
            out.write(sb.toString().getBytes("UTF-8"));
        }
    }

    /** Cuenta los archivos de assets/<path> para la barra de progreso. */
    private int countAssets(String path) {
        String[] list;
        try { list = getAssets().list(path); } catch (IOException e) { return 0; }
        if (list == null || list.length == 0) return 1;
        int n = 0;
        for (String name : list) n += countAssets(path + "/" + name);
        return n;
    }

    /** Copia assets/<path> a dst, recursivo. */
    private void copyAssets(String path, File dst) throws IOException {
        String[] list = getAssets().list(path);
        if (list != null && list.length > 0) {
            dst.mkdirs();
            for (String name : list) copyAssets(path + "/" + name, new File(dst, name));
            return;
        }
        File parent = dst.getParentFile();
        if (parent != null) parent.mkdirs();
        try (InputStream in = getAssets().open(path); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[1 << 16]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (java.io.FileNotFoundException e) {
            return; // directorio vacío
        }
        copied++;
        if (copied % 5 == 0 || copied == total) {
            final int pct = total > 0 ? Math.min(99, copied * 100 / total) : 0;
            final String msg = "Copiando archivos... " + copied + (total > 0 ? " / " + total : "");
            runOnUiThread(new Runnable() { @Override public void run() {
                bar.setIndeterminate(false);
                bar.setProgress(pct);
                status.setText(msg);
            } });
        }
    }
}
