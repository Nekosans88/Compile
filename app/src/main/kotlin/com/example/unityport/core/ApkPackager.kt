package com.example.unityport.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.*

/** Juego de PC (Mono) -> plantilla Unity Android + datos del juego + overlay -> aapt2 -> zipalign -> apksig. */
class ApkPackager(private val ctx: Context, private val cfg: PortConfig, private val info: UnityInfo) {
    private val nativeDir get() = File(ctx.applicationInfo.nativeLibraryDir)
    private val work = File(ctx.filesDir, "work").apply { deleteRecursively(); mkdirs() }
    private val hasOverlay = runCatching { ctx.assets.list("overlay")?.contains("overlay.dex") == true }.getOrDefault(false)

    fun build(progress: (Int, String) -> Unit): File {
        progress(5, "Buscando plantilla Unity ${info.unityVersion}")
        val tpl = File(ctx.filesDir, "templates/${info.unityVersion}-${info.backend.name.lowercase()}.zip")
        require(tpl.exists()) {
            "Falta plantilla ${tpl.name}. Es un APK vacío compilado con la MISMA versión de Unity del juego " +
            "(menú Plantillas de la app)."
        }
        progress(15, "Compilando AndroidManifest")
        val manifestApk = compileManifest()

        progress(35, "Inyectando datos del juego")
        val unsigned = File(work, "unsigned.apk")
        ZipOutputStream(unsigned.outputStream().buffered(1 shl 16)).use { out ->
            val names = ArrayList<String>()
            ZipFile(tpl).use { z ->
                val entries = z.entries().asSequence().filter { !it.name.startsWith("META-INF/") && it.name != "AndroidManifest.xml" && !it.name.startsWith("assets/bin/Data/") }.toList()
                // Solo las librerías nativas de la arquitectura de este teléfono.
                val targetAbi = NativeAbis.target(entries.mapNotNull { NativeAbis.of(it.name) }.toSet())
                entries.filter { NativeAbis.keep(it.name, targetAbi) }.forEach { names += it.name; copyEntry(z, it, out) }
            }
            // Solo el manifiesto nuevo: res/ y resources.arsc se quedan los de la plantilla.
            ZipFile(manifestApk).use { z -> z.getEntry("AndroidManifest.xml")?.let { copyEntry(z, it, out) } }

            if (cfg.sourceIsZip) addGameFromZip(out) else addGameFromFolder(out)

            out.putNextEntry(ZipEntry("assets/touch_layout.json"))
            out.write(Json.encodeToString(ListSerializer(TouchButton.serializer()), cfg.buttons).toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("assets/unityport_quality.txt"))
            out.write(cfg.quality.name.lowercase().toByteArray())
            out.closeEntry()

            if (hasOverlay) {
                out.putNextEntry(ZipEntry(nextDexName(names)))
                ctx.assets.open("overlay/overlay.dex").use { it.copyTo(out) }
                out.closeEntry()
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

    private fun nextDexName(names: List<String>): String {
        val re = Regex("classes(\\d*)\\.dex")
        val max = names.mapNotNull { n -> re.matchEntire(n)?.groupValues?.get(1)?.let { if (it.isEmpty()) 1 else it.toInt() } }.maxOrNull() ?: 0
        return if (max == 0) "classes.dex" else "classes${max + 1}.dex"
    }

    private fun copyEntry(z: ZipFile, e: ZipEntry, out: ZipOutputStream) {
        val ne = ZipEntry(e.name)
        if (e.method == ZipEntry.STORED) { ne.method = ZipEntry.STORED; ne.size = e.size; ne.compressedSize = e.size; ne.crc = e.crc }
        out.putNextEntry(ne); z.getInputStream(e).use { it.copyTo(out) }; out.closeEntry()
    }

    private fun compileManifest(): File {
        val dir = File(work, "m").apply { mkdirs() }
        val xml = File(dir, "AndroidManifest.xml")
        val activity = if (hasOverlay) "com.unityport.overlay.OverlayActivity" else "com.unity3d.player.UnityPlayerActivity"
        xml.writeText("""<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="${cfg.packageName}">
  <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="34"/>
  <uses-feature android:glEsVersion="0x00030000" android:required="false"/>
  <uses-permission android:name="android.permission.INTERNET"/>
  <application android:label="${xmlEscape(cfg.appName)}" android:extractNativeLibs="true" android:hardwareAccelerated="true">
    <activity android:name="$activity" android:exported="true"
      android:theme="@android:style/Theme.NoTitleBar.Fullscreen" android:launchMode="singleTask"
      android:resizeableActivity="false"
      android:configChanges="mcc|mnc|locale|touchscreen|keyboard|keyboardHidden|navigation|orientation|screenLayout|uiMode|screenSize|smallestScreenSize|fontScale|layoutDirection|density">
      <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
      <meta-data android:name="unityplayer.UnityActivity" android:value="true"/>
    </activity>
  </application>
</manifest>""")
        val out = File(dir, "base.apk")
        val androidJar = File(ctx.filesDir, "android.jar").also { if (!it.exists()) ctx.assets.open("android.jar").use { i -> it.outputStream().use { o -> i.copyTo(o) } } }
        run(listOf(File(nativeDir, "libaapt2.so").path, "link", "-o", out.path, "--manifest", xml.path,
            "-I", androidJar.path, "--min-sdk-version", "24", "--target-sdk-version", "34"))
        return out
    }

    /** Carpeta original: se conserva la estructura de *_Data tal cual dentro de assets/bin/Data. */
    private fun addGameFromFolder(out: ZipOutputStream) {
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(cfg.gameTreeUri))!!
        val data = root.listFiles().first { it.name?.endsWith("_Data") == true }
        fun walk(d: DocumentFile, rel: String) {
            d.listFiles().forEach { f ->
                val name = f.name ?: return@forEach
                val r = if (rel.isEmpty()) name else "$rel/$name"
                if (f.isDirectory) walk(f, r)
                else if (PcPaths.keep(r, info.backend)) {
                    ctx.contentResolver.openInputStream(f.uri)!!.use { writeAsset(out, r, it) }
                }
            }
        }
        walk(data, "")
    }

    /** ZIP original: misma estructura, leído en streaming (sin extraer a disco). */
    private fun addGameFromZip(out: ZipOutputStream) {
        val seen = HashSet<String>()
        ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))!!.use { raw ->
            ZipArchiveInputStream(raw.buffered(1 shl 16), "UTF-8", true, true).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (!e.isDirectory) {
                        val rel = PcPaths.relUnderData(e.name)
                        if (rel != null && PcPaths.keep(rel, info.backend)) {
                            require(zis.canReadEntryData(e)) { "El ZIP usa una compresión no soportada: ${e.name}" }
                            if (seen.add(rel)) writeAsset(out, rel, zis)
                        }
                    }
                    e = zis.nextEntry
                }
            }
        }
    }

    /** Copia un archivo del juego; en LOW/MEDIUM reduce las imágenes sueltas para ahorrar RAM y tamaño. */
    private fun writeAsset(out: ZipOutputStream, rel: String, input: InputStream) {
        val path = "assets/bin/Data/$rel"
        if (!ImageOptimizer.isImage(rel)) {
            out.putNextEntry(ZipEntry(path))
            input.copyTo(out)
            out.closeEntry()
            return
        }
        val buf = java.io.ByteArrayOutputStream()
        val tmp = ByteArray(65536)
        var over = false
        while (true) {
            val n = input.read(tmp)
            if (n < 0) break
            if (buf.size() + n > 24 * 1024 * 1024) { over = true; break }
            buf.write(tmp, 0, n)
        }
        out.putNextEntry(ZipEntry(path))
        if (over) {
            buf.writeTo(out)
            input.copyTo(out)
        } else {
            out.write(ImageOptimizer.optimize(buf.toByteArray(), rel, cfg.quality))
        }
        out.closeEntry()
    }

    /** Escapa el texto para usarlo dentro de un atributo XML entre comillas dobles. */
    private fun xmlEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    private fun run(cmd: List<String>) {
        val p = try { ProcessBuilder(cmd).redirectErrorStream(true).start() } catch (e: java.io.IOException) {
            error("No se puede ejecutar ${File(cmd[0]).name} en este tel\u00e9fono (${Abi.primary}): faltan binarios para esa arquitectura.")
        }
        val log = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "Falló ${File(cmd[0]).name}: $log" }
    }
}
