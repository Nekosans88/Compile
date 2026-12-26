package com.example.unityport.core

import android.content.Context
import android.os.Build
import java.io.File
import java.util.zip.ZipFile

object Tools {
    /** Directorio donde Android pone las librerías nativas (después de extraer de jniLibs/). */
    fun dir(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir)

    /** Forzar extracción de libzipalign.so a nativeLibraryDir al iniciar la app.
     *  En Android 10+ SELinux bloquea ejecutar desde filesDir, así que forzamos
     *  que Android extraiga la librería de jniLibs/ a nativeLibraryDir con permisos +x.
     */
    fun forceZipalignExtraction(ctx: Context): Boolean {
        try {
            // Cargar la librería fuerza a Android a extraerla de jniLibs/ a nativeLibraryDir con +x permissions
            java.lang.System.loadLibrary("zipalign")
            return true
        } catch (e: UnsatisfiedLinkError) {
            // La librería no está empaquetada como native library; usar fallback
            return false
        }
    }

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

    /** Devuelve la ruta al binario, priorizando nativeLibraryDir (donde Android extrae de jniLibs/). */
    fun binaryPath(ctx: Context, lib: String): String {
        val f = File(dir(ctx), lib)
        if (f.exists()) return f.path
        // Intentar extraer desde el APK como fallback
        return extractLib(ctx, lib).path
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

/** ABI preferida del teléfono entre las soportadas por la app. */
object Abi {
    val primary: String = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "armeabi-v7a" } ?: "arm64-v8a"
    val is64: Boolean get() = primary == "arm64-v8a"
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