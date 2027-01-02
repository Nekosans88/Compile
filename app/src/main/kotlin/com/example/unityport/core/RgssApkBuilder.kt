package com.example.unityport.core

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * RPG Maker XP/VX/VX Ace -> APK propio. Toma el APK del motor mkxp-z como plantilla (importado o instalado),
 * le cambia el package, la etiqueta y la actividad de arranque, y le añade el juego (assets/game), el RTP
 * (assets/rtp) y un lanzador que en el primer arranque copia todo a la carpeta privada y abre el motor.
 * mkxp-z es GPLv2+: si compartes el APK resultante, debes cumplir esa licencia.
 */
class RgssApkBuilder(private val ctx: Context, private val cfg: PortConfig) {
    /** Avisos para el usuario (por ejemplo, RTP ausente). */
    var warning: String? = null
        private set

    companion object {
        const val ENGINE_PKG = "com.hatkid.mkxpz"
        const val ENGINE_LAUNCHER = "com.hatkid.mkxpz.launcher.LauncherActivity"
        const val NEW_LAUNCHER = "com.unityport.overlay.RgssLauncherActivity"
        const val ENGINE_MAIN = "com.hatkid.mkxpz.MainActivity"
        const val HUD_ACTIVITY = "com.unityport.overlay.MkxpHudActivity"

        fun importedEngine(ctx: Context) = File(ctx.filesDir, "engines/mkxpz.apk")

        /** APK del motor: el importado a mano o, si no existe, el de la app instalada. */
        fun findEngine(ctx: Context): File? {
            val imported = importedEngine(ctx)
            if (imported.exists()) return imported
            return try {
                File(ctx.packageManager.getApplicationInfo(ENGINE_PKG, 0).sourceDir).takeIf { it.exists() }
            } catch (e: Exception) { null }
        }

        fun describeEngine(ctx: Context): String = when {
            importedEngine(ctx).exists() -> "importado"
            findEngine(ctx) != null -> "app instalada"
            else -> "no encontrado"
        }

        /** ¿Es un APK de mkxp-z Reworked con las librerías del motor? */
        fun validate(f: File): Boolean = try {
            ZipFile(f).use { z ->
                z.getEntry("AndroidManifest.xml") != null && z.getEntry("resources.arsc") != null &&
                    z.entries().asSequence().any { it.name.endsWith("libmkxp-z.so") }
            }
        } catch (e: Exception) { false }

        private val storeExt = setOf("png", "jpg", "jpeg", "webp", "gif", "ogg", "mp3", "m4a", "webm", "mp4",
            "rgssad", "rgss2a", "rgss3a")
    }

    private var lastUi = 0L
    private var count = 0

