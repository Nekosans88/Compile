package com.example.unityport.core

import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.io.RandomAccessFile

/**
 * Implementación pura en Kotlin del algoritmo zipalign.
 * Alinea los datos sin comprimir de un archivo ZIP/APK a los límites especificados.
 * Elimina la dependencia del binario nativo libzipalign.so, que Android no extrae
 * de jniLibs/ por ser un ejecutable ELF estático (ET_EXEC) y no una librería compartida.
 *
 * Basado en: https://github.com/iyxan23/zipalign-java (licencia MIT)
 */
object ZipAligner {

    private const val MAX_EOCD_LOOKUP = 0xffff + 22

    /**
     * Alinea un APK a 4 bytes (general) y 16384 bytes (.so), equivalente a
     * `zipalign -p -f 4 input output`.
     */
    fun align(input: File, output: File, alignment: Int = 4, soFileAlignment: Int = 16384) {
        val raf = RandomAccessFile(input, "r")
        try {
            output.outputStream().use { out ->
                alignZip(raf, out, alignment, soFileAlignment)
            }
        } finally {
            raf.close()
        }
    }

    private fun alignZip(file: RandomAccessFile, out: OutputStream, alignment: Int, soFileAlignment: Int) {
        val fileLength = file.length()

        // Find EOCD
        val seekStart: Long
        val readAmount: Int
        if (fileLength > MAX_EOCD_LOOKUP) {
            seekStart = fileLength - MAX_EOCD_LOOKUP
            readAmount = MAX_EOCD_LOOKUP
        } else {
            seekStart = 0
            readAmount = fileLength.toInt()
        }

        val eocdBuf = ByteArray(readAmount)
        file.seek(file.length() - readAmount)
        file.readFully(eocdBuf)

        var eocdPosition = -1L
        for (i in readAmount - 4 downTo 0) {
            if ((eocdBuf[i].toInt() and 0xFF) == 0x50 &&
                (eocdBuf[i + 1].toInt() and 0xFF) == 0x4B &&
                (eocdBuf[i + 2].toInt() and 0xFF) == 0x05 &&
                (eocdBuf[i + 3].toInt() and 0xFF) == 0x06
            ) {
                eocdPosition = file.length() - readAmount + i - 4
                break
            }
        }
        if (eocdPosition == -1L) throw IllegalArgumentException("No EOCD found")

        file.seek(eocdPosition + 10)
        val buf = ByteArray(10)
        file.read(buf)
        val eocdBuffer = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        val totalEntries = eocdBuffer.short.toInt() and 0xFFFF
        val centralDirSize = eocdBuffer.int.toLong() and 0xFFFFFFFFL
        val centralDirOffset = eocdBuffer.int.toLong() and 0xFFFFFFFFL

        val neededAlignments = mutableListOf<Alignment>()
        val shifts = mutableListOf<FileOffsetShift>()
        var shiftAmount = 0

        file.seek(centralDirOffset)
        val entry = ByteArray(46)

        for (ei in 0 until totalEntries) {
            val entryStart = file.filePointer
            file.read(entry)
            val entryBuffer = ByteBuffer.wrap(entry).order(ByteOrder.LITTLE_ENDIAN)

            if (entryBuffer.int != 0x02014b50) {
                throw IllegalArgumentException("Bad central dir entry at $entryStart")
            }

            val fileNameLen = entryBuffer.getShort(28).toInt() and 0xFFFF
            val extraFieldLen = entryBuffer.getShort(30).toInt() and 0xFFFF
            val commentLen = entryBuffer.getShort(32).toInt() and 0xFFFF
            var fileOffset = entryBuffer.getInt(42).toLong() and 0xFFFFFFFFL

            if (shiftAmount != 0) {
                shifts.add(FileOffsetShift(entryStart + 42, fileOffset + shiftAmount))
            }

            var soAligned = false

            // Check if .so file
            if (soFileAlignment != 0 && fileNameLen > 0) {
                val filenameBytes = ByteArray(fileNameLen)
                file.read(filenameBytes)
                val filename = String(filenameBytes, StandardCharsets.UTF_8)
                if (filename.endsWith(".so")) {
                    file.seek(fileOffset + 26)
                    val lengths = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                    file.read(lengths.array())
                    val lBuf = UnsignedBuffer(lengths)
                    val fnLen = lBuf.getUShort()
                    val efLen = lBuf.getUShort()

                    val dataPos = fileOffset + 30 + fnLen + efLen + shiftAmount
                    val wrongOffset = (dataPos % soFileAlignment).toInt()
                    val alignAmount = if (wrongOffset == 0) 0 else (soFileAlignment - wrongOffset)
                    shiftAmount += alignAmount
                    if (alignAmount != 0) {
                        neededAlignments.add(Alignment(
                            alignAmount,
                            fileOffset + 28,
                            (extraFieldLen + alignAmount).toShort(),
                            fnLen + efLen
                        ))
                    }
                    soAligned = true
                }
            }

            // If uncompressed and not so-aligned, align to general alignment
            val compressionMethod = entryBuffer.getShort(10).toInt() and 0xFFFF
            if (compressionMethod == 0 && !soAligned) {
                file.seek(fileOffset + 26)
                val lengths = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                file.read(lengths.array())
                val lBuf = UnsignedBuffer(lengths)
                val fnLen = lBuf.getUShort()
                val efLen = lBuf.getUShort()

                val dataPos = fileOffset + 30 + fnLen + efLen + shiftAmount
                val wrongOffset = (dataPos % alignment).toInt()
                val alignAmount = if (wrongOffset == 0) 0 else (alignment - wrongOffset)
                shiftAmount += alignAmount
                if (alignAmount != 0) {
                    neededAlignments.add(Alignment(
                        alignAmount,
                        fileOffset + 28,
                        (efLen + alignAmount).toShort(),
                        fnLen + efLen
                    ))
                }
            }

            file.seek(entryStart + 46 + fileNameLen + extraFieldLen + commentLen)
        }

        // Stream the aligned zip
        file.seek(0)
        if (neededAlignments.isEmpty()) {
            val buffer = ByteArray(8192)
            var len: Int
            while (file.read(buffer).also { len = it } != -1) {
                out.write(buffer, 0, len)
            }
            return
        }

        for (al in neededAlignments) {
            if (al.extraFieldLenOffset != 0L) {
                passBytes(file, out, al.extraFieldLenOffset - file.filePointer)
            }
            out.write(al.extraFieldLenValue.toInt() and 0xFF)
            out.write((al.extraFieldLenValue.toInt() ushr 8) and 0xFF)
            file.readShort() // mirror

            passBytes(file, out, al.extraFieldExtensionOffset.toLong())
            val padding = ByteArray(al.alignAmount)
            out.write(padding)
            out.flush()
        }

        // Fix file offsets in central directory
        for (shift in shifts) {
            passBytes(file, out, shift.eocdhPosition - file.filePointer)
            val shifted = shift.shiftedFileOffset
            out.write((shifted and 0xFF).toInt())
            out.write(((shifted ushr 8) and 0xFF).toInt())
            out.write(((shifted ushr 16) and 0xFF).toInt())
            out.write(((shifted ushr 24) and 0xFF).toInt())
            file.readInt() // mirror
        }

        // Fix central directory offset in EOCD
        passBytes(file, out, eocdPosition + 0x10 - file.filePointer)
        val shiftedCDOffset = centralDirOffset + shiftAmount
        out.write((shiftedCDOffset and 0xFF).toInt())
        out.write(((shiftedCDOffset ushr 8) and 0xFF).toInt())
        out.write(((shiftedCDOffset ushr 16) and 0xFF).toInt())
        out.write(((shiftedCDOffset ushr 24) and 0xFF).toInt())
        file.readInt() // mirror

        // Write remaining
        passBytes(file, out, file.length() - file.filePointer)
    }

    private fun passBytes(raf: RandomAccessFile, out: OutputStream, len: Long) {
        if (len <= 0) return
        val buffer = ByteArray(8192)
        var remaining = len
        while (remaining > 0) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            raf.read(buffer, 0, toRead)
            out.write(buffer, 0, toRead)
            remaining -= toRead
        }
    }

    private data class Alignment(
        val alignAmount: Int,
        val extraFieldLenOffset: Long,
        val extraFieldLenValue: Short,
        val extraFieldExtensionOffset: Int
    )

    private data class FileOffsetShift(
        val eocdhPosition: Long,
        val shiftedFileOffset: Long
    )

    private class UnsignedBuffer(private val bb: ByteBuffer) {
        fun getUShort(): Int = bb.short.toInt() and 0xFFFF
        fun getUInt(): Long = bb.int.toLong() and 0xFFFFFFFFL
    }
}
