package com.example.unityport.core

import android.content.Context
import android.net.Uri
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.*

/**
 * Reempaqueta un APK Unity de Android (Mono o IL2CPP) sin tocar su runtime:
 * conserva libunity.so / libil2cpp.so / metadata, quita la firma vieja, añade el layout táctil
 * y el overlay, alinea y firma de nuevo.
 * Limitación: el AndroidManifest binario se conserva, así que el package NO cambia.
 * Si el original está instalado con otra firma, hay que desinstalarlo antes.
 */
class ApkRepacker(private val ctx: Context, private val cfg: PortConfig) {
    private val nativeDir get() = File(ctx.applicationInfo.nativeLibraryDir)
    private var extraConflicts: Set<String> = emptySet()

    fun build(progress: (Int, String) -> Unit): File {
        val extra = ExtraOverlay(ctx, cfg)
        extra.prepare()
        extraConflicts = extra.conflicts()
        return try { build(progress, extra) } finally { extra.close() }
    }

    private fun build(progress: (Int, String) -> Unit, extra: ExtraOverlay): File {
        val work = File(ctx.filesDir, "work").apply { deleteRecursively(); mkdirs() }
        val src = File(work, "source.apk")
        progress(5, "Copiando APK original")
        ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))!!.use { i -> src.outputStream().use { i.copyTo(it) } }

        progress(30, "Reempaquetando")
        val unsigned = File(work, "unsigned.apk")
        val layout = Json.encodeToString(ListSerializer(TouchButton.serializer()), cfg.buttons).toByteArray()
        ZipOutputStream(unsigned.outputStream().buffered(1 shl 16)).use { out ->
            ZipFile(src).use { z ->
                z.entries().asSequence()
                    .filter { e ->
                        if (e.name.startsWith("META-INF/") || e.name == "assets/touch_layout.json") return@filter false
                        if (e.name.startsWith("assets/bin/Data/") &&
                            e.name.removePrefix("assets/bin/Data/").lowercase() in extraConflicts) return@filter false
                        true
                    }
                    .forEach { e ->
                        if (cfg.quality != Quality.HIGH && ImageOptimizer.isImage(e.name) &&
                            e.size in 1..ImageOptimizer.MAX_BYTES) {
                            val raw = z.getInputStream(e).use { it.readBytes() }
                            val opt = ImageOptimizer.optimize(raw, e.name, cfg.quality)
                            if (opt !== raw) {
                                out.putNextEntry(ZipEntry(e.name)); out.write(opt); out.closeEntry()
                                return@forEach
                            }
                        }
                        val ne = ZipEntry(e.name)
                        if (e.method == ZipEntry.STORED) { ne.method = ZipEntry.STORED; ne.size = e.size; ne.compressedSize = e.size; ne.crc = e.crc }
                        out.putNextEntry(ne); z.getInputStream(e).use { it.copyTo(out) }; out.closeEntry()
                    }
            }
            if (extra.enabled) {
                progress(55, "Agregando archivos extra (traducciones/mods)")
                extra.forEach { rel, open ->
                    out.putNextEntry(ZipEntry("assets/bin/Data/$rel"))
                    open().use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
            out.putNextEntry(ZipEntry("assets/touch_layout.json")); out.write(layout); out.closeEntry()
            out.putNextEntry(ZipEntry("assets/unityport_quality.txt")); out.write(cfg.quality.name.lowercase().toByteArray()); out.closeEntry()
            ctx.assets.list("overlay")?.filter { !it.endsWith(".dex") }?.forEach { n ->
                if (n.endsWith(".so")) {
                    val c = CRC32(); var size = 0L
                    ctx.assets.open("overlay/$n").use { ins ->
                        val buf = ByteArray(1 shl 16)
                        while (true) { val r = ins.read(buf); if (r < 0) break; c.update(buf, 0, r); size += r }
                    }
                    val e = ZipEntry("lib/arm64-v8a/$n").apply {
                        method = ZipEntry.STORED; this.size = size; compressedSize = size; crc = c.value
                    }
                    out.putNextEntry(e)
                    ctx.assets.open("overlay/$n").use { it.copyTo(out) }
                    out.closeEntry()
                } else {
                    out.putNextEntry(ZipEntry("assets/overlay/$n"))
                    ctx.assets.open("overlay/$n").use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
        }
        src.delete()

        progress(70, "Alineando (zipalign)")
        val aligned = File(work, "aligned.apk")
        run(listOf(File(nativeDir, "libzipalign.so").path, "-p", "-f", "4", unsigned.path, aligned.path))

        progress(85, "Firmando (v1+v2+v3)")
        val signed = File(ctx.filesDir, "out/${cfg.packageName}.apk").apply { parentFile!!.mkdirs() }
        ApkSigning.sign(aligned, signed)
        progress(100, "APK listo")
        return signed
    }

    private fun run(cmd: List<String>) {
        val p = try { ProcessBuilder(cmd).redirectErrorStream(true).start() } catch (e: java.io.IOException) {
            error("No se puede ejecutar ${File(cmd[0]).name} en este tel\u00e9fono (${Abi.primary}): faltan binarios para esa arquitectura.")
        }
        val log = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "Falló ${File(cmd[0]).name}: $log" }
    }
}
