package com.example.unityport.core

import android.content.Context
import android.os.Build
import java.io.File

object Abi {
    /** ABI preferida del teléfono entre las soportadas por la app. */
    val primary: String = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "armeabi-v7a" } ?: "arm64-v8a"
    val is64: Boolean get() = primary == "arm64-v8a"
}

object Tools {
    fun dir(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir)

    /** True si el binario existe y el sistema puede lanzarlo (no importa su código de salida). */
    fun runnable(ctx: Context, lib: String, vararg args: String): Boolean = try {
        val f = File(dir(ctx), lib)
        if (!f.exists()) false else {
            val p = ProcessBuilder(listOf(f.path) + args).redirectErrorStream(true).start()
            p.inputStream.readBytes(); p.waitFor(); true
        }
    } catch (e: Exception) { false }
}
