package com.example.unityport.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Ayudas de Ren'Py: encuentra la carpeta `game/` del juego (en una carpeta o ZIP), la versión de
 * Ren'Py con la que se compiló (`game/script_version.txt`) y recorre sus archivos.
 * Solo admite distribuciones compiladas: los scripts .rpy sin compilar no se pueden compilar aquí.
 */
class RenpyPrep(private val ctx: Context, private val cfg: PortConfig) {
    companion object {
        private val SCRIPT = Regex("(?i)\\.(rpyc|rpymc|rpa)$")
        private val SOURCE = Regex("(?i)\\.(rpy|rpym)$")
        private val GAME_IN_ZIP = Regex("(?i)^(.*?/)game/")
        private val FONT_EXT = setOf("ttf", "otf", "ttc", "woff", "woff2")
        private const val NO_GAME =
            "No se encontró un juego de Ren'Py (carpeta game/ con archivos .rpyc o .rpa). " +
                "Elige la carpeta principal del juego o su ZIP."
        private const val SOURCE_ONLY =
            "El juego de Ren'Py tiene los scripts sin compilar (.rpy). Crea una distribución para PC " +
                "con Ren'Py (Build Distributions) y elige esa carpeta o ZIP: incluye los scripts compilados (.rpyc)."

        fun isScript(rel: String) = SCRIPT.containsMatchIn(rel)

        fun isFont(name: String) = name.substringAfterLast('.', "").lowercase() in FONT_EXT

        /** Versión a partir de "(8, 6, 2)" o "8.6.2.123"; null si no la encuentra. */
        fun parseVersion(text: String): String? {
            Regex("\\((\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)").find(text)?.let {
                return "${it.groupValues[1]}.${it.groupValues[2]}.${it.groupValues[3]}"
            }
            Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(text)?.let {
                return "${it.groupValues[1]}.${it.groupValues[2]}.${it.groupValues[3]}"
            }
            return null
        }

        /** Archivos que no van al APK: fuentes sin compilar, temporales y copias de seguridad. */
        fun keepFile(rel: String): Boolean {
            val name = rel.substringAfterLast('/')
            if (name.isEmpty() || name.startsWith(".")) return false
            if (rel.split('/').any { it == ".." }) return false
            if (rel.substringAfterLast('.', "").lowercase() in
                setOf("rpy", "rpym", "bak", "swp", "tmp", "pyo", "pyx", "pxd")) return false
            if (rel.startsWith("saves/", true)) return false
            return true
        }

        internal fun readText(input: InputStream, max: Int = 64 * 1024): String {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() < max) {
                val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            return out.toString("ISO-8859-1")
        }
    }

    private var gameDir: DocumentFile? = null
    private var baseDir: DocumentFile? = null
    private var zip: File? = null
    private var zipGame = ""
    private var zipBase = ""
    private var version: String? = null

    /**
     * Busca la carpeta `game/` del juego y devuelve la versión de Ren'Py usada al compilarlo (o null).
     * Acepta la carpeta del juego (con game/) o el propio game/. En ZIP busca .../game/.
     */
    fun locate(): String? {
        version = if (cfg.sourceIsZip) locateZip() else locateFolder()
        return version
    }

