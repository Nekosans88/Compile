package com.example.unityport.core

import android.content.Context
import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Ren'Py (novela visual) -> APK propio usando una plantilla del motor Ren'Py.
 * La plantilla es un APK de Ren'Py (importado o de una app instalada): aporta librenpython.so,
 * las clases Java y el motor Python (assets/private.mp3 + assets/x-renpy/x-common). El juego se
 * copia de su distribución (game/ con .rpyc o .rpa) a assets/x-game, con el prefijo x- que Ren'Py
 * espera dentro del APK. Se conserva el resto de la plantilla y se cambian paquete, nombre y firma.
 * Como en Unity, la plantilla debe ser de la misma versión de Ren'Py que el juego (o del mismo major).
 */
class RenpyApkBuilder(private val ctx: Context, private val cfg: PortConfig) {
    /** Aviso para el usuario (por ejemplo, plantilla de otra versión). */
    var warning: String? = null
        private set

    companion object {
        /** Medios, scripts y paquetes ya comprimidos: se guardan tal cual (lectura más rápida). */
        private val storeExt = setOf(
            "png", "jpg", "jpeg", "webp", "gif", "avif", "ogg", "opus", "mp3", "wav", "flac", "m4a",
            "mp4", "webm", "mkv", "avi", "rpa", "rpyc", "rpymc", "rpyb", "ttf", "otf", "woff", "woff2"
        )

        /** Ren'Py espera cada segmento de assets/x-game con el prefijo "x-". */
        fun apkPath(rel: String): String =
            "assets/x-game/" + rel.split('/').filter { it.isNotEmpty() }.joinToString("/") { "x-$it" }

        /** Fuente de respaldo: el juego pide Lato.ttf pero no la trae (en PC se usa la del sistema). */
        private const val FALLBACK_FONT_ASSET = "lato.ttf"
        private const val FALLBACK_FONT_ENTRY = "assets/x-renpy/x-common/x-Lato.ttf"

        internal fun keepTemplateEntry(name: String, targetAbi: String?, stripIcons: Boolean = false): Boolean {
            if (isSignatureEntry(name) || name == "AndroidManifest.xml" || name == "resources.arsc") return false
            if (stripIcons && TemplateStore.isIconEntry(name)) return false
            if (name.startsWith("assets/x-game/") || name.startsWith("assets/game/")) return false
            return NativeAbis.keep(name, targetAbi)
        }

        /** Archivos de firma de META-INF: se quitan para firmar de nuevo. El resto de META-INF
         *  (por ejemplo META-INF/services, que usan algunas librerías) se conserva. */
        internal fun isSignatureEntry(name: String): Boolean {
            if (!name.startsWith("META-INF/")) return false
            val rest = name.removePrefix("META-INF/")
            if (rest.contains('/')) return false
            val up = rest.uppercase()
            return up == "MANIFEST.MF" || up.startsWith("SIG-") || up.endsWith(".SF") ||
                up.endsWith(".RSA") || up.endsWith(".DSA") || up.endsWith(".EC")
        }
    }

