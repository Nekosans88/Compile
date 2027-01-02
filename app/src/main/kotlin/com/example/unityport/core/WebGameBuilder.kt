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
 * Empaqueta un juego web (RPG Maker MV/MZ, TyranoScript o HTML5) en un APK propio: WebView + assets/www.
 * Fuentes admitidas: carpeta con index.html, ZIP, y juegos de NW.js empaquetados (package.nw o .exe con ZIP pegado).
 * No usa Unity ni plantillas y no tiene código nativo: funciona en teléfonos de 32 y 64 bits.
 */
class WebGameBuilder(private val ctx: Context, private val cfg: PortConfig) {
    private val work = File(ctx.filesDir, "work_web").apply { deleteRecursively(); mkdirs() }
    private val zipCopy = File(ctx.cacheDir, "web_src.zip")
    private val nwCopy = File(ctx.cacheDir, "nw_src.bin")
    private var archive: Archive? = null
    private var prefix = ""
    private var folderRoot: DocumentFile? = null
    private var sample: List<String> = emptyList()
    var kind: WebKind = WebKind.HTML5
        private set

    /** Devuelve el tipo de juego web, o null si no lo es (entonces se prueba el flujo Unity). */
    fun probe(): WebKind? = if (cfg.sourceIsZip) probeZip() else probeFolder()

    fun release() {
        runCatching { archive?.close() }
        archive = null
        zipCopy.delete(); nwCopy.delete()
    }

    /** Si el contenido es de otro motor conocido (no soportado), devuelve su nombre para dar un aviso claro. */
    fun unsupportedEngine(): String? {
        if (sample.any { p -> p.split('/').any { it.endsWith("_data") } }) return null // Unity
        fun has(pred: (String) -> Boolean) = sample.any(pred)
        return when {
            has { it.endsWith("rpg_rt.exe") || it.endsWith("rpg_rt.ldb") || it.endsWith(".lmu") } -> "RPG Maker 2000/2003 (necesita el motor EasyRPG)"
            has { it.endsWith(".rgss3a") || it.endsWith(".rvdata2") } -> "RPG Maker VX Ace (necesita el motor mkxp-z)"
            has { it.endsWith(".rgss2a") || it.endsWith(".rvdata") } -> "RPG Maker VX (necesita el motor mkxp-z)"
            has { it.endsWith(".rgssad") || it.endsWith(".rxdata") } -> "RPG Maker XP (necesita el motor mkxp-z)"
            has { it.endsWith("data.win") || it.endsWith("game.droid") || it.endsWith(".gmk") || it.endsWith(".gm81") || it.endsWith(".egm") } -> "GameMaker"
            has { it.endsWith(".pck") } -> "Godot"
            has { it.contains("renpy/") || it.endsWith(".rpa") || it.endsWith(".rpyc") } -> "Ren'Py"
            has { it.endsWith(".xp3") } -> "Kirikiri / KAG"
            has { it.endsWith("data.wolf") || it.endsWith("basicdata/game.dat") || it.endsWith("basicdata/commonevent.dat") || (it.contains("/mapdata/") && it.endsWith(".mps")) } -> "Wolf RPG Editor"
            has { it.endsWith(".swf") } -> "Flash (SWF)"
            else -> null
        }
    }

    private fun detectKind(names: Set<String>, prefix: String): WebKind = when {
        names.any { it.startsWith("${prefix}tyrano/") } -> WebKind.TYRANO
        "${prefix}js/rmmz_core.js" in names -> WebKind.RPG_MZ
        "${prefix}js/rpg_core.js" in names -> WebKind.RPG_MV
        else -> WebKind.HTML5
    }

    /** Acepta el archivo si tiene index.html y no es Unity. */
    private fun setupArchive(a: Archive): Boolean {
        val names = a.names
        sample = names.map { it.lowercase() }
        if (names.any { n -> n.split('/').any { it.endsWith("_Data") } }) return false
        val idx = names.filter { it == "index.html" || it.endsWith("/index.html") }
            .sortedWith(compareBy({ if (it.endsWith("www/index.html")) 0 else 1 }, { n -> n.count { it == '/' } }))
            .firstOrNull() ?: return false
        archive = a
        prefix = idx.removeSuffix("index.html")
        kind = detectKind(names.toHashSet(), prefix)
        return true
    }

