package com.example.unityport.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.File
import java.io.InputStream

/**
 * Ayudas de RPG Maker XP / VX / VX Ace (RGSS) para RgssApkBuilder: encuentra la carpeta del juego
 * dentro de lo elegido (carpeta o ZIP), enumera sus archivos y la carpeta RTP elegida por el usuario.
 * No depende de ninguna app externa: el motor va dentro del APK que se genera.
 */
class RgssPrep(private val ctx: Context, private val cfg: PortConfig) {
    companion object {
        private val SCRIPTS = Regex("(^|.*/)Data/Scripts\\.(rxdata|rvdata|rvdata2)$", RegexOption.IGNORE_CASE)
        private val ARCHIVE = Regex("(^|.*/)Game\\.(rgssad|rgss2a|rgss3a)$", RegexOption.IGNORE_CASE)
        private val INI = Regex("(^|.*/)Game\\.ini$", RegexOption.IGNORE_CASE)
    }

    /** La carpeta del juego es la que tiene Game.ini, Game.rgss*a o Data/Scripts.*; se busca hasta 3 niveles dentro. */
    private fun findGameRoot(root: DocumentFile): DocumentFile? {
        var level = listOf(root)
        repeat(4) {
            val next = ArrayList<DocumentFile>()
            for (d in level) {
                val kids = d.listFiles()
                val names = kids.mapNotNull { it.name }
                val hasIni = names.any { it.equals("Game.ini", true) }
                val hasArc = names.any { ARCHIVE.matches(it) }
                val dataDir = kids.firstOrNull { it.isDirectory && it.name.equals("Data", true) }
                val hasScripts = dataDir?.listFiles()?.any { f -> f.name?.let { SCRIPTS.matches("Data/$it") } == true } == true
                if (hasArc || hasScripts || (hasIni && dataDir != null)) return d
                kids.filterTo(next) { it.isDirectory }
            }
            level = next
        }
        return null
    }

    /** Recorre los archivos del juego (carpeta o ZIP): ruta relativa y una función que abre un flujo nuevo. */
    internal fun forEachGameFile(action: (String, () -> InputStream) -> Unit): Int {
        if (!cfg.sourceIsZip) {
            val root = DocumentFile.fromTreeUri(ctx, Uri.parse(cfg.gameTreeUri)) ?: return 0
            val gameRoot = findGameRoot(root) ?: return 0
            var n = 0
            fun walk(d: DocumentFile, rel: String) {
                for (f in d.listFiles()) {
                    val name = f.name ?: continue
                    val r = if (rel.isEmpty()) name else "$rel/$name"
                    if (f.isDirectory) walk(f, r) else { action(r) { ctx.contentResolver.openInputStream(f.uri)!! }; n++ }
                }
            }
            walk(gameRoot, "")
            return n
        }
        // Copia propia de esta compilación, en filesDir (no en cacheDir): otra compilación no la borra
        // y el sistema no limpia la caché mientras se lee.
        val dir = File(ctx.filesDir, "tmp").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - 24L * 3600_000
        dir.listFiles()?.forEach { f -> if (f.lastModified() < cutoff) runCatching { f.delete() } }
        val tmp = File.createTempFile("rgss_src_", ".zip", dir)
        try {
            val src = ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))
                ?: error("No se pudo abrir el ZIP del juego. Vuelve a elegirlo.")
            src.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            val zf = try {
                ZipFile.builder().setFile(tmp).get()
            } catch (e: Exception) {
                throw IllegalStateException("No se pudo leer el ZIP del juego. Vuelve a elegirlo o descomprímelo en una carpeta.", e)
            }
            return zf.use { zf ->
                val entries = zf.entries.asSequence().filter { e -> !e.isDirectory }.toList()
                val names = entries.map { e -> e.name.replace('\\', '/') }
                val prefixes = names.mapNotNull { n -> SCRIPTS.matchEntire(n)?.groupValues?.get(1) } +
                    names.mapNotNull { n -> ARCHIVE.matchEntire(n)?.groupValues?.get(1) } +
                    names.mapNotNull { n -> INI.matchEntire(n)?.groupValues?.get(1) }
                val prefix = prefixes.minByOrNull { it.length } ?: return@use 0
                var count = 0
                entries.forEach { e ->
                    val n = e.name.replace('\\', '/')
                    if (!n.startsWith(prefix)) return@forEach
                    action(n.removePrefix(prefix)) { zf.getInputStream(e) }
                    count++
                }
                count
            }
        } finally {
            tmp.delete()
        }
    }

    /** Recorre la carpeta RTP elegida por el usuario (la que contiene Graphics y Audio). */
    internal fun forEachRtpFile(uri: Uri, rtp: String, action: (String, () -> InputStream) -> Unit): Int {
        val tree = DocumentFile.fromTreeUri(ctx, uri) ?: return 0
        var n = 0
        fun walk(d: DocumentFile, rel: String) {
            for (f in d.listFiles()) {
                val name = f.name ?: continue
                val r = if (rel.isEmpty()) name else "$rel/$name"
                if (f.isDirectory) walk(f, r) else { action(r) { ctx.contentResolver.openInputStream(f.uri)!! }; n++ }
            }
        }
        walk(pickRtpRoot(tree, rtp), "")
        return n
    }

    /** Game.ini declara el RTP (RTP= en VX/VX Ace, RTP1= en XP). Sin Game.ini se deduce por las extensiones. */
    internal fun rtpNameFor(iniText: String?, rels: Collection<String>): String? {
        if (iniText != null) {
            val lines = iniText.lines()
            for (key in listOf("RTP", "RTP1")) {
                val v = lines.firstOrNull { it.trim().startsWith("$key=", true) }?.substringAfter('=')?.trim()
                if (!v.isNullOrEmpty()) return v
            }
            return null
        }
        val low = rels.map { it.lowercase() }
        return when {
            low.any { it.endsWith(".rvdata2") || it.endsWith(".rgss3a") } -> "RPGVXAce"
            low.any { it.endsWith(".rvdata") || it.endsWith(".rgss2a") } -> "RPGVX"
            low.any { it.endsWith(".rxdata") || it.endsWith(".rgssad") } -> "Standard"
            else -> null
        }
    }

    private fun pickRtpRoot(doc: DocumentFile, rtp: String): DocumentFile {
        val kids = doc.listFiles()
        if (kids.any { it.isDirectory && it.name.equals("Graphics", true) }) return doc
        kids.firstOrNull { it.isDirectory && it.name.equals(rtp, true) }?.let { return it }
        return kids.firstOrNull { d -> d.isDirectory && d.listFiles().any { it.isDirectory && it.name.equals("Graphics", true) } } ?: doc
    }
}
