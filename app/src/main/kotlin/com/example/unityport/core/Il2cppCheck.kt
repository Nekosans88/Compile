package com.example.unityport.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

object Il2cppCheck {
    private const val MAGIC = 0xFAB11BAF.toInt()

    /** global-metadata.dat: magic 0xFAB11BAF (LE) + versión int32. Devuelve null si no es válido. */
    fun metadataVersion(head: ByteArray): Int? {
        if (head.size < 8) return null
        val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        return if (b.getInt(0) == MAGIC) b.getInt(4) else null
    }
}
