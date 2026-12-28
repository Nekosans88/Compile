package com.example.unityport.core

import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

/**
 * Implementación pura en Kotlin de zipalign (equivalente a `zipalign -P 16 -f 4`).
 * Alarga el campo "extra" de la cabecera local para que los datos sin comprimir queden
 * alineados: 4 bytes en general (resources.arsc, etc.) y 16384 bytes (16 KiB) en los .so,
 * que es lo que Android necesita para cargarlos directamente del APK.
 *
 * No depende del binario nativo libzipalign.so: Android no extrae de jniLibs/ los
 * ejecutables ELF estáticos (ET_EXEC).
 *
 * Basado en la idea de https://github.com/iyxan23/zipalign-java (licencia MIT).
 */
object ZipAligner {

    private const val EOCD_SIG = 0x06054b50
    private const val CD_SIG = 0x02014b50
    private const val MAX_EOCD_LOOKUP = 0xFFFF + 22

    /**
     * Alinea un APK a 4 bytes (general) y 16384 bytes (.so sin comprimir).
     */
    fun align(input: File, output: File, alignment: Int = 4, soFileAlignment: Int = 16384) {
        RandomAccessFile(input, "r").use { raf ->
            BufferedOutputStream(output.outputStream(), 1 shl 16).use { out ->
                alignZip(raf, out, alignment, soFileAlignment)
            }
        }
    }

    private class CdEntry(
        val cdPos: Long,
        val fileOffset: Long,
        val method: Int,
        val nameLen: Int,
        val name: String
    )

    private class Alignment(
        val alignAmount: Int,
        val extraLenPos: Long,     // offset del campo "extra length" en la cabecera local
        val newExtraLen: Int,
        val nameAndExtraLen: Int   // nombre + campo extra original en la cabecera local
    )

    private class OffsetPatch(val pos: Long, val newOffset: Long)

    private fun u16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun i32(b: ByteArray, off: Int): Int =
        u16(b, off) or (u16(b, off + 2) shl 16)

    private fun u32(b: ByteArray, off: Int): Long = i32(b, off).toLong() and 0xFFFFFFFFL

