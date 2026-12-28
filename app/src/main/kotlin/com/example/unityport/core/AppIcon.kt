package com.example.unityport.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream

/** Icono de la app: la imagen elegida, recortada cuadrada y convertida a PNG de 192 px. */
object AppIcon {
    private const val SIZE = 192

    fun load(ctx: Context, iconUri: String?): ByteArray? = try {
        val src = iconUri?.let { u -> ctx.contentResolver.openInputStream(Uri.parse(u))?.use { BitmapFactory.decodeStream(it) } }
        if (src == null) null else {
            val side = minOf(src.width, src.height)
            val sq = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
            val icon = Bitmap.createScaledBitmap(sq, SIZE, SIZE, true)
            ByteArrayOutputStream().also { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
    } catch (e: Exception) { null }
}
