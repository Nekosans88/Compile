package com.example.unityport.core

import android.content.Context
import android.os.Build
import java.io.File
import java.util.zip.ZipFile

object Abi {
    /** ABI preferida del teléfono entre las soportadas por la app. */
    val primary: String = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "armeabi-v7a" } ?: "arm64-v8a"
    val is64: Boolean get() = primary == "arm64-v8a"
}

object Tools {
    fun dir(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir)

    /** Extrae el binario desde el APK (jniLibs/) a filesDir y lo hace ejecutable. */
    fun extractLib(ctx: Context, lib: String): File {
        val target = File(ctx.filesDir, lib)
        if (target.exists() && target.length() > 0) return target
        val abi = Abi.primary
        val entry = "lib/$abi/$lib"
        val apkPath = ctx.applicationInfo.sourceDir
        ZipFile(apkPath).use { z ->
            val e = z.getEntry(entry) ?: throw IllegalStateException("Binario $lib no encontrado en APK para $abi")
            z.getInputStream(e).use { src ->
                target.outputStream().use { dst -> src.copyTo(dst) }
            }
        }
        target.setExecutable(true)
        target.setReadable(true)
        return target
    }

    /** Devuelve la ruta al binario, extrayéndolo del APK si no está en nativeLibraryDir. */
    fun binaryPath(ctx: Context, lib: String): String {
        val f = File(dir(ctx), lib)
        return if (f.exists()) f.path else extractLib(ctx, lib).path
    }

    /** True si el binario existe y el sistema puede lanzarlo (no importa su código de salida). */
    fun runnable(ctx: Context, lib: String, vararg args: String): Boolean = try {
        val f = File(dir(ctx), lib)
        if (f.exists()) {
            val p = ProcessBuilder(listOf(f.path) + args).redirectErrorStream(true).start()
            p.inputStream.readBytes(); p.waitFor(); true
        } else {
            // Intentar extraer desde el APK (jniLibs/)
            val extracted = extractLib(ctx, lib)
            val p = ProcessBuilder(listOf(extracted.path) + args).redirectErrorStream(true).start()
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