    private fun alignZip(raf: RandomAccessFile, out: OutputStream, alignment: Int, soFileAlignment: Int) {
        val fileLength = raf.length()
        if (fileLength < 22) throw IllegalArgumentException("El APK está vacío o dañado")

        // 1. Buscar el registro EOCD (firma PK\x05\x06) al final del archivo.
        val readAmount = minOf(fileLength, MAX_EOCD_LOOKUP.toLong()).toInt()
        val start = fileLength - readAmount
        val buf = ByteArray(readAmount)
        raf.seek(start)
        raf.readFully(buf)
        var eocd = -1L
        for (i in readAmount - 22 downTo 0) {
            if (i32(buf, i) != EOCD_SIG) continue
            val commentLen = u16(buf, i + 20)
            if (i + 22 + commentLen == readAmount) { eocd = start + i; break }
            if (eocd < 0 && i + 22 + commentLen < readAmount) eocd = start + i
        }
        if (eocd < 0) throw IllegalArgumentException("No se encontró el final del ZIP (EOCD)")

        raf.seek(eocd + 10)
        val eocdRest = ByteArray(10)
        raf.readFully(eocdRest)
        val cdSize = u32(eocdRest, 2)
        val cdOffset = u32(eocdRest, 6)
        if (cdOffset == 0xFFFFFFFFL || cdSize == 0xFFFFFFFFL) {
            throw IllegalArgumentException("APK demasiado grande (ZIP64 no soportado)")
        }
        if (cdOffset + cdSize > eocd) throw IllegalArgumentException("Directorio central del ZIP inválido")

        // 2. Leer las entradas del directorio central.
        val entries = ArrayList<CdEntry>()
        val cdEnd = cdOffset + cdSize
        raf.seek(cdOffset)
        val head = ByteArray(46)
        while (raf.filePointer + 46 <= cdEnd) {
            val cdPos = raf.filePointer
            raf.readFully(head)
            if (i32(head, 0) != CD_SIG) {
                throw IllegalArgumentException("Entrada de directorio central inválida en $cdPos")
            }
            val method = u16(head, 10)
            val nameLen = u16(head, 28)
            val extraLen = u16(head, 30)
            val commentLen = u16(head, 32)
            val fileOffset = u32(head, 42)
            val nameBytes = ByteArray(nameLen)
            raf.readFully(nameBytes)
            entries.add(CdEntry(cdPos, fileOffset, method, nameLen, String(nameBytes, StandardCharsets.UTF_8)))
            raf.seek(cdPos + 46L + nameLen + extraLen + commentLen)
        }

        // 3. Calcular los rellenos en orden de offset local (así el desplazamiento acumulado es válido).
        val alignments = ArrayList<Alignment>()
        val patches = ArrayList<OffsetPatch>()
        var shift = 0L
        for (e in entries.sortedBy { it.fileOffset }) {
            if (shift != 0L) patches.add(OffsetPatch(e.cdPos + 42, e.fileOffset + shift))
            if (e.method != 0) continue // solo datos sin comprimir necesitan alinearse
            val lensPos = e.fileOffset + 26
            if (lensPos + 4 > fileLength) throw IllegalArgumentException("Cabecera local inválida en ${e.name}")
            raf.seek(lensPos)
            val lens = ByteArray(4)
            raf.readFully(lens)
            val localNameLen = u16(lens, 0)
            val localExtraLen = u16(lens, 2)
            val dataPos = e.fileOffset + 30L + localNameLen + localExtraLen + shift
            val align = if (soFileAlignment > 0 && e.name.endsWith(".so")) soFileAlignment else alignment
            val wrong = (dataPos % align).toInt()
            val add = if (wrong == 0) 0 else align - wrong
            if (add != 0) {
                val newExtraLen = localExtraLen + add
                if (newExtraLen > 0xFFFF) throw IllegalArgumentException("Campo extra demasiado grande en ${e.name}")
                alignments.add(Alignment(add, e.fileOffset + 28, newExtraLen, localNameLen + localExtraLen))
                shift += add
            }
        }

        // 4. Copiar el archivo aplicando los cambios en orden de posición.
        alignments.sortBy { it.extraLenPos }
        patches.sortBy { it.pos }
        raf.seek(0)
        for (a in alignments) {
            check(a.extraLenPos >= raf.filePointer) { "Alineaciones fuera de orden en ${a.extraLenPos}" }
            passBytes(raf, out, a.extraLenPos - raf.filePointer)
            out.write(a.newExtraLen and 0xFF)
            out.write((a.newExtraLen ushr 8) and 0xFF)
            raf.readFully(ByteArray(2)) // longitud extra original en la cabecera local
            passBytes(raf, out, a.nameAndExtraLen.toLong())
            out.write(ByteArray(a.alignAmount)) // relleno: campo extra más largo
        }
        for (p in patches) {
            check(p.pos >= raf.filePointer) { "Offsets del directorio central fuera de orden en ${p.pos}" }
            passBytes(raf, out, p.pos - raf.filePointer)
            val v = p.newOffset
            out.write((v and 0xFF).toInt())
            out.write(((v ushr 8) and 0xFF).toInt())
            out.write(((v ushr 16) and 0xFF).toInt())
            out.write(((v ushr 24) and 0xFF).toInt())
            raf.readFully(ByteArray(4))
        }
        // EOCD: actualizar el offset del directorio central.
        passBytes(raf, out, eocd + 16 - raf.filePointer)
        val newCdOffset = cdOffset + shift
        out.write((newCdOffset and 0xFF).toInt())
        out.write(((newCdOffset ushr 8) and 0xFF).toInt())
        out.write(((newCdOffset ushr 16) and 0xFF).toInt())
        out.write(((newCdOffset ushr 24) and 0xFF).toInt())
        raf.readFully(ByteArray(4))
        passBytes(raf, out, fileLength - raf.filePointer)
        out.flush()
    }

    private fun passBytes(raf: RandomAccessFile, out: OutputStream, len: Long) {
        if (len <= 0) return
        val buffer = ByteArray(1 shl 16)
        var remaining = len
        while (remaining > 0) {
            val n = minOf(remaining, buffer.size.toLong()).toInt()
            raf.readFully(buffer, 0, n)
            out.write(buffer, 0, n)
            remaining -= n
        }
    }
}
