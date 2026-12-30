package com.unityport.overlay;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Entrada de un APK de RPG Maker XP/VX/VX Ace con el motor mkxp-z incluido. En el primer arranque copia el
 * juego (assets/game) y el RTP (assets/rtp) a la carpeta privada de la app, genera mkxp.json y abre el motor.
 * Los errores se muestran en pantalla y se guardan en filesDir/unityport_rgss.log para diagnóstico.
 */
public class RgssLauncherActivity extends Activity {
    private static final String ENGINE_MAIN = "com.hatkid.mkxpz.MainActivity";
    private static final String HUD_MAIN = "com.unityport.overlay.MkxpHudActivity";
    private static final String LOG_NAME = "unityport_rgss.log";
    private TextView status;
    private int copied;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.BLACK);
        box.setPadding(48, 48, 48, 48);
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(16);
        status.setGravity(Gravity.CENTER);
        status.setText("Iniciando...");
        ProgressBar bar = new ProgressBar(this);
        bar.setIndeterminate(true);
        box.addView(status);
        box.addView(bar);
        setContentView(box);
        new Thread(new Runnable() { @Override public void run() { prepareAndLaunch(); } }).start();
    }

    private void setStatus(final String s) {
        runOnUiThread(new Runnable() { @Override public void run() { status.setText(s); } });
    }

    private void log(String msg) {
        try {
            File f = new File(getFilesDir(), LOG_NAME);
            FileOutputStream fos = new FileOutputStream(f, true);
            fos.write((msg + "\n").getBytes("UTF-8"));
            fos.close();
        } catch (Exception ignored) {}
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
            JSONObject meta = new JSONObject(readText("unityport_rgss.json"));
            final String id = meta.optString("id", "game");
            final String title = meta.optString("title", "Juego");
            String rtp = meta.optString("rtp", "");
            String version = meta.optString("version", "1");

            final File gameDir = new File(getFilesDir(), "games/" + id);
            File marker = new File(gameDir, ".unityport_" + version);
            if (!marker.exists()) {
                setStatus("Preparando el juego (solo la primera vez)...");
                copyAssets("game", gameDir);
                if (!rtp.isEmpty()) copyAssets("rtp/" + rtp, new File(getFilesDir(), "RTP/" + rtp));
                gameDir.mkdirs();
                // Genera mkxp.json para que el motor encuentre el juego y el RTP.
                writeMkxpJson(gameDir, rtp);
                marker.createNewFile();
                log("Juego copiado a " + gameDir.getAbsolutePath() + " rtp=" + rtp);
            } else {
                // Asegura mkxp.json por si se borró.
                if (!new File(gameDir, "mkxp.json").exists()) writeMkxpJson(gameDir, rtp);
            }

            final Intent intent = new Intent();
            String target = ENGINE_MAIN;
            try {
                if (readText("unityport_hud.txt").trim().equals("1")) target = HUD_MAIN;
            } catch (Exception ignored) { }
            intent.setClassName(getPackageName(), target);
            intent.putExtra("mkxpz.game_path", gameDir.getAbsolutePath());
            intent.putExtra("mkxpz.game_title", title);
            intent.putExtra("mkxpz.game_id", id);
            log("Lanzando motor con path=" + gameDir.getAbsolutePath());
            runOnUiThread(new Runnable() { @Override public void run() { startActivity(intent); finish(); } });
        } catch (Exception e) {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            log("ERROR: " + sw.toString());
            setStatus("No se pudo preparar el juego:\n" + e);
        }
    }

    private void writeMkxpJson(File gameDir, String rtp) throws IOException {
        // mkxp-z lee mkxp.json en la carpeta del juego. Apunta gameFolder a "." (la propia carpeta).
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"gameFolder\": \".\",\n");
        if (!rtp.isEmpty()) {
            sb.append("  \"rtpPath\": \"").append(new File(getFilesDir(), "RTP/" + rtp).getAbsolutePath().replace("\\", "/")).append("\",\n");
        }
        sb.append("  \"rgssVersion\": 0\n");
        sb.append("}\n");
        File f = new File(gameDir, "mkxp.json");
        FileOutputStream fos = new FileOutputStream(f);
        fos.write(sb.toString().getBytes("UTF-8"));
        fos.close();
    }

    /** Copia assets/<path> a dst. Las partidas guardadas que ya existan (Save*) no se sobrescriben. */
    private void copyAssets(String path, File dst) throws IOException {
        String[] list = getAssets().list(path);
        if (list != null && list.length > 0) {
            dst.mkdirs();
            for (String name : list) copyAssets(path + "/" + name, new File(dst, name));
            return;
        }
        if (dst.exists() && dst.getName().toLowerCase().startsWith("save")) return;
        File parent = dst.getParentFile();
        if (parent != null) parent.mkdirs();
        try (InputStream in = getAssets().open(path); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[1 << 16]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (java.io.FileNotFoundException e) {
            return; // directorio vacío
        }
        if (++copied % 50 == 0) setStatus("Copiados " + copied + " archivos...");
    }
}
