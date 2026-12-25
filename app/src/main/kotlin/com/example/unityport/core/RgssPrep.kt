package com.example.unityport.core

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * RPG Maker XP / VX / VX Ace (RGSS). No se genera un APK: la pantalla de juego de mkxp-z no es accesible
 * desde otras apps. Se copia el juego a /storage/emulated/0/mkxp-z/<juego>, se comprueba el RTP que necesita
 * y se deja todo listo para abrir mkxp-z.
 */
class RgssPrep(private val ctx: Context, private val cfg: PortConfig) {
    companion object {
        const val ENGINE_PKG = "com.hatkid.mkxpz"
        private val SCRIPTS = Regex("(^|.*/)Data/Scripts\\.(rxdata|rvdata|rvdata2)$", RegexOption.IGNORE_CASE)
        private val ARCHIVE = Regex("(^|.*/)Game\\.(rgssad|rgss2a|rgss3a)$", RegexOption.IGNORE_CASE)
        private val INI = Regex("(^|.*/)Game\\.ini$", RegexOption.IGNORE_CASE)
    }

    private var lastUi = 0L

    fun run(progress: (Int, String) -> Unit): String {
        if (Build.VERSION.SDK_INT >= 30) check(Environment.isExternalStorageManager()) {
            "Concede \"Acceso a todos los archivos\" a UnityPort (Ajustes → Aplicaciones → UnityPort → Permisos) " +
                "para poder copiar el juego a la carpeta de mkxp-z."
        }
        val base = File(Environment.getExternalStorageDirectory(), "mkxp-z")
        val name = cfg.appName.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "juego" }
        val dest = File(base, name)
        check(dest.isDirectory || dest.mkdirs()) { "No se pudo crear ${dest.path}" }

