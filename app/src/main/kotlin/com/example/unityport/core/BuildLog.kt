package com.example.unityport.core

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Registro de texto de cada build en filesDir/logs/build_<id>.txt; se puede compartir. */
object BuildLog {
    private fun dir(ctx: Context) = File(ctx.filesDir, "logs").apply { mkdirs() }

    fun file(ctx: Context, id: String) =
        File(dir(ctx), "build_${id.replace(Regex("[^A-Za-z0-9_-]"), "_")}.txt")

    fun stamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    fun exists(ctx: Context, id: String): Boolean = file(ctx, id).exists()

    @Synchronized
    fun start(ctx: Context, id: String, header: String) {
        runCatching { file(ctx, id).writeText(header.trimEnd() + "\n") }
    }

    @Synchronized
    fun append(ctx: Context, id: String, line: String) {
        runCatching { file(ctx, id).appendText("[${stamp()}] $line\n") }
    }

    fun read(ctx: Context, id: String): String = runCatching { file(ctx, id).readText() }.getOrDefault("")

    /** Copia el registro a cacheDir/share con un nombre legible para compartirlo con otras apps. */
    fun export(ctx: Context, id: String, name: String): File? = runCatching {
        val src = file(ctx, id)
        val outDir = File(ctx.cacheDir, "share").apply { mkdirs() }
        val safe = name.replace(Regex("[^A-Za-z0-9À-ÿ _-]"), "_").trim().ifEmpty { "build" }.take(40)
        val dst = File(outDir, "registro_${safe}_${id.take(8)}.txt")
        if (src.exists()) src.copyTo(dst, overwrite = true) else dst.writeText("(sin registro)\n")
        dst
    }.getOrNull()
}
