package com.example.unityport.core

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * GameMaker 8.0 / 8.1 / 8.2 -> APK propio usando el APK de gm8runner (MIT) como motor.
 * La plantilla aporta libgm8runner.so, libSDL3.so, SDLActivity y GameActivity. El juego se copia
 * completo a assets/game; un lanzador (Gm8LauncherActivity) lo extrae a la carpeta privada y abre
 * dev.gm8runner.GameActivity con la carpeta del juego, las partidas y el mando táctil.
 */
class GameMakerApkBuilder(private val ctx: Context, private val cfg: PortConfig) {
    var warning: String? = null
        private set

    companion object {
        const val ENGINE_MAIN = "dev.gm8runner.MainActivity"
        const val ENGINE_GAME = "dev.gm8runner.GameActivity"
        const val LAUNCHER = "com.unityport.overlay.Gm8LauncherActivity"

        /** Medios ya comprimidos: se guardan sin comprimir. */
        private val storeExt = setOf(
            "png", "jpg", "jpeg", "webp", "gif", "bmp", "ogg", "mp3", "wav", "m4a", "wma", "mid", "midi",
            "mp4", "webm", "zip"
        )
    }

    fun build(progress: (Int, String) -> Unit): File {
        val prep = Gm8Prep(ctx, cfg)
        val extra = ExtraOverlay(ctx, cfg)
        val workRoot = File(ctx.filesDir, "work_gm8").apply { mkdirs() }
        val work = File.createTempFile("run_", "", workRoot).apply { delete(); mkdirs() }
        try {
            progress(4, "Analizando el juego GameMaker 8")
            prep.locate()
            extra.prepare()
            val extraConflicts = extra.conflicts()
            val tpl = Gm8TemplateStore.ensure(ctx, progress)
            val targetAbi = NativeAbis.target(tpl.abis)
                ?: error("El motor GameMaker 8 no trae librerías para este teléfono (${Abi.primary}).")
            val pkg = cfg.packageName
            val unsigned = File(work, "unsigned.apk")
            val version = System.currentTimeMillis().toString()
            val iconPng = AppIcon.load(ctx, cfg.iconUri)

            ZipFile(tpl.file).use { z ->
                progress(8, "Adaptando el motor GameMaker 8")
                val me = z.getEntry("AndroidManifest.xml") ?: error("El motor no tiene AndroidManifest.xml")
                val edit = AxmlEditor.parse(z.getInputStream(me).use { it.readBytes() })
                val oldPkg = edit.getPackage()?.takeIf { it.isNotBlank() }
                    ?: error("No se pudo leer el paquete del motor GameMaker 8")
                if (oldPkg != pkg) {
                    edit.setPackage(pkg)
                    edit.renamePackageStrings(oldPkg, pkg)
                }
                edit.setApplicationLabel(cfg.appName)
                edit.removeLauncherFilters(ENGINE_MAIN)
                edit.addLauncherActivity(LAUNCHER, cfg.appName)
                val icon = TemplateIcons.plan(ctx, tpl.file, iconPng, edit.getApplicationIconId())
                if (icon != null) {
                    if (!edit.setApplicationIcon(icon.resId)) edit.removeApplicationIcon()
                }
                val manifest = edit.toBytes()

                val ae = z.getEntry("resources.arsc") ?: error("El motor no tiene resources.arsc")
                val arsc0 = z.getInputStream(ae).use { it.readBytes() }
                if (oldPkg != pkg) {
                    require(ArscPatcher.renamePackage(arsc0, oldPkg, pkg) > 0) {
                        "No se pudo cambiar el paquete en el motor GameMaker 8 (resources.arsc)."
                    }
                }
                val arsc = if (icon != null) icon.patchArsc(arsc0) else arsc0

                ZipOutputStream(unsigned.outputStream().buffered(1 shl 16)).use { out ->
                    out.setLevel(Deflater.BEST_SPEED)
                    val names = ArrayList<String>()
                    z.entries().asSequence()
                        .filter { e ->
                            !e.isDirectory && !e.name.startsWith("META-INF/") &&
                                e.name != "AndroidManifest.xml" && e.name != "resources.arsc" &&
                                !(icon != null && TemplateStore.isIconEntry(e.name)) &&
                                icon?.skip?.contains(e.name) != true &&
                                NativeAbis.keep(e.name, targetAbi)
                        }
                        .forEach { e -> names += e.name; copyEntry(z, e, out) }
                    out.putNextEntry(ZipEntry("AndroidManifest.xml")); out.write(manifest); out.closeEntry()
                    writeBytes(out, "resources.arsc", arsc, stored = true)
                    icon?.let { ic -> ic.add.forEach { (path, bytes) -> writeBytes(out, path, bytes, stored = false) } }

                    require(ctx.assets.list("overlay")?.contains("overlay.dex") == true) {
                        "El lanzador no está en esta compilación de la app (revisa el paso \"Compilar overlay\" en Actions)."
                    }
                    out.putNextEntry(ZipEntry(nextDexName(names)))
                    ctx.assets.open("overlay/overlay.dex").use { it.copyTo(out) }
                    out.closeEntry()

                    progress(14, "Copiando el juego")
                    val seen = HashSet<String>()
                    var count = 0
                    var lastUi = 0L
                    val total = prep.forEachGameFile { rel, open ->
                        if (rel.lowercase() in extraConflicts) return@forEachGameFile
                        val path = "assets/game/$rel"
                        if (!seen.add(path)) return@forEachGameFile
                        writeEntry(out, path, rel, open)
                        count++
                        val now = System.currentTimeMillis()
                        if (now - lastUi > 500) {
                            lastUi = now
                            progress(14 + minOf(70, count / 30), "Copiados $count archivos · ${rel.substringAfterLast('/')}")
                        }
                    }
                    check(total > 0) { "No se encontraron archivos del juego GameMaker 8." }
                    if (extra.enabled) {
                        progress(86, "Agregando archivos extra (traducciones/mods)")
                        extra.forEach { rel, open ->
                            val path = "assets/game/$rel"
                            if (seen.add(path)) writeEntry(out, path, rel, open)
                        }
                    }
                    // Icono para la pantalla de carga y mando táctil inicial con los controles elegidos.
                    iconPng?.let { writeBytes(out, "assets/unityport_icon.png", it, stored = false) }
                    val layout = Gm8TouchLayout.build(cfg.buttons).toByteArray()
                    writeBytes(out, "assets/unityport_gm8_layout.cfg", layout, stored = false)
                    val meta = JSONObject()
                        .put("id", pkg.substringAfterLast('.'))
                        .put("title", cfg.appName)
                        .put("version", version)
                    writeBytes(out, "assets/unityport_gm8.json", meta.toString().toByteArray(), stored = false)
                }
            }

            progress(90, "Alineando (zipalign)")
            val aligned = File(work, "aligned.apk")
            ZipAligner.align(File(unsigned.path), File(aligned.path))
            progress(94, "Firmando (v1+v2+v3)")
            val outDir = File(ctx.filesDir, "out").apply { mkdirs() }
            val signed = File(outDir, "${pkg}_${System.currentTimeMillis()}.apk")
            ApkSigning.sign(aligned, signed)
            outDir.listFiles()?.forEach { f ->
                if (f != signed && f.name.startsWith("${pkg}_") && f.name.endsWith(".apk")) runCatching { f.delete() }
            }
            progress(100, "APK GameMaker 8 listo")
            return signed
        } finally {
            extra.close()
            prep.release()
            runCatching { work.deleteRecursively() }
            val cutoff = System.currentTimeMillis() - 24L * 3600_000
            workRoot.listFiles()?.forEach { d -> if (d != work && d.lastModified() < cutoff) runCatching { d.deleteRecursively() } }
        }
    }

    private fun nextDexName(names: List<String>): String {
        val re = Regex("classes(\\d*)\\.dex")
        val max = names.mapNotNull { n -> re.matchEntire(n)?.groupValues?.get(1)?.let { if (it.isEmpty()) 1 else it.toInt() } }.maxOrNull() ?: 0
        return if (max == 0) "classes.dex" else "classes${max + 1}.dex"
    }

    private fun copyEntry(z: ZipFile, e: ZipEntry, out: ZipOutputStream) {
        val ne = ZipEntry(e.name)
        if (e.method == ZipEntry.STORED) {
            ne.method = ZipEntry.STORED; ne.size = e.size; ne.compressedSize = e.size; ne.crc = e.crc
        }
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

    private fun writeEntry(out: ZipOutputStream, path: String, rel: String, open: () -> InputStream) {
        val ext = rel.substringAfterLast('.', "").lowercase()
        // Texturas sueltas: se recomprimen sin cambiar el tamaño (los sprites usan sus píxeles).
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
