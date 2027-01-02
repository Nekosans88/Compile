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
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Entrada de un APK de GameMaker 8 con el motor gm8runner incluido. En el primer arranque copia
 * el juego (assets/game) a la carpeta privada, prepara el mando táctil con los controles elegidos
 * y abre dev.gm8runner.GameActivity con la carpeta del juego, las partidas y el mando.
 */
public class Gm8LauncherActivity extends Activity {
    private static final String ENGINE_GAME = "dev.gm8runner.GameActivity";
    private static final String LOG_NAME = "unityport_gm8.log";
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
            JSONObject meta = new JSONObject(readText("unityport_gm8.json"));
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

    private void copyAsset(String name, File dst) throws IOException {
        try (InputStream in = getAssets().open(name); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private void prepareAndLaunch() {
        try {
            JSONObject meta = new JSONObject(readText("unityport_gm8.json"));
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

            File saves = new File(getFilesDir(), "saves/" + id);
            File layouts = new File(getFilesDir(), "layouts");
            File logs = new File(getFilesDir(), "logs");
            saves.mkdirs(); layouts.mkdirs(); logs.mkdirs();

            // Mando táctil inicial: los controles elegidos en UnityPort. Si ya existe, se respeta
            // lo que el jugador movió con la píldora de edición de gm8runner.
            File layout = new File(layouts, id + ".cfg");
            if (!layout.exists()) {
                try {
                    copyAsset("unityport_gm8_layout.cfg", layout);
                    log("Mando táctil inicial copiado a " + layout.getAbsolutePath());
                } catch (Exception e) {
                    log("Sin mando táctil inicial: " + e);
                }
            }

            setProgress(100, "Abriendo el motor...");
            final Intent intent = new Intent();
            intent.setClassName(getPackageName(), ENGINE_GAME);
            intent.putExtra("game", gameDir.getAbsolutePath());
            intent.putExtra("save", saves.getAbsolutePath());
            intent.putExtra("layout", layout.getAbsolutePath());
            intent.putExtra("log", new File(logs, id + ".log").getAbsolutePath());
            log("Lanzando motor con juego=" + gameDir.getAbsolutePath() + " titulo=" + title);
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