    fun build(progress: (Int, String) -> Unit): File {
        val engine = findEngine(ctx) ?: error(
            "No se encontró el motor mkxp-z. Instala mkxp-z (${ENGINE_PKG}) o importa su APK en Plantillas.")
        require(validate(engine)) { "El APK del motor no es válido (falta libmkxp-z.so)." }
        val pkg = cfg.packageName
        // Carpeta de trabajo propia de esta compilación: dos ejecuciones no se borran archivos entre sí.
        val workRoot = File(ctx.filesDir, "work_rgss").apply { mkdirs() }
        val work = File.createTempFile("run_", "", workRoot).apply { delete(); mkdirs() }
        val extra = ExtraOverlay(ctx, cfg)
        try {
            val prep = RgssPrep(ctx, cfg)
            extra.prepare()
            val extraConflicts = extra.conflicts()
            val unsigned = File(work, "unsigned.apk")
            val version = System.currentTimeMillis().toString()

            ZipFile(engine).use { ez ->
                progress(6, "Adaptando el manifiesto del motor")
                val edit = AxmlEditor.parse(ez.getInputStream(ez.getEntry("AndroidManifest.xml")).use { it.readBytes() })
                val oldPkg = edit.getPackage()
                edit.setPackage(pkg)
                edit.renamePackageStrings(oldPkg, pkg)
                edit.setApplicationLabel(cfg.appName)
                edit.removeLauncherFilters(ENGINE_LAUNCHER)
                edit.addLauncherActivity(NEW_LAUNCHER, cfg.appName)
                // Subclase de la actividad del motor que añade el HUD de rendimiento (menú ⚙).
                val hudOk = edit.duplicateActivity(ENGINE_MAIN, HUD_ACTIVITY)
                // Icono opcional: reemplaza el del motor si se eligió uno.
                val iconPng = AppIcon.load(ctx, cfg.iconUri)
                val icon = TemplateIcons.plan(ctx, engine, iconPng, edit.getApplicationIconId())
                if (icon != null) {
                    if (!edit.setApplicationIcon(icon.resId)) edit.removeApplicationIcon()
                }
                val manifest = edit.toBytes()
                val arsc0 = ez.getInputStream(ez.getEntry("resources.arsc")).use { it.readBytes() }
                check(ArscPatcher.renamePackage(arsc0, oldPkg, pkg) > 0) { "No se pudo cambiar el paquete en resources.arsc" }
                val arsc = if (icon != null) icon.patchArsc(arsc0) else arsc0

                ZipOutputStream(unsigned.outputStream().buffered(1 shl 16)).use { out ->
                    out.setLevel(Deflater.BEST_SPEED)
                    val names = ArrayList<String>()
                    ez.entries().asSequence()
                        .filter { !it.isDirectory && !it.name.startsWith("META-INF/") && it.name != "AndroidManifest.xml" && it.name != "resources.arsc" &&
                            !(icon != null && TemplateStore.isIconEntry(it.name)) && icon?.skip?.contains(it.name) != true }
                        .forEach { e -> names += e.name; copyEntry(ez, e, out) }
                    out.putNextEntry(ZipEntry("AndroidManifest.xml")); out.write(manifest); out.closeEntry()
                    writeBytes(out, "resources.arsc", arsc, stored = true)
                    icon?.let { ic -> ic.add.forEach { (path, bytes) -> writeBytes(out, path, bytes, stored = false) } }

                    require(ctx.assets.list("overlay")?.contains("overlay.dex") == true) {
                        "El lanzador no está en esta compilación de la app (revisa el paso \"Compilar overlay\" en Actions)."
                    }
                    out.putNextEntry(ZipEntry(nextDexName(names)))
                    ctx.assets.open("overlay/overlay.dex").use { it.copyTo(out) }
                    out.closeEntry()

                    progress(12, "Copiando el juego")
                    val rels = ArrayList<String>()
                    var ini: String? = null
                    val seen = HashSet<String>()
                    val total = prep.forEachGameFile { rel, open ->
                        val path = "assets/game/$rel"
                        if (rel.lowercase() in extraConflicts) return@forEachGameFile
                        if (!seen.add(path)) return@forEachGameFile
                        rels += rel
                        if (rel.equals("Game.ini", true)) {
                            val b = open().use { it.readBytes() }
                            ini = String(b, Charsets.ISO_8859_1)
                            writeBytes(out, path, b, stored = false)
                        } else writeEntry(out, path, rel, open)
                        tick(rel, progress)
                    }
                    check(total > 0) { "No se encontró un juego de RPG Maker XP/VX/VX Ace en lo elegido." }

                    if (extra.enabled) {
                        progress(60, "Agregando archivos extra (traducciones/mods)")
                        extra.forEach { rel, open ->
                            val path = "assets/game/$rel"
                            if (seen.add(path)) {
                                writeEntry(out, path, rel, open)
                                tick(rel, progress)
                            }
                        }
                    }

                    var rtpIncluded = ""
                    val rtp = prep.rtpNameFor(ini, rels)
                    if (rtp != null) {
                        val saved = ctx.getSharedPreferences("templates", 0).getString("rtp_uri", null)
                        var n = 0
                        if (saved != null) {
                            progress(70, "Copiando el RTP $rtp")
                            n = try {
                                prep.forEachRtpFile(Uri.parse(saved), rtp) { rel, open ->
                                    writeEntry(out, "assets/rtp/$rtp/$rel", rel, open)
                                    tick(rel, progress)
                                }
                            } catch (e: Exception) { 0 }
                        }
                        if (n > 0) rtpIncluded = rtp
                        else warning = "El juego usa el RTP \"$rtp\" y el APK se creó SIN él: fallará con errores de archivos que faltan " +
                            "(por ejemplo Graphics/Titles2/...). Elige la carpeta RTP en Plantillas y vuelve a crear el APK."
                    }

                    val meta = JSONObject()
                        .put("id", pkg.substringAfterLast('.'))
                        .put("title", cfg.appName)
                        .put("rtp", rtpIncluded)
                        .put("version", version)
                    writeBytes(out, "assets/unityport_rgss.json", meta.toString().toByteArray(), stored = false)
                    if (hudOk) writeBytes(out, "assets/unityport_hud.txt", "1".toByteArray(), stored = false)
                }
            }

            progress(85, "Alineando (zipalign)")
            val aligned = File(work, "aligned.apk")
            ZipAligner.align(File(unsigned.path), File(aligned.path))
            progress(92, "Firmando (v1+v2+v3)")
            val outDir = File(ctx.filesDir, "out").apply { mkdirs() }
            val signed = File(outDir, "${pkg}_${System.currentTimeMillis()}.apk")
            ApkSigning.sign(aligned, signed)
            outDir.listFiles()?.forEach { f ->
                if (f != signed && f.name.startsWith("${pkg}_") && f.name.endsWith(".apk")) runCatching { f.delete() }
            }
            progress(100, "APK listo")
            return signed
        } finally {
            extra.close()
            runCatching { work.deleteRecursively() }
            val cutoff = System.currentTimeMillis() - 24L * 3600_000
            workRoot.listFiles()?.forEach { d -> if (d != work && d.lastModified() < cutoff) runCatching { d.deleteRecursively() } }
        }
    }

