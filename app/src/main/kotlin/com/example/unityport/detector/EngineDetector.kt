package com.example.unityport.detector

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class GameEngine(val label: String, val supported: Boolean) {
    UNITY("Unity", true),
    RENPY("Ren'Py", true),
    RGSS("RPG Maker XP/VX/VX Ace", true),
    RPG_MAKER_2000("RPG Maker 2000/2003", false),
    WOLF_RPG("WOLF RPG Editor", true),
    HTML5("HTML5 / JavaScript", true),
    RPG_MAKER_MV("RPG Maker MV", true),
    RPG_MAKER_MZ("RPG Maker MZ", true),
    TYRANO("TyranoScript", true),
    GAMEMAKER_8_0("GameMaker 8.0", true),
    GAMEMAKER_8_1("GameMaker 8.1/8.2", true),
    GAMEMAKER_STUDIO("GameMaker: Studio / 2", true),
    ENIGMA("ENIGMA", false),
    GODOT("Godot", false),
    KIRIKIRI("Kirikiri / KAG", false),
    FLASH("Flash (SWF)", false),
    UNKNOWN("motor desconocido", false);

    val isGameMaker8: Boolean get() = this == GAMEMAKER_8_0 || this == GAMEMAKER_8_1
}

object EngineDetector {

    private val GM8_MAGIC = byteArrayOf(0x91.toByte(), 0xD5.toByte(), 0x12.toByte(), 0x00.toByte())
    private val GM81_SIG = byteArrayOf(
        0xE8.toByte(), 0x80.toByte(), 0xF2.toByte(), 0xDD.toByte(),
        0xFF.toByte(), 0xC7.toByte(), 0x45.toByte(), 0xF0.toByte()
    )

    /** Límite del escaneo binario de un .exe (los datos de GM8 están en los primeros MB). */
    private const val MAX_EXE_SCAN = 32L * 1024 * 1024

    /**
     * Detecta el motor a partir de los primeros bytes del flujo devuelto por SAF,
     * sin cargar todo el juego en memoria.
     */
    fun detectFromStream(inputStream: InputStream, fileName: String): GameEngine {
        val header = ByteArray(512)
        var headerLen = 0
        while (headerLen < header.size) {
            val r = inputStream.read(header, headerLen, header.size - headerLen)
            if (r < 0) break
            headerLen += r
        }
        if (headerLen < 8) return GameEngine.UNKNOWN

        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val lowName = fileName.lowercase()

        // 1. GameMaker: Studio / 2 (data.win / game.unx / game.droid -> cabecera "FORM")
        if (lowName in setOf("data.win", "game.unx", "game.droid", "game.ios") &&
            header[0] == 0x46.toByte() && header[1] == 0x4F.toByte() &&
            header[2] == 0x52.toByte() && header[3] == 0x4D.toByte()
        ) {
            return GameEngine.GAMEMAKER_STUDIO
        }

        // 2. Proyectos fuente .gmk / .gm81 / .gm82 (Magic: 1234321 -> 0x0012D591)
        val magicInt = buffer.getInt(0)
        if (magicInt == 1234321) {
            val version = buffer.getInt(4)
            return versionToEngine(version)
        }

        // 3. ENIGMA (.egm es un ZIP con "PK\x03\x04")
        if (lowName.endsWith(".egm") &&
            header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
        ) {
            return GameEngine.ENIGMA
        }

        // 4. Ejecutable de Windows ("MZ") -> posible GM 8.0 / 8.1 / 8.2
        if (header[0] == 0x4D.toByte() && header[1] == 0x5A.toByte() &&
            lowName.endsWith(".exe")
        ) {
            // Escanea la cabecera ya leída.
            scanBuffer(header, headerLen)?.let { return it }
            // Para ejecutables grandes, saltar hasta el final de la última sección PE.
            val scanStart = computeGmScanStart(header, headerLen)
            var toSkip = (scanStart - headerLen).toLong()
            if (toSkip < 0) toSkip = 0
            skipFully(inputStream, toSkip)
            return scanStream(inputStream)
        }

        return GameEngine.UNKNOWN
    }

    private fun versionToEngine(version: Int): GameEngine = when (version) {
        800 -> GameEngine.GAMEMAKER_8_0
        810, 820 -> GameEngine.GAMEMAKER_8_1
        else -> GameEngine.UNKNOWN
    }

