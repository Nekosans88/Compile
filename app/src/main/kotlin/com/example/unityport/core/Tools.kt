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

/** Deja en el APK creado solo las librerías nativas de la arquitectura que usa este teléfono. */
object NativeAbis {
    private val LIB = Regex("^lib/([^/]+)/")
    fun of(path: String): String? = LIB.find(path)?.groupValues?.get(1)

    /** ABI a conservar; null si el APK no trae una compatible y se dejan todas. */
    fun target(abis: Set<String>): String? = when {
        Abi.primary in abis -> Abi.primary
        Abi.primary == "arm64-v8a" && "armeabi-v7a" in abis -> "armeabi-v7a"
        else -> null
    }

    fun keep(path: String, target: String?): Boolean {
        val abi = of(path) ?: return true
        return target == null || abi == target
    }
}
