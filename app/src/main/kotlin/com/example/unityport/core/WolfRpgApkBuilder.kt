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
 * WOLF RPG Editor -> APK propio usando un APK de Wolfrium como motor.
 * La plantilla (APK de Wolfrium) aporta el motor (org.wolfnative.sample.*). El juego se copia
 * a assets/game/ y un lanzador (WolfLauncherActivity) lo extrae y convierte en el primer arranque.
 */
class WolfRpgApkBuilder(private val ctx: Context, private val cfg: PortConfig) {
    private lateinit var workDir: File
    private val work get() = workDir
    var warning: String? = null
        private set

    companion object {
        const val ENGINE_PKG = "org.wolfnative.library"
        const val ENGINE_LAUNCHER = "org.wolfnative.library.SplashActivity"
        const val NEW_LAUNCHER = "com.unityport.overlay.WolfLauncherActivity"
        const val ENGINE_MAIN = "org.wolfnative.sample.MainActivity"

        fun importedEngine(ctx: Context) = File(ctx.filesDir, "engines/wolfrium.apk")

        fun findEngine(ctx: Context): File? {
            val imported = importedEngine(ctx)
            if (imported.exists() && imported.length() > 0) return imported
            return try {
                val ai = ctx.packageManager.getApplicationInfo(ENGINE_PKG, 0)
                File(ai.sourceDir)
            } catch (e: PackageManager.NameNotFoundException) { null }
        }

        fun validate(f: File): Boolean = try {
            ZipFile(f).use { z ->
                z.getEntry("classes.dex") != null && z.getEntry("AndroidManifest.xml") != null
            }
        } catch (e: Exception) { false }

        fun describeEngine(ctx: Context): String {
            val f = findEngine(ctx) ?: return "ninguno"
            return if (validate(f)) "Wolfrium disponible" else "APK no válido"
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

    fun build(progress: (Int, String) -> Unit): File {
        val extra = ExtraOverlay(ctx, cfg)
        extra.prepare()
        return try { build(progress, extra) } finally { extra.close() }
    }

    private fun build(progress: (Int, String) -> Unit, extra: ExtraOverlay): File {
        val engine = findEngine(ctx) ?: error(
            "No se encontró el motor Wolfrium. Instala Wolfrium (org.wolfnative.library) o importa su APK en Plantillas.")
        require(validate(engine)) { "El APK del motor Wolfrium no es válido." }
        require(Tools.runnable(ctx, "libzipalign.so")) {
            "Falta zipalign para esta arquitectura (${Abi.primary})."
        }
        val pkg = cfg.packageName
        val work = File(ctx.filesDir, "work_wolf").apply { deleteRecursively(); mkdirs() }
        this.workDir = work
        val unsigned = File(work, "unsigned.apk")

        ZipFile(engine).use { ez ->
            progress(6, "Adaptando el manifiesto del motor Wolfrium")
            val edit = AxmlEditor.parse(ez.getInputStream(ez.getEntry("AndroidManifest.xml")).use { it.readBytes() })
            val oldPkg = edit.getPackage()
            edit.setPackage(pkg)
            edit.renamePackageStrings(oldPkg, pkg)
            edit.setApplicationLabel(cfg.appName)
            edit.removeLauncherFilters(ENGINE_LAUNCHER)
            edit.addLauncherActivity(NEW_LAUNCHER, cfg.appName)
            val iconPng = AppIcon.load(ctx, cfg.iconUri)
            val icon = TemplateIcons.plan(ctx, engine, iconPng, edit.getApplicationIconId())
            if (icon != null) {
                if (!edit.setApplicationIcon(icon.resId)) edit.removeApplicationIcon()
            }
            val manifest = edit.toBytes()

            val arsc0 = ez.getInputStream(ez.getEntry("resources.arsc")).use { it.readBytes() }
            check(ArscPatcher.renamePackage(arsc0, oldPkg, pkg) > 0) { "No se pudo cambiar el paquete en resources.arsc" }
            val arsc = if (icon != null) icon.patchArsc(arsc0) else arsc0

            progress(15, "Copiando motor + lanzador")
            ZipOutputStream(unsigned.outputStream().buffered(1 shl 16)).use { out ->
                out.setLevel(Deflater.BEST_SPEED)
                val names = ArrayList<String>()
                // Copia todo el motor excepto manifiesto/arsc y firma.
                ez.entries().asSequence()
                    .filter { !it.isDirectory && !it.name.startsWith("META-INF/") &&
                            it.name != "AndroidManifest.xml" && it.name != "resources.arsc" &&
                            !(icon != null && TemplateStore.isIconEntry(it.name)) && icon?.skip?.contains(it.name) != true }
                    .forEach { e -> names += e.name; copyEntry(ez, e, out) }
                out.putNextEntry(ZipEntry("AndroidManifest.xml")); out.write(manifest); out.closeEntry()
                writeBytes(out, "resources.arsc", arsc, stored = true)

                require(ctx.assets.list("overlay")?.contains("overlay.dex") == true) {
                    "El lanzador no está en esta compilación de la app (revisa el paso \"Compilar overlay\" en Actions)."
                }
                out.putNextEntry(ZipEntry(nextDexName(names)))
                ctx.assets.open("overlay/overlay.dex").use { it.copyTo(out) }
                out.closeEntry()

                icon?.let { ic -> ic.add.forEach { (path, bytes) -> writeBytes(out, path, bytes, stored = false) } }

                progress(30, "Empaquetando el juego")
                // Empaqueta el juego en assets/game/...
                var count = 0
                val extraConflicts = extra.conflicts()
                if (cfg.sourceIsZip) {
                    val tmp = File(work, "game_src.zip")
                    ctx.contentResolver.openInputStream(android.net.Uri.parse(cfg.gameTreeUri))!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    ZipFile(tmp).use { z ->
                        z.entries().asSequence().forEach { e ->
                            if (e.isDirectory) return@forEach
                            val rel = e.name.replace('\\', '/')
                            if (rel.lowercase() in extraConflicts) return@forEach
                            val entry = e
                            val path = "assets/game/$rel"
                            writeGame(out, path, rel) { z.getInputStream(entry) }
                            count++
                        }
                    }
                } else if (!cfg.sourceIsApk) {
                    val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(ctx, android.net.Uri.parse(cfg.gameTreeUri))!!
                    fun walk(d: androidx.documentfile.provider.DocumentFile, rel: String) {
                        d.listFiles().forEach { f ->
                            val name = f.name ?: return@forEach
                            val r = if (rel.isEmpty()) name else "$rel/$name"
                            if (f.isDirectory) walk(f, r)
                            else if (r.lowercase() !in extraConflicts) {
                                writeGame(out, "assets/game/$r", r) { ctx.contentResolver.openInputStream(f.uri)!! }
                                count++
                            }
                        }
                    }
                    walk(root, "")
                }
                if (extra.enabled) {
                    progress(55, "Agregando archivos extra (traducciones/mods)")
                    extra.forEach { rel, open ->
                        writeGame(out, "assets/game/$rel", rel, open)
                        count++
                    }
                }
                progress(50, "Juego empaquetado: $count archivos")
            }
        }

        progress(70, "Alineando (zipalign)")
        val aligned = File(work, "aligned.apk")
        run(listOf(File(ctx.applicationInfo.nativeLibraryDir, "libzipalign.so").path, "-p", "-f", "4", unsigned.path, aligned.path))

        progress(85, "Firmando (v1+v2+v3)")
        val signed = File(ctx.filesDir, "out/${cfg.packageName}.apk").apply { parentFile!!.mkdirs() }
        ApkSigning.sign(aligned, signed)
        progress(100, "APK WOLF RPG listo")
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
        out.putNextEntry(ne)
        z.getInputStream(e).use { it.copyTo(out) }
        out.closeEntry()
    }

    /** Copia un archivo del juego; las imágenes se recomprimen sin cambiar el tamaño (los sprites usan sus píxeles). */
    private fun writeGame(out: ZipOutputStream, path: String, rel: String, open: () -> InputStream) {
        if (ImageOptimizer.isImage(rel)) {
            val raw = ImageOptimizer.readSmall(open)
            if (raw != null) {
                val bytes = ImageOptimizer.optimize(raw, rel, cfg.quality, allowResize = false)
                out.putNextEntry(ZipEntry(path)); out.write(bytes); out.closeEntry()
                return
            }
        }
        out.putNextEntry(ZipEntry(path)); open().use { it.copyTo(out) }; out.closeEntry()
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
