package com.example.unityport.core

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/** Plantilla del motor GameMaker 8: APK de gm8runner (libgm8runner.so + libSDL3.so + SDLActivity). */
data class Gm8Template(val file: File, val abis: Set<String>)

/**
 * Motor GameMaker 8.0 / 8.1 / 8.2 = APK de gm8runner (MIT, https://github.com/Player124413/gm8runner).
 * Orígenes: archivo importado -> APK base descargado -> app gm8runner instalada.
 * La app descarga el motor automáticamente la primera vez que se necesita.
 */
object Gm8TemplateStore {
    const val ENGINE_PKG = "dev.gm8runner"
    const val OWN_URL = "https://github.com/Player124413/gm8runner"
    const val DOWNLOAD_URL = "$OWN_URL/releases/download/android-native-latest/app-debug.apk"
    private const val PREFS = "templates"
    private const val IMPORTED = "gm8runner.apk"
    private const val BASE = "gm8runner-base.apk"

    fun dir(ctx: Context) = File(ctx.filesDir, "gm8_templates").apply { mkdirs() }
    fun imported(ctx: Context) = File(dir(ctx), IMPORTED)
    fun base(ctx: Context) = File(dir(ctx), BASE)
    fun list(ctx: Context): List<String> =
        dir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".apk") }?.map { it.name }?.sorted().orEmpty()

    /** ¿Es el APK de gm8runner para Android con librerías nativas? */
    fun inspect(apk: File): Gm8Template? = try {
        ZipFile(apk).use { z ->
            val abis = HashSet<String>()
            var sdl = false
            var dex = false
            for (e in z.entries().asSequence()) {
                if (e.isDirectory) continue
                Regex("^lib/([^/]+)/libgm8runner\\.so$").find(e.name)?.let { abis += it.groupValues[1] }
                if (Regex("^lib/[^/]+/libSDL3\\.so$").matches(e.name)) sdl = true
                if (Regex("^classes\\d*\\.dex$").matches(e.name)) dex = true
            }
            val ok = z.getEntry("AndroidManifest.xml") != null && z.getEntry("resources.arsc") != null &&
                dex && sdl && abis.isNotEmpty() && NativeAbis.target(abis) != null
            if (ok) Gm8Template(apk, abis) else null
        }
    } catch (e: Exception) { null }

    fun validate(f: File): Boolean = inspect(f) != null

    fun findEngine(ctx: Context): File? {
        imported(ctx).takeIf { it.exists() && it.length() > 0 && validate(it) }?.let { return it }
        base(ctx).takeIf { it.exists() && it.length() > 0 && validate(it) }?.let { return it }
        return try {
            val ai = ctx.packageManager.getApplicationInfo(ENGINE_PKG, 0)
            File(ai.sourceDir).takeIf { it.exists() && validate(it) }
        } catch (e: Exception) { null }
    }

    fun describeEngine(ctx: Context): String = when {
        imported(ctx).let { it.exists() && validate(it) } -> "importado"
        base(ctx).let { it.exists() && validate(it) } -> "guardado (descargado)"
        findEngine(ctx) != null -> "app instalada ($ENGINE_PKG)"
        else -> "no descargado"
    }

    private fun save(ctx: Context, tmp: File, name: String): File {
        val out = File(dir(ctx), name)
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
        return out
    }

    /** Importación manual: el usuario elige un APK de gm8runner. */
    fun importFromUri(ctx: Context, uri: Uri): Gm8Template {
        val tmp = File(ctx.cacheDir, "gm8_template.apk")
        ctx.contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            ?: error("No se puede leer el APK elegido")
        try {
            val t = inspect(tmp)
                ?: error("El APK no es una plantilla de GameMaker 8 compatible (faltan libgm8runner.so o libSDL3.so).")
            return t.copy(file = save(ctx, tmp, IMPORTED))
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** Descarga el APK base de gm8runner desde su release. */
    fun download(ctx: Context, progress: (Int, String) -> Unit): Gm8Template {
        val tmp = File(ctx.cacheDir, "gm8_base.apk.part")
        return try {
            val c = URL(DOWNLOAD_URL).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 60000; c.instanceFollowRedirects = true
            if (c.responseCode !in 200..299) error("No se pudo descargar el motor GameMaker 8 (HTTP ${c.responseCode}).")
            val total = c.contentLengthLong
            var done = 0L
            c.inputStream.use { i -> tmp.outputStream().use { o ->
                val buf = ByteArray(1 shl 16)
                var n: Int
                while (i.read(buf).also { n = it } > 0) {
                    o.write(buf, 0, n); done += n
                    if (total > 0) progress(5 + (done * 4 / total).toInt().coerceAtMost(4), "Descargando motor GameMaker 8: ${done / 1048576} MB")
                }
            } }
            val t = inspect(tmp) ?: error("El motor GameMaker 8 descargado no es un APK válido para este teléfono.")
            t.copy(file = save(ctx, tmp, BASE))
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /**
     * Garantiza el motor: usa el APK importado/guardado, o la app gm8runner instalada,
     * o lo descarga automáticamente si el usuario lo permite.
     */
    fun ensure(ctx: Context, progress: (Int, String) -> Unit): Gm8Template {
        findEngine(ctx)?.let { f -> inspect(f)?.let { return it } }
        val p = ctx.getSharedPreferences(PREFS, 0)
        if (p.getBoolean("gm8_remote", true)) {
            progress(5, "Descargando el motor GameMaker 8 (gm8runner)")
            runCatching { return download(ctx, progress) }
                .onFailure { err ->
                    error("No hay motor para GameMaker 8. No se pudo descargar gm8runner (${err.message}). " +
                        "Comprueba tu conexión a internet, instala la app gm8runner (${ENGINE_PKG}) " +
                        "o importa su APK en Plantillas → GameMaker 8.")
                }
        }
        error("No hay motor para GameMaker 8. Instala la app gm8runner (${ENGINE_PKG}) o importa su APK en Plantillas → GameMaker 8.")
    }
}
