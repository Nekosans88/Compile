package com.example.unityport.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Mejora las texturas sueltas (PNG, JPEG, WebP) según la calidad gráfica elegida.
 * - Si [allowResize] es true, reduce al lado máximo de la calidad (Unity y web).
 * - Si es false, conserva el tamaño exacto (motores que dependen de píxeles: RPG Maker, WOLF, GameMaker, Ren'Py).
 * - Reduce en pasos de 2x para suavizar bordes y evitar escalones.
 * - Recomprime JPEG/WebP con la calidad pedida y nunca devuelve un archivo más grande que el original.
 */
object ImageOptimizer {
    /** Tamaño máximo de una imagen que se carga en memoria para mejorarla. */
    const val MAX_BYTES = 16 * 1024 * 1024

    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp")

    fun isImage(rel: String): Boolean = rel.substringAfterLast('.', "").lowercase() in IMAGE_EXT

    /** Lee la imagen si cabe en [MAX_BYTES]; devuelve null si es muy grande (se copia tal cual). */
    fun readSmall(open: () -> InputStream): ByteArray? {
        val buf = ByteArrayOutputStream()
        val tmp = ByteArray(1 shl 16)
        open().use { ins ->
            while (true) {
                val n = ins.read(tmp)
                if (n < 0) break
                if (buf.size() + n > MAX_BYTES) return null
                buf.write(tmp, 0, n)
            }
        }
        return buf.toByteArray()
    }

    /** Devuelve la imagen mejorada cuando conviene; si algo falla o no mejora, devuelve el original. */
    fun optimize(data: ByteArray, rel: String, quality: Quality, allowResize: Boolean = true): ByteArray {
        val ext = rel.substringAfterLast('.', "").lowercase()
        if (ext !in IMAGE_EXT || data.isEmpty() || data.size > MAX_BYTES) return data
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return data
            val maxSide = max(w, h)
            val resize = allowResize && maxSide > quality.maxTexSize
            val recompress = ext != "png" && quality.jpegQuality < 100
            if (!resize && !recompress) return data

            var sample = 1
            while (maxSide / (sample * 2) >= quality.maxTexSize) sample *= 2
            var bmp = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return data

            if (allowResize) {
                val baseMax = max(bmp.width, bmp.height)
                val targetMax = min(baseMax, quality.maxTexSize)
                if (baseMax > targetMax) {
                    val tw = max(1, (bmp.width * (targetMax.toFloat() / baseMax)).roundToInt())
                    val th = max(1, (bmp.height * (targetMax.toFloat() / baseMax)).roundToInt())
                    // Pasos de 2x: el filtrado bilineal no salta píxeles en reducciones grandes.
                    while (bmp.width / 2 >= tw && bmp.height / 2 >= th) {
                        val next = Bitmap.createScaledBitmap(bmp, bmp.width / 2, bmp.height / 2, true)
                        if (next !== bmp) bmp.recycle()
                        bmp = next
                    }
                    if (bmp.width != tw || bmp.height != th) {
                        val next = Bitmap.createScaledBitmap(bmp, tw, th, true)
                        if (next !== bmp) bmp.recycle()
                        bmp = next
                    }
                }
            }

            val out = ByteArrayOutputStream()
            val fmt = when (ext) {
                "png" -> Bitmap.CompressFormat.PNG
                "webp" -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY
                else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                else -> Bitmap.CompressFormat.JPEG
            }
            val ok = bmp.compress(fmt, quality.jpegQuality.coerceIn(40, 100), out)
            bmp.recycle()
            val bytes = out.toByteArray()
            if (ok && bytes.isNotEmpty() && bytes.size < data.size) bytes else data
        } catch (e: Throwable) {
            data
        }
    }
}
