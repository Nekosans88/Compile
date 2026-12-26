package com.example.unityport.core

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.util.zip.ZipFile

object Tools {
    private const val TAG = "UnityPortTools"

    /** Directorio donde Android pone las librerías nativas (después de extraer de jniLibs/). */
    fun dir(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir)

    /** Verifica que libzipalign.so esté en nativeLibraryDir (donde Android lo extrae de jniLibs/ al instalar).
     *  Android extrae los .so de jniLibs/ a nativeLibraryDir durante la instalación si
     *  extractNativeLibs="true" y useLegacyPackaging=true. No se necesita System.loadLibrary
     *  porque el binario no es una librería JNI.
     */
    fun forceZipalignExtraction(ctx: Context): Boolean {
        val f = File(dir(ctx), "libzipalign.so")
        val exists = f.exists()
        Log.d(TAG, "forceZipalignExtraction: libzipalign.so in nativeLibraryDir=$exists path=${f.path}")
        if (exists) {
            Log.d(TAG, "  size=${f.length()} canExecute=${f.canExecute()} canRead=${f.canRead()}")
        } else {
            Log.w(TAG, "  NOT found in nativeLibraryDir. Android may not have extracted it during install.")
            Log.w(TAG, "  nativeLibraryDir=${dir(ctx).path}")
            dir(ctx).listFiles()?.forEach { Log.w(TAG, "  found: ${it.name}") }
        }
        return exists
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
        if (f.exists()) {
            Log.d(TAG, "binaryPath($lib): found in nativeLibraryDir at ${f.path}")
            return f.path
        }
        Log.w(TAG, "binaryPath($lib): NOT found in nativeLibraryDir, falling back to filesDir")
        return extractLib(ctx, lib).path
    }

    /** Devuelve información de diagnóstico sobre el estado del binario. */
    fun diagnosticInfo(ctx: Context, lib: String): String {
        val f = File(dir(ctx), lib)
        val sb = StringBuilder()
        sb.append("nativeLibraryDir=${dir(ctx).path}\n")
        sb.append("$lib exists=${f.exists()}\n")
        if (f.exists()) {
            sb.append("  size=${f.length()} canExecute=${f.canExecute()} canRead=${f.canRead()}\n")
        }
        sb.append("nativeLibraryDir contents:\n")
        dir(ctx).listFiles()?.forEach { sb.append("  ${it.name} (${it.length()} bytes)\n") }
        sb.append("Abi.primary=${Abi.primary}\n")
        sb.append("sourceDir=${ctx.applicationInfo.sourceDir}\n")
        return sb.toString()
    }

    /** True si el binario existe en nativeLibraryDir y el sistema puede lanzarlo. */
    fun runnable(ctx: Context, lib: String, vararg args: String): Boolean {
        val f = File(dir(ctx), lib)
        if (!f.exists()) {
            Log.w(TAG, "runnable($lib): NOT found in nativeLibraryDir at ${f.path}")
            return false
        }
        return try {
            val p = ProcessBuilder(listOf(f.path) + args).redirectErrorStream(true).start()
            val output = p.inputStream.readBytes()
            val exitCode = p.waitFor()
            Log.d(TAG, "runnable($lib): executed from nativeLibraryDir, exitCode=$exitCode, output=${output.toString(Charsets.UTF_8).take(200)}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "runnable($lib): failed to execute from nativeLibraryDir: ${e.message}", e)
            false
        }
    }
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