    /**
     * Detecta el motor por los nombres de archivo de la carpeta o ZIP (sin abrir su contenido).
     * Los marcadores más específicos tienen prioridad sobre "index.html".
     */
    fun detectFromNames(names: Collection<String>): GameEngine {
        var unity = false
        var renpy = false
        var rgss = false
        var rm2000 = false
        var wolf = false
        var gm8_0 = false
        var gm8_1 = false
        var gmStudio = false
        var enigma = false
        var godot = false
        var kirikiri = false
        var flash = false
        var tyrano = false
        var rpgMv = false
        var rpgMz = false
        var html = false

        for (raw in names) {
            val p = raw.replace('\\', '/').lowercase()
            val n = p.substringAfterLast('/')
            if (n.isEmpty()) continue
            val segs = p.split('/')

            if (segs.any { it.endsWith("_data") } || n == "globalgamemanagers" || n == "level0" ||
                n == "data.unity3d" || n == "unityplayer.dll" || p.contains("/managed/assembly-csharp.dll") ||
                p.startsWith("managed/assembly-csharp.dll")
            ) unity = true

            if (p.startsWith("renpy/") || p.contains("/renpy/") || n == "renpy.py" ||
                n == "renpy.exe" || n.endsWith(".rpa") || n.endsWith(".rpyc") ||
                n.endsWith(".rpymc") || n.endsWith(".rpy") || n.endsWith(".rpym")
            ) renpy = true

            if (n.endsWith(".rgss3a") || n.endsWith(".rgss2a") || n.endsWith(".rgssad") ||
                n.endsWith(".rvdata2") || n.endsWith(".rvdata") || n.endsWith(".rxdata")
            ) rgss = true

            if (n == "rpg_rt.exe" || n == "rpg_rt.ldb" || n.endsWith(".ldb") || n.endsWith(".lmu")) rm2000 = true

            if (n == "data.wolf" || (p.contains("basicdata/") && (n == "game.dat" || n == "commonevent.dat")) ||
                (p.contains("mapdata/") && n.endsWith(".mps"))
            ) wolf = true

            if (n == "data.win" || n == "game.droid" || n == "game.unx" || n == "game.ios") gmStudio = true
            if (n.endsWith(".gmk")) gm8_0 = true
            if (n.endsWith(".gm81") || n.endsWith(".gm82")) gm8_1 = true
            if (n.endsWith(".egm")) enigma = true
            if (n.endsWith(".pck") || n == "project.godot") godot = true
            if (n.endsWith(".xp3")) kirikiri = true
            if (n.endsWith(".swf")) flash = true
            if (p.startsWith("tyrano/") || p.contains("/tyrano/") || n == "config.tjs") tyrano = true
            if (n == "rmmz_core.js" || p.endsWith("js/rmmz_core.js")) rpgMz = true
            if (n == "rpg_core.js" || p.endsWith("js/rpg_core.js")) rpgMv = true
            if (n == "index.html" || n == "index.htm") html = true
        }

        return when {
            gm8_1 -> GameEngine.GAMEMAKER_8_1
            gm8_0 -> GameEngine.GAMEMAKER_8_0
            gmStudio -> GameEngine.GAMEMAKER_STUDIO
            enigma -> GameEngine.ENIGMA
            unity -> GameEngine.UNITY
            renpy -> GameEngine.RENPY
            rgss -> GameEngine.RGSS
            wolf -> GameEngine.WOLF_RPG
            rm2000 -> GameEngine.RPG_MAKER_2000
            tyrano -> GameEngine.TYRANO
            rpgMz -> GameEngine.RPG_MAKER_MZ
            rpgMv -> GameEngine.RPG_MAKER_MV
            godot -> GameEngine.GODOT
            kirikiri -> GameEngine.KIRIKIRI
            flash -> GameEngine.FLASH
            html -> GameEngine.HTML5
            else -> GameEngine.UNKNOWN
        }
    }

    /** ¿El archivo se debe abrir para buscar firmas binarias (GameMaker y derivados)? */
    fun isBinaryCandidate(name: String): Boolean {
        val n = name.substringAfterLast('/').lowercase()
        if (n.endsWith(".gmk") || n.endsWith(".gm81") || n.endsWith(".gm82") || n.endsWith(".egm")) return true
        if (n == "data.win" || n == "game.droid" || n == "game.unx" || n == "game.ios") return true
        if (n.endsWith(".exe") && !isIgnorableExe(n)) return true
        return false
    }

    fun isIgnorableExe(lowName: String): Boolean =
        lowName.startsWith("unins") || lowName.startsWith("vcredist") ||
            lowName == "dxsetup.exe" || lowName == "crashreporter.exe" ||
            lowName.startsWith("unitycrash")