        progress(8, "Copiando el juego a mkxp-z/$name")
        val copied = try {
            if (cfg.sourceIsZip) fromZip(dest, progress) else fromFolder(dest, progress)
        } catch (e: IllegalArgumentException) {
            error("El ZIP tiene nombres de archivo que Android no puede leer (no UTF-8). Descomprímelo en una PC y elige la carpeta.")
        }
        check(copied > 0) {
            "No se encontró un juego de RPG Maker XP/VX/Ace en lo elegido (busqué Data/Scripts, Game.ini o Game.rgss3a)."
        }
        progress(88, "Comprobando el RTP")
        return report(base, dest, copied, progress)
    }

    // ---------- copia ----------
    private fun tick(count: Int, what: String, progress: (Int, String) -> Unit) {
        val now = System.currentTimeMillis()
        if (now - lastUi > 500) {
            lastUi = now
            progress(8 + minOf(75, count / 20), "Copiados $count archivos · $what")
        }
    }

    private fun copyTree(src: DocumentFile, dst: File, counter: IntArray, progress: (Int, String) -> Unit) {
        dst.mkdirs()
        for (f in src.listFiles()) {
            val n = f.name ?: continue
            val out = File(dst, n)
            if (f.isDirectory) {
                copyTree(f, out, counter, progress)
            } else {
                ctx.contentResolver.openInputStream(f.uri)?.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                counter[0]++
                tick(counter[0], n, progress)
            }
        }
    }

    private fun fromFolder(dest: File, progress: (Int, String) -> Unit): Int {
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(cfg.gameTreeUri)) ?: return 0
        val gameRoot = findGameRoot(root) ?: return 0
        val counter = intArrayOf(0)
        copyTree(gameRoot, dest, counter, progress)
        return counter[0]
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

    private fun fromZip(dest: File, progress: (Int, String) -> Unit): Int {
        val tmp = File(ctx.cacheDir, "rgss_src.zip")
        ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        try {
            return ZipFile(tmp).use { zf ->
                val names = zf.entries().asSequence().filter { !it.isDirectory }.map { it.name.replace('\\', '/') }.toList()
                val prefixes = names.mapNotNull { n -> SCRIPTS.matchEntire(n)?.groupValues?.get(1) } +
                    names.mapNotNull { n -> ARCHIVE.matchEntire(n)?.groupValues?.get(1) } +
                    names.mapNotNull { n -> INI.matchEntire(n)?.groupValues?.get(1) }
                val prefix = prefixes.minByOrNull { it.length } ?: return@use 0
                var count = 0
                val destPath = dest.canonicalPath + File.separator
                zf.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                    val n = e.name.replace('\\', '/')
                    if (!n.startsWith(prefix)) return@forEach
                    val out = File(dest, n.removePrefix(prefix))
                    if (!out.canonicalPath.startsWith(destPath)) return@forEach // evita rutas fuera de la carpeta
                    out.parentFile?.mkdirs()
                    zf.getInputStream(e).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                    count++
                    tick(count, out.name, progress)
                }
                count
            }
        } finally {
            tmp.delete()
        }
    }

    // ---------- reutilizable por el constructor de APK ----------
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
        val tmp = File(ctx.cacheDir, "rgss_src.zip")
        ctx.contentResolver.openInputStream(Uri.parse(cfg.gameTreeUri))!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        try {
            return ZipFile(tmp).use { zf ->
                val names = zf.entries().asSequence().filter { !it.isDirectory }.map { it.name.replace('\\', '/') }.toList()
                val prefixes = names.mapNotNull { n -> SCRIPTS.matchEntire(n)?.groupValues?.get(1) } +
                    names.mapNotNull { n -> ARCHIVE.matchEntire(n)?.groupValues?.get(1) } +
                    names.mapNotNull { n -> INI.matchEntire(n)?.groupValues?.get(1) }
                val prefix = prefixes.minByOrNull { it.length } ?: return@use 0
                var count = 0
                zf.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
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

    /** Igual que rtpName pero a partir del texto de Game.ini y de las rutas del juego (sin copiarlo a disco). */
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

    // ---------- RTP ----------
    /** Game.ini declara el RTP: RTP= (VX / VX Ace) o RTP1= (XP). Sin Game.ini se deduce por las extensiones. */
    private fun rtpName(dest: File): String? {
        val ini = dest.listFiles()?.firstOrNull { it.isFile && it.name.equals("Game.ini", true) }
        if (ini != null) {
            val lines = runCatching { ini.readText(Charsets.ISO_8859_1) }.getOrDefault("").lines()
            for (key in listOf("RTP", "RTP1")) {
                val v = lines.firstOrNull { it.trim().startsWith("$key=", true) }?.substringAfter('=')?.trim()
                if (!v.isNullOrEmpty()) return v
            }
            return null
        }
        val files = dest.walkTopDown().maxDepth(2).filter { it.isFile }.map { it.name.lowercase() }.toList()
        return when {
            files.any { it.endsWith(".rvdata2") || it.endsWith(".rgss3a") } -> "RPGVXAce"
            files.any { it.endsWith(".rvdata") || it.endsWith(".rgss2a") } -> "RPGVX"
            files.any { it.endsWith(".rxdata") || it.endsWith(".rgssad") } -> "Standard"
            else -> null
        }
    }

    private fun hasRtp(dir: File): Boolean =
        dir.isDirectory && dir.listFiles()?.any { it.isDirectory && (it.name.equals("Graphics", true) || it.name.equals("Audio", true)) } == true

    private fun pickRtpRoot(doc: DocumentFile, rtp: String): DocumentFile {
        val kids = doc.listFiles()
        if (kids.any { it.isDirectory && it.name.equals("Graphics", true) }) return doc
        kids.firstOrNull { it.isDirectory && it.name.equals(rtp, true) }?.let { return it }
        return kids.firstOrNull { d -> d.isDirectory && d.listFiles().any { it.isDirectory && it.name.equals("Graphics", true) } } ?: doc
    }

    private fun importRtp(uri: Uri, rtp: String, rtpDir: File, progress: (Int, String) -> Unit): Boolean = try {
        val tree = DocumentFile.fromTreeUri(ctx, uri)
        if (tree == null) false else {
            val counter = intArrayOf(0)
            progress(90, "Copiando el RTP $rtp")
            copyTree(pickRtpRoot(tree, rtp), rtpDir, counter, progress)
            counter[0] > 0
        }
    } catch (e: Exception) { false }

    private fun report(base: File, dest: File, copied: Int, progress: (Int, String) -> Unit): String {
        val sb = StringBuilder("Listo: $copied archivos copiados a ${dest.path}.")
        val rtp = rtpName(dest)
        if (rtp != null) {
            val rtpDir = File(base, "RTP/$rtp")
            when {
                hasRtp(rtpDir) -> sb.append("\nRTP \"$rtp\" encontrado.")
                else -> {
                    val saved = ctx.getSharedPreferences("templates", 0).getString("rtp_uri", null)
                    if (saved != null && importRtp(Uri.parse(saved), rtp, rtpDir, progress) && hasRtp(rtpDir)) {
                        sb.append("\nRTP \"$rtp\" copiado a ${rtpDir.path}.")
                    } else {
                        sb.append("\nFALTA EL RTP \"$rtp\". El juego usa recursos estándar de RPG Maker que no trae, y sin ellos mkxp-z " +
                            "da errores como \"No such file or directory - Graphics/Titles2/...\". Copia la carpeta del RTP " +
                            "(la que contiene Graphics y Audio) a ${rtpDir.path}, o elígela en Plantillas → RTP y vuelve a preparar el juego.")
                    }
                }
            }
        }
        sb.append("\nAbre mkxp-z y pulsa el juego \"${dest.name}\".")
        return sb.toString()
    }
}