    private fun probeZip(): WebKind? {
        ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))!!.use { i -> zipCopy.outputStream().use { i.copyTo(it) } }
        val a = JavaZipArchive(ZipFile(zipCopy))
        if (setupArchive(a)) return kind
        a.close()
        return null
    }

    private fun collectSample(root: DocumentFile): List<String> {
        val out = ArrayList<String>()
        var level = listOf(root to "")
        repeat(3) {
            val next = ArrayList<Pair<DocumentFile, String>>()
            for ((d, rel) in level) for (f in d.listFiles()) {
                val n = f.name ?: continue
                val r = if (rel.isEmpty()) n else "$rel/$n"
                out += r.lowercase()
                if (f.isDirectory) next += f to r
                if (out.size > 800) return out
            }
            level = next
        }
        return out
    }

    private fun probeFolder(): WebKind? {
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(cfg.gameTreeUri)) ?: return null
        sample = collectSample(root)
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
        return probeNw(root)
    }

    /** NW.js empaquetado: package.nw / *.nw, o un .exe con el ZIP del juego pegado al final. */
    private fun probeNw(root: DocumentFile): WebKind? {
        val cands = root.listFiles().filter { f ->
            val n = f.name?.lowercase() ?: return@filter false
            f.isFile && (n.endsWith(".nw") ||
                (n.endsWith(".exe") && f.length() in 5_000_000L..900_000_000L && !n.startsWith("unins") && !n.startsWith("unitycrash")))
        }.sortedWith(compareBy({ if (it.name!!.lowercase().endsWith(".nw")) 0 else 1 }, { -it.length() })).take(3)
        for (f in cands) {
            nwCopy.delete()
            ctx.contentResolver.openInputStream(f.uri)?.use { i -> nwCopy.outputStream().use { i.copyTo(it) } } ?: continue
            val a = PrefixedZipArchive.openOrNull(nwCopy) ?: continue
            if (setupArchive(a)) return kind
            a.close()
        }
        return null
    }

    private val storeExt = setOf("png", "jpg", "jpeg", "gif", "webp", "ogg", "m4a", "mp3", "wav", "webm", "mp4",
        "rpgmvp", "rpgmvo", "rpgmvm", "png_", "ogg_", "m4a_", "woff", "woff2")

    /** Los medios ya vienen comprimidos: se guardan sin comprimir para que el teléfono los lea más rápido. */
    private fun writeEntry(out: ZipOutputStream, path: String, rel: String, open: () -> InputStream) {
        val ext = rel.substringAfterLast('.', "").lowercase()
        if (ext !in storeExt) {
            out.putNextEntry(ZipEntry(path)); open().use { it.copyTo(out) }; out.closeEntry()
            return
        }
        // Solo las imágenes se cargan en memoria (para reducirlas). Audio/video van en streaming.
        if (ImageOptimizer.isImage(rel)) {
            val buf = java.io.ByteArrayOutputStream()
            val tmp = ByteArray(65536)
            var big = false
            open().use { ins ->
                while (true) {
                    val n = ins.read(tmp)
                    if (n < 0) break
                    if (buf.size() + n > ImageOptimizer.MAX_BYTES) { // imagen muy grande: se comprime normal para no gastar memoria
                        out.putNextEntry(ZipEntry(path)); buf.writeTo(out); out.write(tmp, 0, n); ins.copyTo(out); out.closeEntry()
                        big = true
                        break
                    }
                    buf.write(tmp, 0, n)
                }
            }
            if (big) return
            val bytes = ImageOptimizer.optimize(buf.toByteArray(), rel, cfg.quality)
            val e = ZipEntry(path)
            e.method = ZipEntry.STORED; e.size = bytes.size.toLong(); e.compressedSize = e.size
            e.crc = java.util.zip.CRC32().also { it.update(bytes) }.value
            out.putNextEntry(e); out.write(bytes); out.closeEntry()
            return
        }
        // Dos pasadas en streaming: CRC y luego copia, con búfer de 64 KB.
        val crc = java.util.zip.CRC32()
        var size = 0L
        open().use { ins ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = ins.read(buf); if (n < 0) break; crc.update(buf, 0, n); size += n }
        }
        val e = ZipEntry(path)
        e.method = ZipEntry.STORED; e.size = size; e.compressedSize = size; e.crc = crc.value
        out.putNextEntry(e); open().use { it.copyTo(out) }; out.closeEntry()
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
        val extra = ExtraOverlay(ctx, cfg)
        try {
            require(ctx.assets.list("overlay")?.contains("overlay.dex") == true) {
                "El módulo de ejecución web no está en esta compilación de la app (revisa el paso \"Compilar overlay\" en Actions)."
            }
            extra.prepare()
            val extraConflicts = extra.conflicts()
            val pkg = cfg.packageName
            val buttons = if (cfg.buttons == Presets.UNITY) (if (kind == WebKind.TYRANO) Presets.NOVEL else Presets.RPG) else cfg.buttons

            progress(8, "Creando manifiesto")
            val aaptOk = Tools.runnable(ctx, "libaapt2.so", "version") && Tools.runnable(ctx, "libzipalign.so")
            val base = if (aaptOk) runCatching { aaptManifest() }.getOrNull() else null

            progress(15, "Empaquetando ${kind.label}")
            val unsigned = File(work, "unsigned.apk")
            var count = 0
            var lastUi = 0L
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
                out.putNextEntry(ZipEntry("assets/unityport_quality.txt"))
                out.write(cfg.quality.name.lowercase().toByteArray())
                out.closeEntry()

                val seen = HashSet<String>()
                fun add(rel: String, open: () -> InputStream) {
                    if (!keep(rel)) return
                    val path = "assets/www/$rel"
                    if (!seen.add(path)) return
                    writeEntry(out, path, rel, open)
                    count++
                    val now = System.currentTimeMillis()
                    if (now - lastUi > 500) {
                        lastUi = now
                        progress(15 + minOf(50, count / 25), "Copiados $count archivos · ${rel.substringAfterLast('/')}")
                    }
                }
                val a = archive
                if (a != null) {
                    a.names.forEach { n ->
                        if (n.startsWith(prefix)) {
                            val rel = n.removePrefix(prefix)
                            if (rel.lowercase() !in extraConflicts) add(rel) { a.open(n) }
                        }
                    }
                } else {
                    fun walk(d: DocumentFile, rel: String) {
                        d.listFiles().forEach { f ->
                            val name = f.name ?: return@forEach
                            val r = if (rel.isEmpty()) name else "$rel/$name"
                            if (f.isDirectory) walk(f, r)
                            else if (r.lowercase() !in extraConflicts) add(r) { ctx.contentResolver.openInputStream(f.uri)!! }
                        }
                    }
                    walk(folderRoot!!, "")
                }
                if (extra.enabled) {
                    progress(66, "Agregando archivos extra (traducciones/mods)")
                    extra.forEach { rel, open -> add(rel, open) }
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
            extra.close()
            release()
        }
    }

    /** Camino con aapt2 (soporta icono). Si algo falla se usa el manifiesto AXML propio. */
    private fun aaptManifest(): File {
        val dir = File(work, "m").apply { mkdirs() }
        val iconPng = prepareIcon(dir)
        val label = cfg.appName.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val iconAttr = if (iconPng != null) "android:icon=\"@mipmap/ic_launcher\"" else ""
        val xml = File(dir, "AndroidManifest.xml")
        xml.writeText("""<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="${cfg.packageName}"
  android:versionCode="1" android:versionName="1.0">
  <uses-sdk android:minSdkVersion="24" android:targetSdkVersion="34"/>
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
            "--min-sdk-version", "24", "--target-sdk-version", "34")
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
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
        var sample = 1
        val maxSide = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
        while (maxSide > 0 && maxSide / (sample * 2) >= 192) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val src = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val side = minOf(src.width, src.height)
        val sq = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        if (sq !== src) src.recycle()
        val icon = Bitmap.createScaledBitmap(sq, 192, 192, true)
        if (icon !== sq) sq.recycle()
        val f = File(dir, "res/mipmap-xxxhdpi/ic_launcher.png").apply { parentFile!!.mkdirs() }
        f.outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
        icon.recycle()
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
