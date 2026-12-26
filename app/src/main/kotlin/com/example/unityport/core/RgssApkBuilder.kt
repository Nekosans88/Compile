package com.example.unityport.core

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * RPG Maker XP/VX/VX Ace -> APK propio, sin depender de la app mkxp-z instalada.
 * El motor mkxp-z Reworked va incluido en UnityPort (assets/engine/<abi>).
 * Se le cambia el package, la etiqueta y la actividad de arranque, y se le añade el juego (assets/game), el RTP
 * (assets/rtp) y un lanzador que en el primer arranque copia todo a la carpeta privada y abre el motor.
 * La versión del juego es un hash de su contenido: volver a crear el APK con los mismos archivos no recopia nada.
 * mkxp-z es GPLv2+/GPLv3: si compartes el APK resultante, debes cumplir esa licencia.
 */
class RgssApkBuilder(private val ctx: Context, private val cfg: PortConfig) {
    /** Avisos para el usuario (por ejemplo, RTP ausente). */
    var warning: String? = null
        private set

    companion object {
        const val ENGINE_LAUNCHER = "com.hatkid.mkxpz.launcher.LauncherActivity"
        const val NEW_LAUNCHER = "com.unityport.overlay.RgssLauncherActivity"
        /** Motores incluidos en la app, por ABI (assets/engine). */
        private val BUNDLED = mapOf("arm64-v8a" to "mkxpz-arm64.apk", "armeabi-v7a" to "mkxpz-v7a.apk")

        private fun bundledAsset(ctx: Context): String? {
            val name = BUNDLED[Abi.primary] ?: return null
            val list = runCatching { ctx.assets.list("engine") }.getOrNull() ?: return null
            return if (list.contains(name)) name else null
        }

        /** APK del motor incluido en la app; se extrae a la carpeta interna una sola vez. */
        @Synchronized
        fun findEngine(ctx: Context): File? {
            val name = bundledAsset(ctx) ?: return null
            val out = File(ctx.filesDir, "engines/$name")
            if (out.exists() && out.length() > 0) return out
            return try {
                out.parentFile?.mkdirs()
                val tmp = File.createTempFile("engine_", ".part", out.parentFile)
                try {
                    ctx.assets.open("engine/$name").use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                    if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true) }
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
                out
            } catch (e: Exception) { null }
        }

        /** ¿Es un APK de mkxp-z Reworked con las librerías del motor? */
        fun validate(f: File): Boolean = try {
            ZipFile(f).use { z ->
                z.getEntry("AndroidManifest.xml") != null && z.getEntry("resources.arsc") != null &&
                    z.entries().asSequence().any { it.name.endsWith("libmkxp-z.so") }
            }
        } catch (e: Exception) { false }

