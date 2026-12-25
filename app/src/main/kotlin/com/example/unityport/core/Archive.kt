package com.example.unityport.core

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** Origen de archivos de un juego dentro de un contenedor (ZIP, paquete de NW.js...). */
interface Archive : Closeable {
    /** Rutas con '/' como separador; solo archivos. */
    val names: List<String>
    fun open(name: String): InputStream
}

/** ZIP aleatorio con Commons Compress: lee también Deflate64, BZip2 y otros métodos que escribe 7-Zip. */
class JavaZipArchive(file: File) : Archive {
    private val z = ZipFile.builder().setFile(file).get()
    private val map: Map<String, ZipArchiveEntry> =
        z.entries.asSequence().filter { !it.isDirectory }.associateBy { it.name.replace('\\', '/') }
    override val names: List<String> = map.keys.toList()
    override fun open(name: String): InputStream = z.getInputStream(map.getValue(name))
    override fun close() = z.close()
}

/**
 * ZIP con datos delante: así empaqueta NW.js los juegos (nw.exe + app.nw pegados en un solo .exe).
 * También lee ZIP normales (prefijo 0). No soporta ZIP64.
 */
class PrefixedZipArchive private constructor(
    private val raf: RandomAccessFile,
    private val prefix: Long,
    private val entries: Map<String, Ent>
) : Archive {
    class Ent(val method: Int, val comp: Long, val offset: Long)

    override val names: List<String> = entries.keys.toList()

    override fun open(name: String): InputStream {
        val e = entries.getValue(name)
        raf.seek(prefix + e.offset)
        val h = ByteArray(30); raf.readFully(h)
        require(le32(h, 0) == 0x04034b50L) { "Cabecera local inválida: $name" }
        val start = prefix + e.offset + 30 + le16(h, 26) + le16(h, 28)
        val raw = Bounded(raf, start, e.comp)
        return when (e.method) {
            0 -> raw
            8 -> InflaterInputStream(raw, Inflater(true))
            else -> error("Método de compresión ${e.method} no soportado: $name")
        }
    }

    override fun close() = raf.close()

    private class Bounded(private val raf: RandomAccessFile, private var pos: Long, length: Long) : InputStream() {
        private val end = pos + length
        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= end) return -1
            raf.seek(pos)
            val n = raf.read(b, off, minOf(len.toLong(), end - pos).toInt())
            if (n > 0) pos += n
            return n
        }
    }

    companion object {
        private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8)
        private fun le32(b: ByteArray, o: Int): Long =
            (b[o].toLong() and 255) or ((b[o + 1].toLong() and 255) shl 8) or
                ((b[o + 2].toLong() and 255) shl 16) or ((b[o + 3].toLong() and 255) shl 24)

        fun openOrNull(f: java.io.File): PrefixedZipArchive? {
            val raf = RandomAccessFile(f, "r")
            try {
                val size = raf.length()
                val tailLen = minOf(size, 65557L).toInt()
                val tail = ByteArray(tailLen)
                raf.seek(size - tailLen); raf.readFully(tail)
                var i = tailLen - 22
                while (i >= 0 && !(tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                        tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte())) i--
                if (i < 0) { raf.close(); return null }
                val eocdPos = size - tailLen + i
                val cdSize = le32(tail, i + 12)
                val cdOff = le32(tail, i + 16)
                if (cdSize == 0xFFFFFFFFL || cdOff == 0xFFFFFFFFL) { raf.close(); return null } // ZIP64
                val prefix = eocdPos - cdSize - cdOff
                if (prefix < 0) { raf.close(); return null }
                val cd = ByteArray(cdSize.toInt())
                raf.seek(prefix + cdOff); raf.readFully(cd)
                val map = LinkedHashMap<String, Ent>()
                var p = 0
                while (p + 46 <= cd.size && le32(cd, p) == 0x02014b50L) {
                    val method = le16(cd, p + 10)
                    val comp = le32(cd, p + 20)
                    val nl = le16(cd, p + 28); val xl = le16(cd, p + 30); val cl = le16(cd, p + 32)
                    val off = le32(cd, p + 42)
                    val name = String(cd, p + 46, nl, Charsets.UTF_8).replace('\\', '/')
                    if (!name.endsWith("/")) map[name] = Ent(method, comp, off)
                    p += 46 + nl + xl + cl
                }
                if (map.isEmpty()) { raf.close(); return null }
                return PrefixedZipArchive(raf, prefix, map)
            } catch (e: Exception) {
                runCatching { raf.close() }
                return null
            }
        }
    }
}
