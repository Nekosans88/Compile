package com.example.unityport.detector

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class GameEngine {
    UNITY,
    GAMEMAKER_8_0,
    GAMEMAKER_8_1,
    GAMEMAKER_STUDIO,
    ENIGMA,
    UNKNOWN
}

object EngineDetector {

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

        // 1. GameMaker: Studio (data.win / game.droid -> cabecera "FORM")
        if (header[0] == 0x46.toByte() && header[1] == 0x4F.toByte() &&
            header[2] == 0x52.toByte() && header[3] == 0x4D.toByte()
        ) {
            return GameEngine.GAMEMAKER_STUDIO
        }

        // 2. Proyectos fuente .gmk / .gm81 (Magic: 1234321 -> 0x0012D591)
        val magicInt = buffer.getInt(0)
        if (magicInt == 1234321) {
            val version = buffer.getInt(4)
            return when (version) {
                800 -> GameEngine.GAMEMAKER_8_0
                810 -> GameEngine.GAMEMAKER_8_1
                else -> GameEngine.UNKNOWN
            }
        }

        // 3. ENIGMA (.egm es un ZIP con "PK\x03\x04")
        if (fileName.endsWith(".egm", ignoreCase = true) &&
            header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
        ) {
            return GameEngine.ENIGMA
        }

        // 4. Ejecutable de Windows ("MZ") -> posible GM 8.0 / 8.1
        if (header[0] == 0x4D.toByte() && header[1] == 0x5A.toByte() &&
            fileName.endsWith(".exe", ignoreCase = true)
        ) {
            // Escanea la cabecera ya leída.
            scanBuffer(header, headerLen)?.let { return it }
            // Para ejecutables grandes, saltar hasta el final de la última sección PE.
            val scanStart = computeGmScanStart(header, headerLen)
            var toSkip = scanStart - headerLen
            if (toSkip < 0) toSkip = 0
            skipFully(inputStream, toSkip.toLong())
            return scanStream(inputStream)
        }

        return GameEngine.UNKNOWN
    }

    /** Busca firma de GameMaker 8 en un búfer: magic 1234321 seguido de versión 800/810,
     *  o la firma fija de GM 8.1. */
    private fun scanBuffer(buf: ByteArray, len: Int): GameEngine? {
        val gm81Sig = byteArrayOf(
            0xE8.toByte(), 0x80.toByte(), 0xF2.toByte(), 0xDD.toByte(),
            0xFF.toByte(), 0xC7.toByte(), 0x45.toByte(), 0xF0.toByte()
        )
        var i = 0
        while (i <= len - 8) {
            // magic 1234321 (91 D5 12 00) seguido de versión 800/810
            if (buf[i] == 0x91.toByte() && buf[i + 1] == 0xD5.toByte() &&
                buf[i + 2] == 0x12.toByte() && buf[i + 3] == 0x00.toByte()
            ) {
                val ver = (buf[i + 4].toInt() and 0xFF) or
                    ((buf[i + 5].toInt() and 0xFF) shl 8) or
                    ((buf[i + 6].toInt() and 0xFF) shl 16) or
                    ((buf[i + 7].toInt() and 0xFF) shl 24)
                if (ver == 800) return GameEngine.GAMEMAKER_8_0
                if (ver == 810) return GameEngine.GAMEMAKER_8_1
            }
            // firma fija de GM 8.1
            var match = true
            for (k in gm81Sig.indices) {
                if (buf[i + k] != gm81Sig[k]) { match = false; break }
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
    private fun scanStream(stream: InputStream): GameEngine {
        val chunkSize = 65536
        var prevTail = ByteArray(0)
        val buf = ByteArray(chunkSize + 7)
        while (true) {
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
            scanBuffer(buf, total)?.let { return it }
            val tailLen = minOf(7, total)
            prevTail = buf.copyOfRange(total - tailLen, total)
            if (total < buf.size) break
        }
        return GameEngine.UNKNOWN
    }
}