    fun build(progress: (Int, String) -> Unit): File {
        val prep = RenpyPrep(ctx, cfg)
        val extra = ExtraOverlay(ctx, cfg)
        try {
            progress(4, "Analizando el juego Ren'Py")
            val gameVersion = prep.locate()
            extra.prepare()
            val extraConflicts = extra.conflicts()
            val (tpl, tplWarning) = RenpyTemplateStore.ensure(ctx, gameVersion, progress)
            warning = tplWarning
            val targetAbi = NativeAbis.target(tpl.abis)
                ?: error("La plantilla Ren'Py no trae librerías para este teléfono (${Abi.primary}).")
            val pkg = cfg.packageName
            val work = File(ctx.filesDir, "work_renpy").apply { deleteRecursively(); mkdirs() }
            val unsigned = File(work, "unsigned.apk")
            val iconPng = AppIcon.load(ctx, cfg.iconUri)

            ZipFile(tpl.file).use { z ->
                progress(8, "Adaptando la plantilla Ren'Py")
                val me = z.getEntry("AndroidManifest.xml") ?: error("La plantilla no tiene AndroidManifest.xml")
                val edit = AxmlEditor.parse(z.getInputStream(me).use { it.readBytes() })
                val oldPkg = edit.getPackage()?.takeIf { it.isNotBlank() }
                    ?: error("No se pudo leer el paquete de la plantilla Ren'Py")
                if (oldPkg != pkg) {
                    edit.setPackage(pkg)
                    edit.renamePackageStrings(oldPkg, pkg)
                }
                edit.setApplicationLabel(cfg.appName)
                edit.setLauncherLabel(cfg.appName)
                // Icono: si se eligió uno, reemplaza el de la plantilla; si no, se conserva el de la plantilla.
                val icon = TemplateIcons.plan(ctx, tpl.file, iconPng, edit.getApplicationIconId())
                if (icon != null) {
                    if (!edit.setApplicationIcon(icon.resId)) edit.removeApplicationIcon()
                }
                val manifest = edit.toBytes()

                val ae = z.getEntry("resources.arsc") ?: error("La plantilla no tiene resources.arsc")
                var arsc = z.getInputStream(ae).use { it.readBytes() }
                if (oldPkg != pkg) {
                    require(ArscPatcher.renamePackage(arsc, oldPkg, pkg) > 0) {
                        "No se pudo cambiar el paquete en la plantilla Ren'Py (resources.arsc). Importa otra plantilla."
                    }
                }
                if (icon != null) arsc = icon.patchArsc(arsc)

                val entries = z.entries().asSequence().filter { !it.isDirectory }.toList()
                val templateHasLato = entries.any { it.name == FALLBACK_FONT_ENTRY }
                ZipOutputStream(unsigned.outputStream().buffered(1 shl 16)).use { out ->
                    out.setLevel(Deflater.BEST_SPEED)
                    progress(12, "Copiando el motor Ren'Py")
                    entries.forEach { e ->
                        if (keepTemplateEntry(e.name, targetAbi, icon != null) && icon?.skip?.contains(e.name) != true) copyEntry(z, e, out)
                    }
                    writeBytes(out, "AndroidManifest.xml", manifest, stored = false)
                    writeBytes(out, "resources.arsc", arsc, stored = true)
                    icon?.let { ic -> ic.add.forEach { (path, bytes) -> writeBytes(out, path, bytes, stored = false) } }

                    progress(16, "Copiando el juego")
                    var count = 0
                    var lastUi = 0L
                    var gameHasLato = false
                    val total = prep.forEachGameFile { rel, open ->
                        if (rel.lowercase() in extraConflicts) return@forEachGameFile
                        if (rel.substringAfterLast('/').equals("Lato.ttf", true)) gameHasLato = true
                        writeEntry(out, apkPath(rel), rel, open)
                        count++
                        val now = System.currentTimeMillis()
                        if (now - lastUi > 500) {
                            lastUi = now
                            progress(16 + minOf(64, count / 25), "Copiados $count archivos · ${rel.substringAfterLast('/')}")
                        }
                    }
                    check(total > 0) {
                        "No se encontraron archivos del juego Ren'Py (game/*.rpyc o *.rpa)."
                    }
                    if (extra.enabled) {
                        progress(80, "Agregando archivos extra (traducciones/mods)")
                        extra.forEach { rel, open ->
                            if (RenpyPrep.keepFile(rel)) writeEntry(out, apkPath(rel), rel, open)
                        }
                    }
                    if (!gameHasLato && !templateHasLato) {
                        // Ren'Py busca la fuente en el juego y luego en el motor (x-common).
                        val font = ctx.assets.open(FALLBACK_FONT_ASSET).use { it.readBytes() }
                        writeBytes(out, FALLBACK_FONT_ENTRY, font, stored = true)
                    }
                }
            }

            progress(85, "Alineando (zipalign)")
            val aligned = File(work, "aligned.apk")
            ZipAligner.align(File(unsigned.path), File(aligned.path))
            progress(92, "Firmando (v1+v2+v3)")
            val signed = File(ctx.filesDir, "out/$pkg.apk").apply { parentFile!!.mkdirs() }
            ApkSigning.sign(aligned, signed)
            progress(100, "APK listo")
            return signed
        } finally {
            extra.close()
            prep.release()
        }
    }

    private fun copyEntry(z: ZipFile, e: ZipEntry, out: ZipOutputStream) {
        val ne = ZipEntry(e.name)
        if (e.method == ZipEntry.STORED) {
            ne.method = ZipEntry.STORED
            ne.size = e.size
            ne.compressedSize = e.size
            ne.crc = e.crc
        }
        out.putNextEntry(ne)
        z.getInputStream(e).use { it.copyTo(out) }
        out.closeEntry()
    }

    private fun writeBytes(out: ZipOutputStream, path: String, bytes: ByteArray, stored: Boolean) {
        val e = ZipEntry(path)
        if (stored) {
            e.method = ZipEntry.STORED
            e.size = bytes.size.toLong()
            e.compressedSize = e.size
            e.crc = CRC32().also { it.update(bytes) }.value
        }
        out.putNextEntry(e)
        out.write(bytes)
        out.closeEntry()
    }

    /** Copia un archivo del juego; medios y .rpyc/.rpa ya vienen comprimidos y se guardan sin comprimir. */
    private fun writeEntry(out: ZipOutputStream, path: String, rel: String, open: () -> InputStream): Long {
        val ext = rel.substringAfterLast('.', "").lowercase()
        if (ext !in storeExt) {
            out.putNextEntry(ZipEntry(path))
            var size = 0L
            open().use { ins ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    size += n
                }
            }
            out.closeEntry()
            return size
        }
        val crc = CRC32()
        var size = 0L
        open().use { ins ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
                size += n
            }
        }
        val e = ZipEntry(path)
        e.method = ZipEntry.STORED
        e.size = size
        e.compressedSize = size
        e.crc = crc.value
        out.putNextEntry(e)
        open().use { it.copyTo(out) }
        out.closeEntry()
        return size
    }

    private fun run(cmd: List<String>) {
        val p = try { ProcessBuilder(cmd).redirectErrorStream(true).start() } catch (e: java.io.IOException) {
            error("No se puede ejecutar ${File(cmd[0]).name} en este teléfono (${Abi.primary}).")
        }
        val log = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "Falló ${File(cmd[0]).name}: $log" }
    }
}
