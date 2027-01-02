package com.example.unityport.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.example.unityport.detector.EngineDetector
import com.example.unityport.detector.GameEngine
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Ayudas de GameMaker 8: encuentra el ejecutable real del juego (por firma binaria) en una
 * carpeta o ZIP y recorre TODOS los archivos de su carpeta para meterlos en el APK.
 */
class Gm8Prep(private val ctx: Context, private val cfg: PortConfig) {
    companion object {
        private const val NO_EXE =
            "No se encontró un ejecutable de GameMaker 8 (.exe) en lo elegido. " +
                "Elige la carpeta del juego (con su .exe) o su ZIP."
        private const val SOURCE_ONLY =
            "El juego es un proyecto fuente de GameMaker 8 (.gmk/.gm81). Ábrelo en GameMaker 8, " +
                "crea el ejecutable para PC (.exe) y vuelve a elegir la carpeta o el ZIP con ese .exe."
        private const val MAX_CANDIDATES = 12

        /** Archivos que no se copian: metadatos del sistema operativo. */
        fun keepGameFile(rel: String): Boolean {
            val segs = rel.replace('\\', '/').split('/')
            if (segs.any { it.isEmpty() || it == "." || it == ".." || it.contains(':') }) return false
            if (segs.any { it.equals("__MACOSX", true) }) return false
            val n = segs.last().lowercase()
            if (n == ".ds_store" || n == "thumbs.db" || n == "desktop.ini") return false
            return true
        }
    }

    private var folderBase: DocumentFile? = null
    private var zip: File? = null
    private var zipPrefix = ""

    /** Localiza la carpeta del juego (la del .exe de GameMaker 8). Lanza un error claro si no hay. */
    fun locate() {
        if (cfg.sourceIsZip) locateZip() else locateFolder()
    }

    private fun locateFolder() {
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(cfg.gameTreeUri))
            ?: error("No se puede abrir la carpeta elegida")
        var sawSource = false
        val exes = ArrayList<Pair<DocumentFile, DocumentFile>>()

        fun walk(d: DocumentFile, parent: DocumentFile, depth: Int) {
            if (depth > 10) return
            for (f in d.listFiles()) {
                val name = f.name ?: continue
                if (f.isDirectory) walk(f, d, depth + 1)
                else {
                    val low = name.lowercase()
                    if (low.endsWith(".gmk") || low.endsWith(".gm81") || low.endsWith(".gm82")) sawSource = true
                    if (low.endsWith(".exe") && !EngineDetector.isIgnorableExe(low) && exes.size < 80) {
                        exes += f to parent
                    }
                }
            }
        }
        walk(root, root, 0)

        val ordered = exes.sortedByDescending { it.first.length() }.take(MAX_CANDIDATES)
        for ((f, parent) in ordered) {
            val e = ctx.contentResolver.openInputStream(f.uri)?.use { s ->
                EngineDetector.detectFromStream(s, f.name ?: "")
            }
            if (e != null && e.isGameMaker8) {
                folderBase = parent
                return
            }
        }
        error(if (sawSource) SOURCE_ONLY else NO_EXE)
    }

    private fun locateZip() {
        val tmp = File(ctx.cacheDir, "gm8_src.zip")
        ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))?.use { i ->
            tmp.outputStream().use { i.copyTo(it) }
        } ?: error("No se puede leer el ZIP elegido")
        try {
            var sawSource = false
            ZipFile(tmp).use { zf ->
                val all = zf.entries().asSequence().filter { !it.isDirectory }.toList()
                val exes = ArrayList<ZipEntry>()
                for (e in all) {
                    val rel = e.name.replace('\\', '/')
                    val low = rel.substringAfterLast('/').lowercase()
                    if (low.endsWith(".gmk") || low.endsWith(".gm81") || low.endsWith(".gm82")) sawSource = true
                    if (low.endsWith(".exe") && !EngineDetector.isIgnorableExe(low)) exes += e
                }
                for (e in exes.sortedByDescending { it.size }.take(MAX_CANDIDATES)) {
                    val rel = e.name.replace('\\', '/')
                    val engine = zf.getInputStream(e).use { s ->
                        EngineDetector.detectFromStream(s, rel.substringAfterLast('/'))
                    }
                    if (engine.isGameMaker8) {
                        val dir = rel.substringBeforeLast('/', "")
                        zipPrefix = if (dir.isEmpty()) "" else "$dir/"
                        zip = tmp
                        return
                    }
                }
            }
            error(if (sawSource) SOURCE_ONLY else NO_EXE)
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    /**
     * Recorre todos los archivos de la carpeta del juego (relativos a esa carpeta) y llama a [action].
     * Devuelve la cantidad de archivos entregados.
     */
    internal fun forEachGameFile(action: (String, () -> InputStream) -> Unit): Int {
        val seen = HashSet<String>()
        var count = 0
        fun emit(rel: String, open: () -> InputStream) {
            if (!keepGameFile(rel) || !seen.add(rel)) return
            action(rel, open)
            count++
        }

        val dir = folderBase
        if (dir != null) {
            fun walk(d: DocumentFile, rel: String) {
                for (f in d.listFiles()) {
                    val name = f.name ?: continue
                    val r = if (rel.isEmpty()) name else "$rel/$name"
                    if (f.isDirectory) walk(f, r)
                    else emit(r) { ctx.contentResolver.openInputStream(f.uri)!! }
                }
            }
            walk(dir, "")
            return count
        }

        val src = zip ?: return 0
        val prefix = zipPrefix
        ZipFile(src).use { zf ->
            for (e in zf.entries()) {
                if (e.isDirectory) continue
                val name = e.name.replace('\\', '/')
                if (!name.startsWith(prefix)) continue
                val rel = name.removePrefix(prefix)
                if (rel.isEmpty()) continue
                emit(rel) { zf.getInputStream(e) }
            }
        }
        return count
    }

    fun release() {
        zip?.delete()
        zip = null
        folderBase = null
        zipPrefix = ""
    }
}