    private fun locateFolder(): String? {
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(cfg.gameTreeUri))
            ?: error("No se puede abrir la carpeta elegida")
        var sawSource = false
        var level = listOf(root to null as DocumentFile?)
        repeat(5) {
            val next = ArrayList<Pair<DocumentFile, DocumentFile?>>()
            for ((dir, parent) in level) {
                val kids = dir.listFiles()
                if (kids.any { it.isFile && isScript(it.name.orEmpty()) }) {
                    gameDir = dir
                    baseDir = parent
                    return readVersionFile(dir)
                }
                if (kids.any { it.isFile && SOURCE.containsMatchIn(it.name.orEmpty()) }) sawSource = true
                kids.filter { it.isDirectory }.forEach { next += it to dir }
            }
            level = next
        }
        error(if (sawSource) SOURCE_ONLY else NO_GAME)
    }

    private fun readVersionFile(dir: DocumentFile): String? = try {
        val f = dir.findFile("script_version.txt")
        if (f == null) null else ctx.contentResolver.openInputStream(f.uri)?.use {
            parseVersion(readText(it))
        }
    } catch (e: Exception) { null }

    private fun locateZip(): String? {
        val tmp = File(ctx.cacheDir, "renpy_src.zip")
        ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))!!.use { i ->
            tmp.outputStream().use { i.copyTo(it) }
        }
        try {
            var prefix: String? = null
            var sawSource = false
            ZipFile(tmp).use { zf ->
                for (e in zf.entries.asSequence()) {
                    if (e.isDirectory) continue
                    val n = e.name.replace('\\', '/')
                    val m = GAME_IN_ZIP.find(n) ?: continue
                    val rel = n.substring(m.range.last + 1)
                    if (isScript(rel)) { prefix = m.groupValues[1]; break }
                    if (SOURCE.containsMatchIn(rel)) sawSource = true
                }
                if (prefix != null) {
                    zipGame = prefix + "game/"
                    zipBase = prefix
                    version = runCatching {
                        zf.getEntry(zipGame + "script_version.txt")?.let { e ->
                            zf.getInputStream(e).use { parseVersion(readText(it)) }
                        }
                    }.getOrNull()
                }
            }
            if (prefix == null) {
                tmp.delete()
                error(if (sawSource) SOURCE_ONLY else NO_GAME)
            }
            zip = tmp
            return version
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    /**
     * Recorre los archivos del juego: ruta relativa a game/ y una función que abre un flujo nuevo.
     * Los .rpa se descomprimen y su contenido se entrega como archivos sueltos, porque Ren'Py para
     * Android ignora los .rpa que están dentro del APK. Si un .rpa no se puede leer, se copia tal cual.
     * Las fuentes (.ttf/.otf) que el juego trae en su carpeta raíz (junto a game/) se entregan con
     * su nombre, porque Ren'Py las busca como si estuvieran en game/.
     */
    internal fun forEachGameFile(action: (String, () -> InputStream) -> Unit): Int {
        val seen = HashSet<String>()
        var count = 0
        fun emit(rel: String, open: () -> InputStream) {
            if (seen.add(rel)) {
                action(rel, open)
                count++
            }
        }
        fun rpa(rel: String, tmp: File) {
            try {
                val entries = Rpa.read(tmp)
                if (entries == null) {
                    emit(rel) { FileInputStream(tmp) }
                    return
                }
                for (e in entries) {
                    val name = rpaPath(e.name) ?: continue
                    if (name.endsWith(".rpa", true) || !keepFile(name)) continue
                    emit(name) { Rpa.open(tmp, e.parts) }
                }
            } finally {
                tmp.delete()
            }
        }

        val dir = gameDir
        if (dir != null) {
            val rpas = ArrayList<Pair<String, DocumentFile>>()
            fun walk(d: DocumentFile, rel: String) {
                for (f in d.listFiles()) {
                    val name = f.name ?: continue
                    val r = if (rel.isEmpty()) name else "$rel/$name"
                    if (f.isDirectory) walk(f, r)
                    else if (keepFile(r)) {
                        if (r.endsWith(".rpa", true)) {
                            rpas += r to f
                        } else emit(r) { ctx.contentResolver.openInputStream(f.uri)!! }
                    }
                }
            }
            walk(dir, "")
            baseDir?.listFiles()?.forEach { f ->
                val name = f.name ?: return@forEach
                if (f.isFile && isFont(name) && keepFile(name)) {
                    emit(name) { ctx.contentResolver.openInputStream(f.uri)!! }
                }
            }
            for ((rel, f) in rpas.sortedBy { it.first }) {
                val tmp = File(ctx.cacheDir, "renpy_rpa.tmp")
                val ok = ctx.contentResolver.openInputStream(f.uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) }; true } ?: false
                if (ok) rpa(rel, tmp) else tmp.delete()
            }
            return count
        }
        val src = zip ?: return 0
        ZipFile(src).use { zf ->
            val rpas = ArrayList<Pair<String, ZipArchiveEntry>>()
            for (e in zf.entries.asSequence()) {
                if (e.isDirectory) continue
                val name = e.name.replace('\\', '/')
                if (!name.startsWith(zipGame)) continue
                val rel = name.removePrefix(zipGame)
                if (!keepFile(rel)) continue
                if (rel.endsWith(".rpa", true)) {
                    rpas += rel to e
                } else emit(rel) { zf.getInputStream(e) }
            }
            val base = zipBase
            if (base.isNotEmpty()) {
                for (e in zf.entries.asSequence()) {
                    if (e.isDirectory) continue
                    val name = e.name.replace('\\', '/')
                    if (!name.startsWith(base)) continue
                    val rel = name.removePrefix(base)
                    if (rel.contains('/') || !isFont(rel) || !keepFile(rel)) continue
                    emit(rel) { zf.getInputStream(e) }
                }
            }
            for ((rel, e) in rpas.sortedBy { it.first }) {
                val tmp = File(ctx.cacheDir, "renpy_rpa.tmp")
                zf.getInputStream(e).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                rpa(rel, tmp)
            }
            return count
        }
    }

    /** Nombre de una entrada de .rpa relativo a game/, o null si no es una ruta segura. */
    private fun rpaPath(raw: String): String? {
        if (raw.startsWith("/") || raw.endsWith("/")) return null
        val rel = raw.replace('\\', '/')
        val segs = rel.split('/')
        if (segs.any { it.isEmpty() || it == "." || it == ".." || it.contains(':') }) return null
        return rel
    }

    /** Borra la copia temporal del ZIP. */
    fun release() {
        zip?.delete()
        zip = null
    }
}
