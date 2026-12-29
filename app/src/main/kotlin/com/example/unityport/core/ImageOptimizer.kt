package com.example.unityport.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Reduce imágenes sueltas (PNG/JPEG) según la calidad gráfica elegida. */
object ImageOptimizer {
    /** Tamaño máximo de una imagen que se carga en memoria para reducirla. */
    const val MAX_BYTES = 16 * 1024 * 1024

    fun isImage(rel: String): Boolean {
        val ext = rel.substringAfterLast('.', "").lowercase()
        return ext == "png" || ext == "jpg" || ext == "jpeg"
    }

    /** Devuelve la imagen reducida cuando conviene; si algo falla o no mejora, devuelve el original. */
    fun optimize(data: ByteArray, rel: String, quality: Quality): ByteArray {
        val ext = rel.substringAfterLast('.', "").lowercase()
        if ((ext != "png" && ext != "jpg" && ext != "jpeg") || data.isEmpty() || data.size > MAX_BYTES) return data
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return data
            val tooBig = max(w, h) > quality.maxTexSize
            val recompressJpeg = ext != "png" && quality.jpegQuality < 100
            if (!tooBig && !recompressJpeg) return data

            var sample = 1
            while (max(w, h) / (sample * 2) >= quality.maxTexSize) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeByteArray(data, 0, data.size, opts) ?: return data
            val scale = min(1f, quality.maxTexSize.toFloat() / max(decoded.width, decoded.height))
            val scaled = if (scale < 0.999f) Bitmap.createScaledBitmap(
                decoded,
                max(1, (decoded.width * scale).roundToInt()),
                max(1, (decoded.height * scale).roundToInt()),
                true
            ) else decoded
            val out = ByteArrayOutputStream()
            val fmt = if (ext == "png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val ok = scaled.compress(fmt, quality.jpegQuality.coerceIn(40, 100), out)
            if (scaled !== decoded) decoded.recycle()
            scaled.recycle()
            val bytes = out.toByteArray()
            if (ok && bytes.isNotEmpty() && bytes.size < data.size) bytes else data
        } catch (e: Throwable) {
            data
        }
    }
}
