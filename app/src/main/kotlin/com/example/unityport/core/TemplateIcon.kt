package com.example.unityport.core

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Icono de la plantilla: el recurso de launcher de la plantilla (resources.arsc) y los archivos que se
 * sustituyen por el icono elegido. Las rutas .xml (iconos adaptativos o vectoriales) se cambian a .png
 * dentro de resources.arsc (mismo largo) y se escribe ahí el PNG elegido.
 */
class TemplateIcon(
    val resId: Int,
    val skip: Set<String>,            // entradas de la plantilla que no se copian
    val add: Map<String, ByteArray>,  // entradas que se escriben con el icono elegido
    val renames: Map<String, String>  // ruta .xml -> ruta .png (para parchear resources.arsc)
) {
    fun patchArsc(arsc: ByteArray): ByteArray = ArscPaths.patch(arsc, renames)
}

object TemplateIcons {
    /** Recurso de icono: id, tipo/nombre y todos sus archivos (una ruta por configuración). */
    data class Res(val id: Int, val type: String, val name: String, val paths: List<String>)

    // aapt2 reciente imprime recurso y archivo en la misma línea: "resource 0x.. mipmap/ic_launcher (mdpi) (file) res/..png type=PNG".
    // Por eso no se exige fin de línea y se busca "(file)" en cualquier parte.
    private val resRe = Regex("""^\s*resource (0x[0-9a-fA-F]+) (\S+)/(\S+)""")
    private val fileRe = Regex("""\(file\) (\S+)""")
    private val prefer = listOf("ic_launcher", "app_icon", "icon", "ic_app", "launcher_icon")

    /**
     * Plan para dejar solo el icono elegido: devuelve null si no se puede (sin icono, sin tabla de
     * recursos o sin aapt2). [hint] es el id que usa el manifiesto de la plantilla, si se conoce.
     */
    fun plan(ctx: Context, template: File, iconPng: ByteArray?, hint: Int? = null): TemplateIcon? {
        if (iconPng == null) return null
        val res = find(ctx, template, hint) ?: return null
        val skip = HashSet<String>()
        val add = HashMap<String, ByteArray>()
        val renames = HashMap<String, String>()
        for (raw in res.paths) {
            val path = raw.replace('\\', '/')
            if (path.endsWith(".xml", true)) {
                val png = path.dropLast(4) + ".png"
                renames[path] = png
                skip += path
                add[png] = iconPng
            } else {
                skip += path
                add[path] = iconPng
            }
        }
        return if (add.isEmpty()) null else TemplateIcon(res.id, skip, add, renames)
    }

    /** Busca el recurso de icono de la plantilla leyendo su resources.arsc con aapt2. */
    fun find(ctx: Context, template: File, hint: Int? = null): Res? = runCatching {
        val out = dump(ctx, template) ?: return null
        val all = ArrayList<Res>()
        var res: Res? = null
        var paths = ArrayList<String>()
        for (line in out.lineSequence()) {
            val m = resRe.find(line)
            if (m != null) {
                res?.let { all += it.copy(paths = paths) }
                res = Res(m.groupValues[1].toLong(16).toInt(), m.groupValues[2], m.groupValues[3], emptyList())
                paths = ArrayList()
                // aapt2 reciente pone la ruta en la misma línea del recurso.
                fileRe.find(line)?.let { paths += it.groupValues[1] }
            } else {
                fileRe.find(line)?.let { if (res != null) paths += it.groupValues[1] }
            }
        }
        res?.let { all += it.copy(paths = paths) }
        pick(all, hint)
    }.getOrNull()

    private fun pick(all: List<Res>, hint: Int?): Res? {
        val withFiles = all.filter { it.paths.isNotEmpty() }
        hint?.let { id -> withFiles.firstOrNull { it.id == id }?.let { return it } }
        for (p in prefer) withFiles.firstOrNull { it.type.startsWith("mipmap") && it.name.equals(p, true) }?.let { return it }
        for (p in prefer) withFiles.firstOrNull { it.name.equals(p, true) }?.let { return it }
        withFiles.firstOrNull { it.type.startsWith("mipmap") && it.name.contains("icon", true) }?.let { return it }
        withFiles.firstOrNull { it.type.startsWith("mipmap") && it.name.contains("launcher", true) }?.let { return it }
        return withFiles.filter { it.type.startsWith("mipmap") }.takeIf { it.size == 1 }?.first()
    }

    /** aapt2 necesita un manifiesto en el contenedor: si la plantilla no lo tiene, usa una copia mínima. */
    private fun dump(ctx: Context, template: File): String? {
        val tmp = File(ctx.cacheDir, "icon_dump_${System.nanoTime()}.zip")
        return try {
            ZipFile(template).use { z ->
                val arsc = z.getEntry("resources.arsc") ?: return null
                if (z.getEntry("AndroidManifest.xml") != null) {
                    aapt(ctx, "dump", "resources", template.path)
                } else {
                    ZipOutputStream(tmp.outputStream().buffered(1 shl 16)).use { out ->
                        out.putNextEntry(ZipEntry("AndroidManifest.xml"))
                        out.write(AxmlManifest.web("unityport.icon", "x"))
                        out.closeEntry()
                        out.putNextEntry(ZipEntry("resources.arsc"))
                        z.getInputStream(arsc).use { it.copyTo(out) }
                        out.closeEntry()
                    }
                    aapt(ctx, "dump", "resources", tmp.path)
                }
            }
        } catch (e: Exception) { null } finally {
            runCatching { tmp.delete() }
        }
    }

    private fun aapt(ctx: Context, vararg args: String): String? = try {
        val p = ProcessBuilder(listOf(Tools.binaryPath(ctx, "libaapt2.so")) + args)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) null else out
    } catch (e: Exception) { null }
}

/** Cambia rutas de archivo dentro de resources.arsc. Las nuevas rutas deben medir lo mismo. */
private object ArscPaths {
    fun patch(arsc: ByteArray, renames: Map<String, String>): ByteArray {
        if (renames.isEmpty()) return arsc
        var out = arsc
        for ((from, to) in renames) {
            if (from.length != to.length) continue
            out = replace(out, from.toByteArray(Charsets.UTF_8), to.toByteArray(Charsets.UTF_8))
            out = replace(out, from.toByteArray(Charsets.UTF_16LE), to.toByteArray(Charsets.UTF_16LE))
        }
        return out
    }

    /** Reemplaza todas las apariciones de [from] por [to] (mismo tamaño). Devuelve el mismo arreglo si no hay. */
    private fun replace(src: ByteArray, from: ByteArray, to: ByteArray): ByteArray {
        if (from.isEmpty() || from.size != to.size) return src
        var first = -1
        var i = 0
        while (i <= src.size - from.size) {
            var same = true
            for (j in from.indices) if (src[i + j] != from[j]) { same = false; break }
            if (same) { first = i; break }
            i++
        }
        if (first < 0) return src
        val out = src.copyOf()
        var p = first
        while (p <= out.size - from.size) {
            var same = true
            for (j in from.indices) if (out[p + j] != from[j]) { same = false; break }
            if (same) {
                to.copyInto(out, p)
                p += from.size
            } else p++
        }
        return out
    }
}