        private val storeExt = setOf("png", "jpg", "jpeg", "gif", "ogg", "mp3", "m4a", "webm", "mp4",
            "rgssad", "rgss2a", "rgss3a")
    }

    private var lastUi = 0L
    private var count = 0

    fun build(progress: (Int, String) -> Unit): File {
        val engine = findEngine(ctx) ?: error(
            "El motor mkxp-z no está incluido en esta compilación de UnityPort. " +
                "Usa el APK que genera GitHub Actions.")
        require(validate(engine)) { "El APK del motor no es válido (falta libmkxp-z.so)." }

        val pkg = cfg.packageName
        // Carpeta de trabajo propia de esta compilación: dos ejecuciones no se borran archivos entre sí.
        val workRoot = File(ctx.filesDir, "work_rgss").apply { mkdirs() }
        val work = File.createTempFile("run_", "", workRoot).apply { delete(); mkdirs() }
        try {
        val prep = RgssPrep(ctx, cfg)
        val unsigned = File(work, "unsigned.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        fun mark(rel: String, size: Long) {
            digest.update(rel.toByteArray(Charsets.UTF_8)); digest.update(0)
            digest.update(size.toString().toByteArray(Charsets.UTF_8)); digest.update('\n'.code.toByte())
        }

        ZipFile(engine).use { ez ->
            progress(6, "Adaptando el manifiesto del motor")
            val edit = AxmlEditor.parse(ez.getInputStream(ez.getEntry("AndroidManifest.xml")).use { it.readBytes() })
            val oldPkg = edit.getPackage()
            edit.setPackage(pkg)
            edit.renamePackageStrings(oldPkg, pkg)
            edit.setApplicationLabel(cfg.appName)
            edit.removeLauncherFilters(ENGINE_LAUNCHER)
            edit.addLauncherActivity(NEW_LAUNCHER, cfg.appName)
            val manifest = edit.toBytes()
            val arsc = ez.getInputStream(ez.getEntry("resources.arsc")).use { it.readBytes() }
            check(ArscPatcher.renamePackage(arsc, oldPkg, pkg) > 0) { "No se pudo cambiar el paquete en resources.arsc" }

            ZipOutputStream(unsigned.outputStream().buffered(1 shl 16)).use { out ->
                out.setLevel(Deflater.BEST_SPEED)
                val names = ArrayList<String>()
                ez.entries().asSequence()
                    .filter { !it.isDirectory && !it.name.startsWith("META-INF/") && it.name != "AndroidManifest.xml" && it.name != "resources.arsc" }
                    .forEach { e -> names += e.name; copyEntry(ez, e, out) }
                out.putNextEntry(ZipEntry("AndroidManifest.xml")); out.write(manifest); out.closeEntry()
                writeBytes(out, "resources.arsc", arsc, stored = true)

                require(ctx.assets.list("overlay")?.contains("overlay.dex") == true) {
                    "El lanzador no está en esta compilación de la app (vuelve a compilarla con Gradle)."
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
                    if (!seen.add(path)) return@forEachGameFile
                    rels += rel
                    if (rel.equals("Game.ini", true)) {
                        val b = open().use { it.readBytes() }
                        ini = String(b, Charsets.ISO_8859_1)
                        writeBytes(out, path, b, stored = false)
                        mark("g/$rel", b.size.toLong())
                    } else {
                        val size = writeEntry(out, path, rel, open)
                        mark("g/$rel", size)
                    }
                    tick(rel, progress)
                }
                check(total > 0) { "No se encontró un juego de RPG Maker XP/VX/Ace en lo elegido." }

                var rtpIncluded = ""
                val rtp = prep.rtpNameFor(ini, rels)
                if (rtp != null) {
                    val saved = ctx.getSharedPreferences("templates", 0).getString("rtp_uri", null)
                    var n = 0
                    if (saved != null) {
                        progress(70, "Copiando el RTP $rtp")
                        n = try {
                            prep.forEachRtpFile(Uri.parse(saved), rtp) { rel, open ->
                                val size = writeEntry(out, "assets/rtp/$rtp/$rel", rel, open)
                                mark("r/$rtp/$rel", size)
                                tick(rel, progress)
                            }
                        } catch (e: Exception) { 0 }
                    }
                    if (n > 0) rtpIncluded = rtp
                    else warning = "El juego usa el RTP \"$rtp\" y el APK se creó SIN él: fallará con errores de archivos que faltan " +
                        "(por ejemplo Graphics/Titles2/...). Elige la carpeta RTP en Plantillas y vuelve a crear el APK."
                }

                val version = digest.digest().joinToString("") { "%02x".format(it) }.take(16)
                val meta = JSONObject()
                    .put("id", pkg.substringAfterLast('.'))
                    .put("title", cfg.appName)
                    .put("rtp", rtpIncluded)
                    .put("version", version)
                writeBytes(out, "assets/unityport_rgss.json", meta.toString().toByteArray(), stored = false)
            }
        }

        progress(85, "Alineando (zipalign)")
        val aligned = File(work, "aligned.apk")
        ZipAligner.align(File(unsigned.path), File(aligned.path))
        progress(92, "Firmando (v1+v2+v3)")
        val outDir = File(ctx.filesDir, "out").apply { mkdirs() }
        // Nombre único: una compilación vieja que siga viva no puede pisar este APK.
        val signed = File(outDir, "${pkg}_${System.currentTimeMillis()}.apk")
        ApkSigning.sign(aligned, signed)
        outDir.listFiles()?.forEach { f ->
            if (f != signed && f.name.startsWith("${pkg}_") && f.name.endsWith(".apk")) runCatching { f.delete() }
        }
        progress(100, "APK listo")
        return signed
        } finally {
            runCatching { work.deleteRecursively() }
            // Restos de compilaciones interrumpidas hace más de un día.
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

    /** Medios y archivos .rgss*a ya vienen comprimidos: se guardan tal cual (dos pasadas: CRC y copia). Devuelve el tamaño. */
    private fun writeEntry(out: ZipOutputStream, path: String, rel: String, open: () -> InputStream): Long {
        val ext = rel.substringAfterLast('.', "").lowercase()
        if (ext !in storeExt) {
            out.putNextEntry(ZipEntry(path))
            var size = 0L
            open().use { ins ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = ins.read(buf); if (n < 0) break; out.write(buf, 0, n); size += n }
            }
            out.closeEntry()
            return size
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
