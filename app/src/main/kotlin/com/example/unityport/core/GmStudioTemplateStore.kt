package com.example.unityport.core

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/** Plantilla del motor GameMaker: Studio / GameMaker 2: APK de gmrunner (libmain.so + libSDL2.so). */
data class GmStudioTemplate(val file: File, val abis: Set<String>)

/**
 * Motor GameMaker: Studio 1.4 y GameMaker 2 / 2.3+ (data.win) = APK de gmrunner
 * (GPL-3.0, https://github.com/KliffDesaix/gmrunner).
 * Orígenes: archivo importado -> APK base descargado -> app gmrunner instalada.
 * La app descarga el motor automáticamente la primera vez que se necesita.
 */
object GmStudioTemplateStore {
    const val ENGINE_PKG = "org.gmrunner.app"
    const val OWN_URL = "https://github.com/KliffDesaix/gmrunner"
    const val DOWNLOAD_URL = "$OWN_URL/releases/download/v0.4.0/gmrunner-0.4.0-android.apk"
    private const val PREFS = "templates"
    private const val IMPORTED = "gmrunner.apk"
    private const val BASE = "gmrunner-base.apk"

    fun dir(ctx: Context) = File(ctx.filesDir, "gmstudio_templates").apply { mkdirs() }
    fun imported(ctx: Context) = File(dir(ctx), IMPORTED)
    fun base(ctx: Context) = File(dir(ctx), BASE)
    fun list(ctx: Context): List<String> =
        dir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".apk") }?.map { it.name }?.sorted().orEmpty()

    /** ¿Es el APK de gmrunner para Android con librerías nativas? */
    fun inspect(apk: File): GmStudioTemplate? = try {
        ZipFile(apk).use { z ->
            val abis = HashSet<String>()
            var sdl = false
            var dex = false
            for (e in z.entries().asSequence()) {
                if (e.isDirectory) continue
                Regex("^lib/([^/]+)/libmain\\.so$").find(e.name)?.let { abis += it.groupValues[1] }
                if (Regex("^lib/[^/]+/libSDL2\\.so$").matches(e.name)) sdl = true
                if (Regex("^classes\\d*\\.dex$").matches(e.name)) dex = true
            }
            val ok = z.getEntry("AndroidManifest.xml") != null && z.getEntry("resources.arsc") != null &&
                dex && sdl && abis.isNotEmpty() && NativeAbis.target(abis) != null
            if (ok) GmStudioTemplate(apk, abis) else null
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

    /** Importación manual: el usuario elige un APK de gmrunner. */
    fun importFromUri(ctx: Context, uri: Uri): GmStudioTemplate {
        val tmp = File(ctx.cacheDir, "gmstudio_template.apk")
        ctx.contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            ?: error("No se puede leer el APK elegido")
        try {
            val t = inspect(tmp)
                ?: error("El APK no es una plantilla de GameMaker: Studio compatible (faltan libmain.so o libSDL2.so).")
            return t.copy(file = save(ctx, tmp, IMPORTED))
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** Descarga el APK base de gmrunner desde su release. */
    fun download(ctx: Context, progress: (Int, String) -> Unit): GmStudioTemplate {
        val tmp = File(ctx.cacheDir, "gmstudio_base.apk.part")
        return try {
            val c = URL(DOWNLOAD_URL).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 60000; c.instanceFollowRedirects = true
            if (c.responseCode !in 200..299) error("No se pudo descargar el motor GameMaker: Studio (HTTP ${c.responseCode}).")
            val total = c.contentLengthLong
            var done = 0L
            c.inputStream.use { i -> tmp.outputStream().use { o ->
                val buf = ByteArray(1 shl 16)
                var n: Int
                while (i.read(buf).also { n = it } > 0) {
                    o.write(buf, 0, n); done += n
                    if (total > 0) progress(5 + (done * 4 / total).toInt().coerceAtMost(4), "Descargando motor GameMaker: Studio: ${done / 1048576} MB")
                }
            } }
            val t = inspect(tmp) ?: error("El motor GameMaker: Studio descargado no es un APK válido para este teléfono.")
            t.copy(file = save(ctx, tmp, BASE))
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** Garantiza el motor: usa el APK importado/guardado, o la app gmrunner instalada, o lo descarga. */
    fun ensure(ctx: Context, progress: (Int, String) -> Unit): GmStudioTemplate {
        findEngine(ctx)?.let { f -> inspect(f)?.let { return it } }
        val p = ctx.getSharedPreferences(PREFS, 0)
        if (p.getBoolean("gmstudio_remote", true)) {
            progress(5, "Descargando el motor GameMaker: Studio (gmrunner)")
            runCatching { return download(ctx, progress) }
                .onFailure { err ->
                    error("No hay motor para GameMaker: Studio. No se pudo descargar gmrunner (${err.message}). " +
                        "Comprueba tu conexión a internet, instala la app gmrunner ($ENGINE_PKG) " +
                        "o importa su APK en Plantillas → GameMaker: Studio.")
                }
        }
        error("No hay motor para GameMaker: Studio. Instala la app gmrunner ($ENGINE_PKG) o importa su APK en Plantillas → GameMaker: Studio.")
    }
}
