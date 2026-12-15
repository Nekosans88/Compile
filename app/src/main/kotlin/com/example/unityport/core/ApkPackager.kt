package com.example.unityport.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.zip.*

/** Reconstruye el APK: plantilla Unity + datos del juego + overlay -> aapt2 -> zipalign -> apksig. */
class ApkPackager(private val ctx: Context, private val cfg: PortConfig, private val info: UnityInfo) {
    private val nativeDir get() = File(ctx.applicationInfo.nativeLibraryDir)
    private val work = File(ctx.filesDir, "work").apply { deleteRecursively(); mkdirs() }

    fun build(progress: (Int, String) -> Unit): File {
        progress(5, "Buscando plantilla Unity ${info.unityVersion}")
        val tpl = File(ctx.filesDir, "templates/${info.unityVersion}-${info.backend.name.lowercase()}.zip")
        require(tpl.exists()) {
            "Falta plantilla ${tpl.name}. Impórtala desde tu Unity Editor: " +
            "PlaybackEngines/AndroidPlayer/Variations/<mono|il2cpp>/Release/Player"
        }
        progress(15, "Compilando AndroidManifest")
        val manifestApk = compileManifest()

        progress(35, "Inyectando datos del juego")
        val unsigned = File(work, "unsigned.apk")
        ZipOutputStream(unsigned.outputStream().buffered()).use { out ->
            ZipFile(tpl).use { z -> z.entries().asSequence()
                .filter { !it.name.startsWith("META-INF/") && it.name != "AndroidManifest.xml" && !it.name.startsWith("assets/bin/Data/") }
                .forEach { copyEntry(z, it, out) } }
            ZipFile(manifestApk).use { z -> z.getEntry("AndroidManifest.xml")?.let { copyEntry(z, it, out) }
                z.entries().asSequence().filter { it.name.startsWith("res/") || it.name == "resources.arsc" }
                    .forEach { copyEntry(z, it, out) } }
            addGameData(out)
            out.putNextEntry(ZipEntry("assets/touch_layout.json"))
            out.write(kotlinx.serialization.json.Json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(TouchButton.serializer()), cfg.buttons).toByteArray())
            out.closeEntry()
            // Overlay: assets/overlay/classes2.dex + lib/arm64-v8a/liboverlay.so (compilados aparte)
            ctx.assets.list("overlay")?.forEach { n ->
                val target = if (n.endsWith(".so")) "lib/arm64-v8a/$n" else "assets/overlay/$n"
                out.putNextEntry(ZipEntry(target).apply { if (n.endsWith(".so")) storeRaw(ctx.assets.open("overlay/$n").readBytes(), this) })
                out.write(ctx.assets.open("overlay/$n").readBytes()); out.closeEntry()
            }
        }
        progress(70, "Alineando (zipalign)")
        val aligned = File(work, "aligned.apk")
        run(listOf(File(nativeDir, "libzipalign.so").path, "-p", "-f", "4", unsigned.path, aligned.path))

        progress(85, "Firmando (v1+v2+v3)")
        val signed = File(ctx.filesDir, "out/${cfg.packageName}.apk").apply { parentFile!!.mkdirs() }
        ApkSigning.sign(aligned, signed)
        progress(100, "APK listo")
        return signed
    }

    private fun storeRaw(b: ByteArray, e: ZipEntry) { e.method = ZipEntry.STORED; e.size = b.size.toLong()
        e.compressedSize = b.size.toLong(); e.crc = CRC32().also { it.update(b) }.value }

    private fun copyEntry(z: ZipFile, e: ZipEntry, out: ZipOutputStream) {
        val ne = ZipEntry(e.name)
        if (e.method == ZipEntry.STORED) { ne.method = ZipEntry.STORED; ne.size = e.size; ne.compressedSize = e.size; ne.crc = e.crc }
        out.putNextEntry(ne); z.getInputStream(e).use { it.copyTo(out) }; out.closeEntry()
    }

    private fun compileManifest(): File {
        val dir = File(work, "m").apply { mkdirs() }
        val xml = File(dir, "AndroidManifest.xml")
        xml.writeText("""<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="${cfg.packageName}">
  <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34"/>
  <uses-feature android:glEsVersion="0x00030002" android:required="true"/>
  <application android:label="${cfg.appName}" android:extractNativeLibs="true" android:hardwareAccelerated="true">
    <activity android:name="com.unity3d.player.UnityPlayerActivity" android:exported="true"
      android:configChanges="orientation|screenSize|keyboardHidden" android:launchMode="singleTask">
      <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
    </activity>
  </application>
</manifest>""")
        val out = File(dir, "base.apk")
        val androidJar = File(ctx.filesDir, "android.jar").also { if (!it.exists()) ctx.assets.open("android.jar").use { i -> it.outputStream().use { o -> i.copyTo(o) } } }
        run(listOf(File(nativeDir, "libaapt2.so").path, "link", "-o", out.path, "--manifest", xml.path,
            "-I", androidJar.path, "--min-sdk-version", "26", "--target-sdk-version", "34"))
        return out
    }

    private fun addGameData(out: ZipOutputStream) {
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(cfg.gameTreeUri))!!
        val data = root.listFiles().first { it.name?.endsWith("_Data") == true }
        fun walk(d: DocumentFile, rel: String) { d.listFiles().forEach { f ->
            val path = "$rel/${f.name}"
            if (f.isDirectory) { if (f.name != "il2cpp_data" || info.backend == Backend.IL2CPP) walk(f, path) }
            else if (!skip(f.name!!)) { out.putNextEntry(ZipEntry(path))
                ctx.contentResolver.openInputStream(f.uri)!!.use { it.copyTo(out) }; out.closeEntry() } } }
        walk(data, "assets/bin/Data")
    }
    // Binarios de PC que no sirven en Android (DirectX, DLL nativas x64)
    private fun skip(n: String) = n.endsWith(".exe") || n.endsWith(".pdb") || (n.endsWith(".dll") &&
        (n.startsWith("UnityPlayer") || n.startsWith("GameAssembly") || n.contains("Steam") || n == "steam_api64.dll"))

    private fun run(cmd: List<String>) {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val log = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "Falló ${File(cmd[0]).name}: $log" }
    }
}
