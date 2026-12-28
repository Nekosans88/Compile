package com.example.unityport.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * WOLF RPG Editor -> APK propio usando el APK de EasyWolf (Apache-2.0/MIT) como motor.
 * La plantilla aporta el motor Rust (libmain.so) + la actividad. El juego se copia a assets/Data/.
 */
class EasyWolfApkBuilder(private val ctx: Context, private val cfg: PortConfig) {
    var warning: String? = null
        private set

    companion object {
        const val ENGINE_PKG = "com.easywolf.engine"
        const val TEMPLATE_ASSET = "engines/easywolf-android.apk"
        const val IMPORTED = "engines/easywolf.apk"

        fun importedEngine(ctx: Context) = File(ctx.filesDir, IMPORTED)

        fun findEngine(ctx: Context): File? {
            val imported = importedEngine(ctx)
            if (imported.exists() && imported.length() > 0) return imported
            // bundled in assets
            val cached = File(ctx.filesDir, "engines/easywolf_cached.apk")
            if (cached.exists() && cached.length() > 0) return cached
            if (ctx.assets.list("engines")?.contains("easywolf-android.apk") == true) {
                cached.parentFile?.mkdirs()
                ctx.assets.open("engines/easywolf-android.apk").use { i -> cached.outputStream().use { i.copyTo(it) } }
                if (cached.length() > 0) return cached
            }
            return try {
                val ai = ctx.packageManager.getApplicationInfo(ENGINE_PKG, 0)
                File(ai.sourceDir)
            } catch (e: PackageManager.NameNotFoundException) { null }
        }

        fun validate(f: File): Boolean = try {
            ZipFile(f).use { z ->
                z.getEntry("classes.dex") != null && z.getEntry("AndroidManifest.xml") != null &&
                    z.getEntry("lib/arm64-v8a/libmain.so") != null
            }
        } catch (e: Exception) { false }

        fun describeEngine(ctx: Context): String {
            val f = findEngine(ctx) ?: return "no disponible"
            return if (validate(f)) "EasyWolf disponible" else "APK no válido"
        }

        fun importEngine(ctx: Context, src: File): Boolean {
            val dst = importedEngine(ctx)
            dst.parentFile?.mkdirs()
            return try {
                src.inputStream().use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
                validate(dst)
            } catch (e: Exception) { dst.delete(); false }
        }
    }

    private lateinit var workDir: File
    private val work get() = workDir

    fun build(progress: (Int, String) -> Unit): File {
        val engine = findEngine(ctx) ?: error(
            "No se encontró el motor EasyWolf. La app debería incluirlo; reinstala o importa un APK de EasyWolf.")
        require(validate(engine)) { "El APK del motor EasyWolf no es válido." }
        val pkg = cfg.packageName
        workDir = File(ctx.filesDir, "work_easywolf").apply { deleteRecursively(); mkdirs() }
        val unsigned = File(work, "unsigned.apk")

        ZipFile(engine).use { ez ->
            progress(6, "Adaptando el manifiesto del motor EasyWolf")
            val edit = AxmlEditor.parse(ez.getInputStream(ez.getEntry("AndroidManifest.xml")).use { it.readBytes() })
            val oldPkg = edit.getPackage()
            edit.setPackage(pkg)
            edit.renamePackageStrings(oldPkg, pkg)
            edit.setApplicationLabel(cfg.appName)
            val manifest = edit.toBytes()

            val arsc0 = ez.getInputStream(ez.getEntry("resources.arsc")).use { it.readBytes() }
            check(ArscPatcher.renamePackage(arsc0, oldPkg, pkg) > 0) { "No se pudo cambiar el paquete en resources.arsc" }
            val arsc = arsc0

            progress(15, "Copiando motor")
            ZipOutputStream(unsigned.outputStream().buffered(1 shl 16)).use { out ->
                out.setLevel(Deflater.BEST_SPEED)
                ez.entries().asSequence()
                    .filter { !it.isDirectory && !it.name.startsWith("META-INF/") &&
                            it.name != "AndroidManifest.xml" && it.name != "resources.arsc" }
                    .forEach { e -> copyEntry(ez, e, out) }
                out.putNextEntry(ZipEntry("AndroidManifest.xml")); out.write(manifest); out.closeEntry()
                writeBytes(out, "resources.arsc", arsc, stored = true)

                progress(30, "Empaquetando el juego en assets/Data/")
                val (gameFiles, tomlBytes) = collectGameFiles()
                val seen = HashSet<String>()
                gameFiles.forEach { (rel, open) ->
                    val path = "assets/Data/$rel"
                    if (!seen.add(path)) return@forEach
                    out.putNextEntry(ZipEntry(path))
                    open().use { it.copyTo(out) }
                    out.closeEntry()
                }
                tomlBytes?.let { b ->
                    writeBytes(out, "assets/easywolf.toml", b, stored = false)
                }
                progress(80, "Juego empaquetado")
            }
        }

        progress(85, "Alineando (zipalign)")
        val aligned = File(work, "aligned.apk")
        run(listOf(File(ctx.applicationInfo.nativeLibraryDir, "libzipalign.so").path, "-p", "-f", "4", unsigned.path, aligned.path))

        progress(92, "Firmando (v1+v2+v3)")
        val signed = File(ctx.filesDir, "out/${cfg.packageName}.apk").apply { parentFile!!.mkdirs() }
        ApkSigning.sign(aligned, signed)
        progress(100, "APK EasyWolf listo")
        return signed
    }