    private fun tick(name: String, progress: (Int, String) -> Unit) {
        count++
        val now = System.currentTimeMillis()
        if (now - lastUi > 500) {
            lastUi = now
            progress(12 + minOf(70, count / 30), "Copiados $count archivos · ${name.substringAfterLast('/')}")
        }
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

    private fun writeBytes(out: ZipOutputStream, path: String, bytes: ByteArray, stored: Boolean) {
        val e = ZipEntry(path)
        if (stored) {
            e.method = ZipEntry.STORED; e.size = bytes.size.toLong(); e.compressedSize = e.size
            e.crc = CRC32().also { it.update(bytes) }.value
        }
        out.putNextEntry(e); out.write(bytes); out.closeEntry()
    }

    /** Medios y archivos .rgss*a ya vienen comprimidos: se guardan tal cual (dos pasadas: CRC y copia). */
    private fun writeEntry(out: ZipOutputStream, path: String, rel: String, open: () -> InputStream) {
        val ext = rel.substringAfterLast('.', "").lowercase()
        // Texturas sueltas: se recomprimen sin cambiar el tamaño (los tilesets y sprites usan sus píxeles).
        if (ImageOptimizer.isImage(rel)) {
            val raw = ImageOptimizer.readSmall(open)
            if (raw != null) {
                val bytes = ImageOptimizer.optimize(raw, rel, cfg.quality, allowResize = false)
                val e = ZipEntry(path)
                e.method = ZipEntry.STORED; e.size = bytes.size.toLong(); e.compressedSize = e.size
                e.crc = CRC32().also { it.update(bytes) }.value
                out.putNextEntry(e); out.write(bytes); out.closeEntry()
                return
            }
        }
        if (ext !in storeExt) {
            out.putNextEntry(ZipEntry(path)); open().use { it.copyTo(out) }; out.closeEntry()
            return
        }
        val crc = CRC32()
        var size = 0L
        open().use { ins ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = ins.read(buf); if (n < 0) break; crc.update(buf, 0, n); size += n }
        }
        val e = ZipEntry(path)
        e.method = ZipEntry.STORED; e.size = size; e.compressedSize = size; e.crc = crc.value
        out.putNextEntry(e); open().use { it.copyTo(out) }; out.closeEntry()
    }
}