    /** Menor número = se prueba antes. */
    fun candidatePriority(name: String): Int {
        val n = name.substringAfterLast('/').lowercase()
        return when {
            n.endsWith(".gmk") || n.endsWith(".gm81") || n.endsWith(".gm82") || n.endsWith(".egm") -> 0
            n == "data.win" || n == "game.droid" || n == "game.unx" || n == "game.ios" -> 1
            else -> 2
        }
    }

    /** Busca firma de GameMaker 8 en un búfer: magic 1234321 seguido de versión 800/810/820,
     *  o la firma fija de GM 8.1. */
    private fun scanBuffer(buf: ByteArray, len: Int): GameEngine? {
        var i = 0
        while (i <= len - 8) {
            // magic 1234321 (91 D5 12 00) seguido de versión 800/810/820
            if (buf[i] == GM8_MAGIC[0] && buf[i + 1] == GM8_MAGIC[1] &&
                buf[i + 2] == GM8_MAGIC[2] && buf[i + 3] == GM8_MAGIC[3]
            ) {
                val ver = (buf[i + 4].toInt() and 0xFF) or
                    ((buf[i + 5].toInt() and 0xFF) shl 8) or
                    ((buf[i + 6].toInt() and 0xFF) shl 16) or
                    ((buf[i + 7].toInt() and 0xFF) shl 24)
                val e = versionToEngine(ver)
                if (e != GameEngine.UNKNOWN) return e
            }
            // firma fija de GM 8.1 (también aparece en GM 8.2)
            var match = true
            for (k in GM81_SIG.indices) {
                if (buf[i + k] != GM81_SIG[k]) { match = false; break }
            }
            if (match) return GameEngine.GAMEMAKER_8_1
            i++
        }
        return null
    }

    /** Calcula el offset de fin de la última sección PE para empezar el escaneo ahí. */
    private fun computeGmScanStart(h: ByteArray, len: Int): Int {
        if (len < 64) return 0
        val eLfanew = ByteBuffer.wrap(h, 0x3C, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (eLfanew <= 0 || eLfanew + 24 > len) return 0
        if (h[eLfanew] != 'P'.code.toByte() || h[eLfanew + 1] != 'E'.code.toByte()) return 0
        val coffOffset = eLfanew + 4
        if (coffOffset + 20 > len) return 0
        val numSections = ((h[coffOffset + 2].toInt() and 0xFF) or ((h[coffOffset + 3].toInt() and 0xFF) shl 8))
        val sizeOpt = ((h[coffOffset + 16].toInt() and 0xFF) or ((h[coffOffset + 17].toInt() and 0xFF) shl 8))
        val sectionTableOffset = coffOffset + 20 + sizeOpt
        var maxEnd = 0
        for (i in 0 until numSections) {
            val off = sectionTableOffset + i * 40
            if (off + 40 > len) break
            val sizeRaw = ByteBuffer.wrap(h, off + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val ptrRaw = ByteBuffer.wrap(h, off + 20, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val end = ptrRaw + sizeRaw
            if (end > maxEnd) maxEnd = end
        }
        return if (maxEnd > 0) maxEnd else 0
    }

    private fun skipFully(s: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val sk = s.skip(left)
            if (sk <= 0) {
                if (s.read() < 0) break
                left--
            } else {
                left -= sk
            }
        }
    }

    /** Escanea el flujo por bloques, conservando solapamiento para no perder coincidencias entre bloques. */
    private fun scanStream(stream: InputStream, maxBytes: Long = MAX_EXE_SCAN): GameEngine {
        val chunkSize = 65536
        var prevTail = ByteArray(0)
        val buf = ByteArray(chunkSize + 7)
        var readTotal = 0L
        while (readTotal < maxBytes) {
            System.arraycopy(prevTail, 0, buf, 0, prevTail.size)
            var off = prevTail.size
            while (off < buf.size) {
                val r = stream.read(buf, off, buf.size - off)
                if (r < 0) break
                off += r
            }
            val total = off
            if (total == prevTail.size && prevTail.isEmpty()) break
            if (total == 0) break
            readTotal += (total - prevTail.size).toLong()
            scanBuffer(buf, total)?.let { return it }
            val tailLen = minOf(7, total)
            prevTail = buf.copyOfRange(total - tailLen, total)
            if (total < buf.size) break
        }
        return GameEngine.UNKNOWN
    }
}
