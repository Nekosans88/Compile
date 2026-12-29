package com.example.unityport.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Archivos extra elegidos por el usuario (traducciones de fans, mods).
 * Se copian en la raíz del juego y reemplazan los archivos del juego con el mismo nombre.
 * Acepta una carpeta o un ZIP. Solo lee metadatos y copia en streaming (sin cargar archivos en RAM).
 */
class ExtraOverlay(private val ctx: Context, private val cfg: PortConfig) : Closeable {
    private val zipItems = ArrayList<Pair<String, ZipEntry>>()
    private val docItems = ArrayList<Pair<String, Uri>>()
    private val keys = HashSet<String>()
    private var zf: ZipFile? = null
    private var tmp: File? = null
    private var prepared = false

    val enabled: Boolean get() = !cfg.extraUri.isNullOrBlank()

    /** Lee la lista de archivos extra. No carga su contenido. */
    fun prepare() {
        if (prepared) return
        prepared = true
        val uriText = cfg.extraUri ?: return
        if (uriText.isBlank()) return
        val uri = Uri.parse(uriText)
        if (cfg.extraIsZip) {
            val f = File(ctx.cacheDir, "extra_${System.nanoTime()}.zip")
            try {
                ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { i.copyTo(it) } }
                    ?: error("No se pudo abrir el ZIP de archivos extra.")
                val z = ZipFile(f)
                zf = z
                tmp = f
                for (e in z.entries()) {
                    if (e.isDirectory) continue
                    val rel = safeRel(e.name) ?: continue
                    if (keys.add(rel.lowercase())) zipItems += rel to e
                }
            } catch (e: Throwable) {
                f.delete()
                throw e
            }
        } else {
            val root = DocumentFile.fromTreeUri(ctx, uri)
                ?: error("No se pudo abrir la carpeta de archivos extra.")
            fun walk(d: DocumentFile, rel: String) {
                for (x in d.listFiles()) {
                    val n = x.name ?: continue
                    val r = if (rel.isEmpty()) n else "$rel/$n"
                    if (x.isDirectory) walk(x, r)
                    else {
                        val safe = safeRel(r) ?: continue
                        if (keys.add(safe.lowercase())) docItems += safe to x.uri
                    }
                }
            }
            walk(root, "")
        }
    }

    /** Rutas relativas en minúscula que el extra reemplaza. */
    fun conflicts(): Set<String> = keys

    /** Recorre los archivos extra; [open] crea un flujo nuevo cada vez. */
    fun forEach(action: (String, () -> InputStream) -> Unit) {
        zipItems.forEach { (rel, e) -> action(rel) { zf!!.getInputStream(e) } }
        docItems.forEach { (rel, u) -> action(rel) { ctx.contentResolver.openInputStream(u)!! } }
    }

    override fun close() {
        runCatching { zf?.close() }
        zf = null
        runCatching { tmp?.delete() }
        tmp = null
        zipItems.clear()
        docItems.clear()
        keys.clear()
        prepared = false
    }

    private fun safeRel(raw: String): String? {
        val n = raw.replace('\\', '/').trimStart('/')
        if (n.isEmpty()) return null
        val segs = n.split('/')
        if (segs.any { it.isEmpty() || it == "." || it == ".." || it.contains(':') }) return null
        return segs.joinToString("/")
    }
}
