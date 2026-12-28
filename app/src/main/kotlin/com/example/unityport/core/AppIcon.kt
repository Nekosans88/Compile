package com.example.unityport.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream

/** Icono de la app: la imagen elegida, recortada cuadrada y convertida a PNG de 192 px. */
object AppIcon {
    private const val SIZE = 192

    fun load(ctx: Context, iconUri: String?): ByteArray? {
        return try {
            val parsed = iconUri?.let { Uri.parse(it) } ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(parsed)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxSide / (sample * 2) >= SIZE * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val src = ctx.contentResolver.openInputStream(parsed)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            val side = minOf(src.width, src.height)
            val sq = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
            if (sq !== src) src.recycle()
            val icon = Bitmap.createScaledBitmap(sq, SIZE, SIZE, true)
            if (icon !== sq) sq.recycle()
            ByteArrayOutputStream().also { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().also { icon.recycle() }
        } catch (e: Exception) {
            null
        }
    }
}
