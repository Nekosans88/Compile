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
 * Limitación: el AndroidManifest binario se conserva, así que el package NO cambia (el APK se guarda
 * con el nombre del package real, leído del manifiesto). Si el original está instalado con otra firma,
 * hay que desinstalarlo antes.
 */
class ApkRepacker(private val ctx: Context, private val cfg: PortConfig) {
    companion object {
        /** Package real del APK elegido, leído de su AndroidManifest sin copiarlo a disco. */
        fun packageOf(ctx: Context, uri: Uri): String? {
            val input = ctx.contentResolver.openInputStream(uri) ?: return null
            input.use { raw ->
                ZipInputStream(raw.buffered(1 shl 16)).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: return null
                        if (e.name == "AndroidManifest.xml") {
                            return AxmlEditor.parse(z.readBytes()).getPackage()?.takeIf { it.isNotBlank() }
                        }
                    }
                }
            }
        }
    }

    private val nativeDir get() = File(ctx.applicationInfo.nativeLibraryDir)

    fun build(progress: (Int, String) -> Unit): File {
        val work = File(ctx.filesDir, "work").apply { deleteRecursively(); mkdirs() }
        val src = File(work, "source.apk")
        progress(5, "Copiando APK original")
        ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))!!.use { i -> src.outputStream().use { i.copyTo(it) } }

        progress(30, "Reempaquetando")
        val unsigned = File(work, "unsigned.apk")
        val layout = Json.encodeToString(ListSerializer(TouchButton.serializer()), cfg.buttons).toByteArray()
        // El package real es el del manifiesto original; el campo de la interfaz no lo cambia.
        var outPkg = cfg.packageName
        ZipOutputStream(unsigned.outputStream().buffered(1 shl 16)).use { out ->
            ZipFile(src).use { z ->
                z.getEntry("AndroidManifest.xml")?.let { e ->
                    outPkg = runCatching { AxmlEditor.parse(z.getInputStream(e).use { it.readBytes() }).getPackage() }
                        .getOrNull()?.takeIf { it.isNotBlank() } ?: outPkg
                }
                val entries = z.entries().asSequence().toList()
                // Fuera las librerías de otras arquitecturas (x86, la otra ARM): el APK ocupa menos.
                val targetAbi = NativeAbis.target(entries.mapNotNull { NativeAbis.of(it.name) }.toSet())
                entries
                    .filter { !it.name.startsWith("META-INF/") && it.name != "assets/touch_layout.json" && NativeAbis.keep(it.name, targetAbi) }
                    .forEach { e ->
                        // Solo assets del juego: res/ (iconos, nine-patch...) y resources.arsc no se tocan.
                        if (cfg.quality != Quality.HIGH && e.name.startsWith("assets/") && ImageOptimizer.isImage(e.name) &&
                            e.size in 1..(24 * 1024 * 1024)) {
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
            out.putNextEntry(ZipEntry("assets/touch_layout.json")); out.write(layout); out.closeEntry()
            out.putNextEntry(ZipEntry("assets/unityport_quality.txt")); out.write(cfg.quality.name.lowercase().toByteArray()); out.closeEntry()
            ctx.assets.list("overlay")?.filter { !it.endsWith(".dex") }?.forEach { n ->
                val bytes = ctx.assets.open("overlay/$n").readBytes()
                val e = if (n.endsWith(".so")) ZipEntry("lib/arm64-v8a/$n").apply {
                    method = ZipEntry.STORED; size = bytes.size.toLong(); compressedSize = size
                    crc = CRC32().also { it.update(bytes) }.value
                } else ZipEntry("assets/overlay/$n")
                out.putNextEntry(e); out.write(bytes); out.closeEntry()
            }
        }
        src.delete()

        progress(70, "Alineando (zipalign)")
        val aligned = File(work, "aligned.apk")
        run(listOf(File(nativeDir, "libzipalign.so").path, "-p", "-f", "4", unsigned.path, aligned.path))

        progress(85, "Firmando (v1+v2+v3)")
        val signed = File(ctx.filesDir, "out/$outPkg.apk").apply { parentFile!!.mkdirs() }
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
