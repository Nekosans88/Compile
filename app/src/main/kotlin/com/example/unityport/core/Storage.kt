package com.example.unityport.core

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import java.io.IOException

/** Comprobaciones de espacio libre antes de crear el APK. */
object Storage {
    private const val MB = 1024L * 1024L

    /** Tamaño del archivo elegido (ZIP o APK); null si es una carpeta o no se puede saber. */
    fun sourceSize(ctx: Context, uri: Uri): Long? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val i = c.getColumnIndex(OpenableColumns.SIZE)
            if (i < 0 || c.isNull(i)) null else c.getLong(i).takeIf { it > 0 }
        }
    }.getOrNull()

    fun freeBytes(ctx: Context): Long = runCatching {
        StatFs(ctx.filesDir.path).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    /** El APK se arma en el almacenamiento interno: copia, sin firmar, alineado y firmado. */
    fun spaceMessage(ctx: Context, uri: Uri): String? {
        val src = sourceSize(ctx, uri)
        val needed = if (src != null) src * 3 + 64 * MB else 128 * MB
        val free = freeBytes(ctx)
        return if (free < needed)
            "No hay espacio suficiente: se necesitan unos ${fmt(needed)} y quedan ${fmt(free)}. Libera espacio e inténtalo otra vez." else null
    }

    fun requireSpaceFor(ctx: Context, uri: Uri) {
        spaceMessage(ctx, uri)?.let { error(it) }
    }

    /** True si el error es por falta de espacio (ENOSPC), aunque venga envuelto en otra excepción. */
    fun isNoSpace(t: Throwable): Boolean = generateSequence(t) { it.cause }.any { e ->
        e is IOException && (e.message?.contains("ENOSPC") == true || e.message?.contains("No space left", true) == true)
    }

    fun fmt(bytes: Long): String = when {
        bytes >= 1024L * MB -> "%.1f GB".format(bytes / (1024.0 * MB))
        bytes >= MB -> "%.0f MB".format(bytes / MB.toDouble())
        else -> "%.0f KB".format(bytes / 1024.0)
    }
}
