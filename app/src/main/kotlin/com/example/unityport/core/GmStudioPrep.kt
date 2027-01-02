package com.example.unityport.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.example.unityport.detector.EngineDetector
import com.example.unityport.detector.GameEngine
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Ayudas de GameMaker: Studio / GameMaker 2: encuentra la carpeta del juego (la que tiene
 * data.win / game.unx / game.droid con cabecera FORM) y recorre TODOS sus archivos para el APK.
 */
class GmStudioPrep(private val ctx: Context, private val cfg: PortConfig) {
    companion object {
        private const val NO_DATA =
            "No se encontró data.win (o game.unx / game.droid) de GameMaker: Studio en lo elegido. " +
                "Elige la carpeta del juego (con data.win) o su ZIP."
        private val DATA_NAMES = setOf("data.win", "game.unx", "game.droid", "game.ios")
        private const val MAX_CANDIDATES = 12

        fun keepGameFile(rel: String): Boolean = Gm8Prep.keepGameFile(rel)
    }

    private var folderBase: DocumentFile? = null
    private var zip: File? = null
    private var zipPrefix = ""

    /** Localiza la carpeta del juego. Lanza un error claro si no hay data.win de GameMaker: Studio. */
    fun locate() {
        if (cfg.sourceIsZip) locateZip() else locateFolder()
    }

    private fun isDataName(name: String): Boolean = name.lowercase() in DATA_NAMES

    /** Carpeta raíz del juego a partir de la ruta del archivo de datos. */
    private fun baseOf(rel: String, name: String): String? {
        val low = name.lowercase()
        if (low == "game.unx" || low == "game.droid" || low == "game.ios") {
            val prefix = rel.removeSuffix(name).trimEnd('/')
            if (prefix.endsWith("assets", true)) return prefix.removeSuffix("assets").trimEnd('/')
        }
        val slash = rel.lastIndexOf('/')
        return if (slash < 0) "" else rel.substring(0, slash)
    }

    private fun locateFolder() {
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(cfg.gameTreeUri))
            ?: error("No se puede abrir la carpeta elegida")
        val dirs = LinkedHashMap<String, DocumentFile>()
        val candidates = ArrayList<Triple<DocumentFile, String, String>>() // archivo, rel, nombre

        fun walk(d: DocumentFile, rel: String, depth: Int) {
            if (depth > 10 || candidates.size >= 80) return
            dirs[rel] = d
            for (f in d.listFiles()) {
                val name = f.name ?: continue
                val r = if (rel.isEmpty()) name else "$rel/$name"
                if (f.isDirectory) walk(f, r, depth + 1)
                else if (isDataName(name)) candidates += Triple(f, r, name)
            }
        }
        walk(root, "", 0)

        val ordered = candidates.sortedWith(compareBy({ it.third.lowercase() != "data.win" }, { it.second.count { c -> c == '/' } }))
            .take(MAX_CANDIDATES)
        for ((f, rel, name) in ordered) {
            val e = ctx.contentResolver.openInputStream(f.uri)?.use { s ->
                EngineDetector.detectFromStream(s, name)
            }
            if (e == GameEngine.GAMEMAKER_STUDIO) {
                val baseRel = baseOf(rel, name) ?: ""
                val baseDir = dirs[baseRel] ?: dirs[""] ?: root
                folderBase = baseDir
                return
            }
        }
        error(NO_DATA)
    }

    private fun locateZip() {
        val tmp = File(ctx.cacheDir, "gmstudio_src.zip")
        ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))?.use { i ->
            tmp.outputStream().use { i.copyTo(it) }
        } ?: error("No se puede leer el ZIP elegido")
        try {
            ZipFile(tmp).use { zf ->
                val all = zf.entries().asSequence().filter { !it.isDirectory }.toList()
                val cands = all.mapNotNull { e ->
                    val rel = e.name.replace('\\', '/')
                    val name = rel.substringAfterLast('/')
                    if (isDataName(name)) Triple(e, rel, name) else null
                }.sortedWith(compareBy({ it.third.lowercase() != "data.win" }, { it.second.count { c -> c == '/' } }))
                    .take(MAX_CANDIDATES)
                for ((e, rel, name) in cands) {
                    val engine = zf.getInputStream(e).use { s -> EngineDetector.detectFromStream(s, name) }
                    if (engine == GameEngine.GAMEMAKER_STUDIO) {
                        val base = baseOf(rel, name) ?: ""
                        zipPrefix = if (base.isEmpty()) "" else "$base/"
                        zip = tmp
                        return
                    }
                }
            }
            error(NO_DATA)
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    /** Recorre todos los archivos de la carpeta del juego (relativos a esa carpeta). */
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
