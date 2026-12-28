package com.unityport.overlay;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Lanzador de un juego WOLF RPG embebido en un APK basado en Wolfrium.
 * Extrae assets/game a files/wolf_game, convierte con WolfImporter.prepare (reflexión,
 * ya que la clase está en el APK del motor) y abre org.wolfnative.sample.MainActivity.
 */
public class WolfLauncherActivity extends Activity {
    private static final String ASSET_ROOT = "game";
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        status = new TextView(this);
        status.setText("Preparando juego WOLF RPG...");
        setContentView(status);
        new Thread(this::run).start();
    }

    private void run() {
        try {
            File gameDir = new File(getFilesDir(), "wolf_game");
            if (!new File(gameDir, "wolfrium.json").exists()) {
                setStatus("Extrayendo juego...");
                extractAssets(ASSET_ROOT, gameDir);
                setStatus("Convirtiendo (WolfImporter.prepare)...");
                Class<?> wi = Class.forName("org.wolfnative.sample.WolfImporter");
                Class<?> progressIface = Class.forName("org.wolfnative.sample.WolfImporter$Progress");
                Method prepare = wi.getMethod("prepare", File.class, progressIface);
                Object progress = Proxy.newProxyInstance(
                        wi.getClassLoader(), new Class[]{progressIface},
                        (proxy, method, args) -> { if (args != null && args.length > 0) setStatus(String.valueOf(args[0])); return null; });
                prepare.invoke(null, gameDir, progress);
            }
            setStatus("Iniciando...");
            Intent i = new Intent();
            i.setClassName(getPackageName(), "org.wolfnative.sample.MainActivity");
            i.putExtra("gameDir", gameDir.getAbsolutePath());
            startActivity(i);
            finish();
        } catch (Exception e) {
            setStatus("No se pudo preparar el juego:\n" + e);
        }
    }

    private void extractAssets(String assetPath, File outDir) throws IOException {
        String[] list = getAssets().list(assetPath);
        if (list == null || list.length == 0) {
            outDir.getParentFile().mkdirs();
            try (InputStream in = getAssets().open(assetPath); FileOutputStream out = new FileOutputStream(outDir)) {
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return;
        }
        outDir.mkdirs();
        for (String name : list) {
            extractAssets(assetPath + "/" + name, new File(outDir, name));
        }
    }

    private void setStatus(String s) {
        runOnUiThread(() -> status.setText(s));
    }
}