    private fun collectGameFiles(): Pair<List<Pair<String, () -> InputStream>>, ByteArray?> {
        val out = ArrayList<Pair<String, () -> InputStream>>()
        var toml: ByteArray? = null

        fun normalizeDataRoot(list: List<androidx.documentfile.provider.DocumentFile>): androidx.documentfile.provider.DocumentFile? {
            // returns the Data dir if present
            return list.firstOrNull { it.isDirectory && it.name?.equals("Data", true) == true }
        }

        if (cfg.sourceIsZip) {
            val tmp = File(work, "game_src.zip")
            ctx.contentResolver.openInputStream(android.net.Uri.parse(cfg.gameTreeUri))!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            val z = ZipFile(tmp)
            // find Data root
            val entries = z.entries().asSequence().toList()
            val hasDataDir = entries.any { it.name.startsWith("Data/") || it.name.equals("Data", true) }
            val prefix = if (hasDataDir) "Data/" else ""
            entries.forEach { e ->
                if (e.isDirectory) return@forEach
                var name = e.name
                if (prefix.isNotEmpty() && name.startsWith(prefix)) name = name.removePrefix(prefix)
                if (name.isEmpty()) return@forEach
                if (name.equals("easywolf.toml", true)) { toml = z.getInputStream(e).use { it.readBytes() }; return@forEach }
                // skip if inside nested Data? already handled
                val bytes = z.getInputStream(e).use { it.readBytes() }
                out += name to { java.io.ByteArrayInputStream(bytes) }
            }
            z.close()
        } else if (!cfg.sourceIsApk) {
            val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(ctx, android.net.Uri.parse(cfg.gameTreeUri))!!
            val dataDir = root.listFiles().firstOrNull { it.isDirectory && it.name?.equals("Data", true) == true }
            val base = dataDir ?: root
            // toml from root or base parent
            fun findToml(d: androidx.documentfile.provider.DocumentFile) {
                d.listFiles().forEach { f ->
                    if (!f.isDirectory && f.name?.equals("easywolf.toml", true) == true) {
                        toml = ctx.contentResolver.openInputStream(f.uri)!!.use { it.readBytes() }
                    }
                }
            }
            findToml(root)
            if (dataDir != null) findToml(dataDir)
            fun walk(d: androidx.documentfile.provider.DocumentFile, rel: String) {
                d.listFiles().forEach { f ->
                    val name = f.name ?: return@forEach
                    if (name.equals("easywolf.toml", true)) return@forEach
                    val r = if (rel.isEmpty()) name else "$rel/$name"
                    if (f.isDirectory) walk(f, r) else {
                        val bytes = ctx.contentResolver.openInputStream(f.uri)!!.use { it.readBytes() }
                        out += r to { java.io.ByteArrayInputStream(bytes) }
                    }
                }
            }
            walk(base, "")
        }
        return out to toml
    }

    private fun copyEntry(z: ZipFile, e: ZipEntry, out: ZipOutputStream) {
        val ne = ZipEntry(e.name)
        if (e.method == ZipEntry.STORED) { ne.method = ZipEntry.STORED; ne.size = e.size; ne.compressedSize = e.size; ne.crc = e.crc }
        out.putNextEntry(ne)
        z.getInputStream(e).use { it.copyTo(out) }
        out.closeEntry()
    }

    private fun writeBytes(out: ZipOutputStream, name: String, data: ByteArray, stored: Boolean) {
        val e = ZipEntry(name)
        if (stored) { e.method = ZipEntry.STORED; e.size = data.size.toLong(); e.compressedSize = data.size.toLong(); e.crc = CRC32().also { it.update(data) }.value }
        out.putNextEntry(e); out.write(data); out.closeEntry()
    }

    private fun run(cmd: List<String>) {
        val p = try { ProcessBuilder(cmd).redirectErrorStream(true).start() } catch (e: java.io.IOException) {
            error("No se puede ejecutar ${File(cmd[0]).name}: ${e.message}")
        }
        val log = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "Falló ${File(cmd[0]).name}: $log" }
    }
}
