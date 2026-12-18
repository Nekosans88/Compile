package com.example.unityport.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

enum class WebKind(val label: String) {
    RPG_MV("RPG Maker MV"), RPG_MZ("RPG Maker MZ"), TYRANO("TyranoScript"), HTML5("HTML5 / JavaScript")
}

/**
 * Empaqueta un juego web (RPG Maker MV/MZ o HTML5) en un APK propio: WebView + archivos en assets/www.
 * No usa Unity ni plantillas, y no tiene código nativo: funciona en teléfonos de 32 y 64 bits.
 */
class WebGameBuilder(private val ctx: Context, private val cfg: PortConfig) {
    private val work = File(ctx.filesDir, "work_web").apply { deleteRecursively(); mkdirs() }
    private var zip: ZipFile? = null
    private var zipPrefix = ""
    private var folderRoot: DocumentFile? = null
    private val zipCopy = File(ctx.cacheDir, "web_src.zip")
    var kind: WebKind = WebKind.HTML5
        private set

    /** Devuelve el tipo de juego web, o null si no lo es (entonces se prueba el flujo Unity). */
    fun probe(): WebKind? = if (cfg.sourceIsZip) probeZip() else probeFolder()

    private fun probeFolder(): WebKind? {
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(cfg.gameTreeUri)) ?: return null
        if (root.listFiles().any { it.name?.endsWith("_Data") == true }) return null
        var level = listOf(root)
        repeat(4) {
            val hit = level.filter { it.findFile("index.html") != null }.minByOrNull { if (it.name == "www") 0 else 1 }
            if (hit != null) {
                folderRoot = hit
                val js = hit.findFile("js")
                kind = when {
                    hit.findFile("tyrano") != null -> WebKind.TYRANO
                    js?.findFile("rmmz_core.js") != null -> WebKind.RPG_MZ
                    js?.findFile("rpg_core.js") != null -> WebKind.RPG_MV
                    else -> WebKind.HTML5
                }
                return kind
            }
            level = level.flatMap { d -> d.listFiles().filter { it.isDirectory } }
        }
        return null
    }

    private fun probeZip(): WebKind? {
        ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))!!.use { i -> zipCopy.outputStream().use { i.copyTo(it) } }
        val z = ZipFile(zipCopy)
        val names = z.entries().asSequence().filter { !it.isDirectory }.map { it.name.replace('\\', '/') }.toList()
        if (names.any { n -> n.split('/').any { it.endsWith("_Data") } }) { z.close(); return null }
        val idx = names.filter { it == "index.html" || it.endsWith("/index.html") }
            .sortedWith(compareBy({ if (it.endsWith("www/index.html")) 0 else 1 }, { n -> n.count { it == '/' } }))
            .firstOrNull()
        if (idx == null) { z.close(); return null }
        zip = z
        zipPrefix = idx.removeSuffix("index.html")
        kind = when {
            names.any { it.startsWith("${zipPrefix}tyrano/") } -> WebKind.TYRANO
            "${zipPrefix}js/rmmz_core.js" in names -> WebKind.RPG_MZ
            "${zipPrefix}js/rpg_core.js" in names -> WebKind.RPG_MV
            else -> WebKind.HTML5
        }
        return kind
    }

    /** Archivos de NW.js / Electron y ejecutables de Windows que no sirven dentro de un WebView. */
    private fun keep(rel: String): Boolean {
        val parts = rel.split('/')
        if (parts.size > 1 && parts[0] in setOf("locales", "swiftshader", "pnacl", "node_modules")) return false
        val n = parts.last().lowercase()
        if (n.endsWith(".exe") || n.endsWith(".dll") || n.endsWith(".pak")) return false
        if (n in setOf("icudtl.dat", "natives_blob.bin", "snapshot_blob.bin", "v8_context_snapshot.bin", "credits.html")) return false
        return true
    }

    fun build(progress: (Int, String) -> Unit): File {
        try {
            require(ctx.assets.list("overlay")?.contains("overlay.dex") == true) {
                "El módulo de ejecución web no está en esta compilación de la app (revisa el paso \"Compilar overlay\" en Actions)."
            }
            val pkg = cfg.packageName
            val buttons = if (cfg.buttons == Presets.UNITY) (if (kind == WebKind.TYRANO) Presets.NOVEL else Presets.RPG) else cfg.buttons

            progress(8, "Creando manifiesto")
            val aaptOk = Tools.runnable(ctx, "libaapt2.so", "version") && Tools.runnable(ctx, "libzipalign.so")
            val base = if (aaptOk) runCatching { aaptManifest() }.getOrNull() else null

            progress(15, "Empaquetando ${kind.label}")
            val unsigned = File(work, "unsigned.apk")
            var count = 0
            ZipOutputStream(unsigned.outputStream().buffered(1 shl 16)).use { out ->
                out.setLevel(Deflater.BEST_SPEED)
                if (base != null) {
                    ZipFile(base).use { z -> z.entries().asSequence().forEach { e ->
                        val ne = ZipEntry(e.name)
                        if (e.method == ZipEntry.STORED) { ne.method = ZipEntry.STORED; ne.size = e.size; ne.compressedSize = e.size; ne.crc = e.crc }
                        out.putNextEntry(ne); z.getInputStream(e).use { it.copyTo(out) }; out.closeEntry()
                    } }
                } else {
                    out.putNextEntry(ZipEntry("AndroidManifest.xml")); out.write(AxmlManifest.web(pkg, cfg.appName)); out.closeEntry()
                }
                out.putNextEntry(ZipEntry("classes.dex"))
                ctx.assets.open("overlay/overlay.dex").use { it.copyTo(out) }
                out.closeEntry()
                out.putNextEntry(ZipEntry("assets/webgame_entry.txt")); out.write("index.html".toByteArray()); out.closeEntry()
                val kindTag = when (kind) { WebKind.RPG_MV -> "rpg_mv"; WebKind.RPG_MZ -> "rpg_mz"; WebKind.TYRANO -> "tyrano"; else -> "html5" }
                out.putNextEntry(ZipEntry("assets/webgame_kind.txt")); out.write(kindTag.toByteArray()); out.closeEntry()
                out.putNextEntry(ZipEntry("assets/touch_layout.json"))
                out.write(Json.encodeToString(ListSerializer(TouchButton.serializer()), buttons).toByteArray())
                out.closeEntry()

                val seen = HashSet<String>()
                fun add(rel: String, open: () -> InputStream) {
                    if (!keep(rel)) return
                    val path = "assets/www/$rel"
                    if (!seen.add(path)) return
                    out.putNextEntry(ZipEntry(path)); open().use { it.copyTo(out) }; out.closeEntry()
                    if (++count % 100 == 0) progress(15 + minOf(50, count / 40), "Copiados $count archivos")
                }
                val z = zip
                if (z != null) {
                    z.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                        val n = e.name.replace('\\', '/')
                        if (n.startsWith(zipPrefix)) add(n.removePrefix(zipPrefix)) { z.getInputStream(e) }
                    }
                } else {
                    fun walk(d: DocumentFile, rel: String) {
                        d.listFiles().forEach { f ->
                            val name = f.name ?: return@forEach
                            val r = if (rel.isEmpty()) name else "$rel/$name"
                            if (f.isDirectory) walk(f, r) else add(r) { ctx.contentResolver.openInputStream(f.uri)!! }
                        }
                    }
                    walk(folderRoot!!, "")
                }
            }

            val toSign = if (base != null) {
                progress(70, "Alineando (zipalign)")
                val aligned = File(work, "aligned.apk")
                run(listOf(File(Tools.dir(ctx), "libzipalign.so").path, "-p", "-f", "4", unsigned.path, aligned.path))
                aligned
            } else unsigned

            progress(85, "Firmando (v1+v2+v3)")
            val signed = File(ctx.filesDir, "out/${cfg.packageName}.apk").apply { parentFile!!.mkdirs() }
            ApkSigning.sign(toSign, signed)
            progress(100, "APK listo")
            return signed
        } finally {
            zip?.close(); zipCopy.delete()
        }
    }

    /** Camino con aapt2 (soporta icono). Devuelve null si algo falla; entonces se usa el manifiesto AXML. */
    private fun aaptManifest(): File {
        val dir = File(work, "m").apply { mkdirs() }
        val iconPng = prepareIcon(dir)
        val label = cfg.appName.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val iconAttr = if (iconPng != null) "android:icon=\"@mipmap/ic_launcher\"" else ""
        val xml = File(dir, "AndroidManifest.xml")
        xml.writeText("""<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="${cfg.packageName}"
  android:versionCode="1" android:versionName="1.0">
  <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34"/>
  <uses-permission android:name="android.permission.INTERNET"/>
  <application android:label="$label" $iconAttr android:hardwareAccelerated="true" android:allowBackup="false">
    <activity android:name="com.unityport.overlay.WebGameActivity" android:exported="true"
      android:screenOrientation="sensorLandscape"
      android:configChanges="orientation|screenSize|keyboardHidden|keyboard|smallestScreenSize|screenLayout|uiMode|density|navigation">
      <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
    </activity>
  </application>
</manifest>""")
        val androidJar = File(ctx.filesDir, "android.jar").also { if (!it.exists()) ctx.assets.open("android.jar").use { i -> it.outputStream().use { o -> i.copyTo(o) } } }
        val aapt = File(Tools.dir(ctx), "libaapt2.so").path
        val out = File(dir, "base.apk")
        val cmd = mutableListOf(aapt, "link", "-o", out.path, "--manifest", xml.path, "-I", androidJar.path,
            "--min-sdk-version", "26", "--target-sdk-version", "34")
        if (iconPng != null) {
            val compiled = File(dir, "compiled.zip")
            run(listOf(aapt, "compile", "--dir", File(dir, "res").path, "-o", compiled.path))
            cmd += listOf("-R", compiled.path)
        }
        run(cmd)
        return out
    }

    private fun prepareIcon(dir: File): File? = try {
        val uri = cfg.iconUri?.let { Uri.parse(it) } ?: return null
        val src = ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) } ?: return null
        val side = minOf(src.width, src.height)
        val sq = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val icon = Bitmap.createScaledBitmap(sq, 192, 192, true)
        val f = File(dir, "res/mipmap-xxxhdpi/ic_launcher.png").apply { parentFile!!.mkdirs() }
        f.outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
        f
    } catch (e: Exception) { null }

    private fun run(cmd: List<String>) {
        val p = try { ProcessBuilder(cmd).redirectErrorStream(true).start() } catch (e: java.io.IOException) {
            error("No se puede ejecutar ${File(cmd[0]).name} en este teléfono (${Abi.primary}).")
        }
        val log = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "Falló ${File(cmd[0]).name}: $log" }
    }
}
