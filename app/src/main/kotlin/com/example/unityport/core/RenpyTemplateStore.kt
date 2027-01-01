package com.example.unityport.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.HttpURLConnection
import java.net.URL
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.File
import java.util.zip.ZipFile

/** Plantilla del motor Ren'Py: un APK de Ren'Py con librenpython.so, el motor Python y assets/x-game. */
data class RenpyTemplate(val file: File, val version: String?, val abis: Set<String>)

/** App Ren'Py instalada que puede servir como plantilla. */
data class InstalledRenpy(val packageName: String, val label: String, val version: String?, val exact: Boolean)

/**
 * Plantillas Ren'Py = APK de un juego Ren'Py (el motor va dentro). Aportan librenpython.so,
 * las clases Java, el motor Python (assets/private.mp3) y assets/x-renpy/x-common.
 * Orígenes: archivo importado por el usuario -> app Ren'Py instalada -> descarga de la base.
 * La plantilla debe ser de la misma versión de Ren'Py que el juego (o al menos del mismo major).
 */
object RenpyTemplateStore {
    private const val PREFS = "templates"
    private const val VERSION_FILE = "assets/x-game/x-script_version.txt"
    private const val VERSION_FILE2 = "assets/x-game/script_version.txt"
    private const val PRIVATE_SCAN_LIMIT = 128L * 1024 * 1024
    const val BASE_RELEASE_URL = "https://github.com/Nekosans88/Compile/releases/download/renpy-base"
    val BASE_VERSIONS = listOf("8.5.3", "8.6.2", "7.8.4")

    fun dir(ctx: Context) = File(ctx.filesDir, "renpy_templates").apply { mkdirs() }

    fun list(ctx: Context): List<String> =
        dir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".apk") }
            ?.sortedBy { it.name.lowercase() }?.map { it.name }.orEmpty()

    fun inspect(apk: File, deep: Boolean = true): RenpyTemplate? = try {
        ZipFile(apk).use { z ->
            val abis = HashSet<String>()
            var common = false
            var game = false
            for (e in z.entries().asSequence()) {
                val n = e.name
                Regex("^lib/([^/]+)/librenpython\\.so$").find(n)?.let { abis += it.groupValues[1] }
                if (n.startsWith("assets/x-renpy/x-common/")) common = true
                if (n.startsWith("assets/x-game/")) game = true
            }
            val hasPrivate = z.getEntry("assets/private.mp3") != null
            if (abis.isEmpty() || !hasPrivate || !common || !game) null
            else if (NativeAbis.target(abis) == null) null
            else RenpyTemplate(apk, readVersion(z, deep), abis)
        }
    } catch (e: Exception) { null }

    private fun readVersion(z: ZipFile, deep: Boolean): String? {
        val e = z.getEntry(VERSION_FILE) ?: z.getEntry(VERSION_FILE2)
        if (e != null) {
            val v = runCatching {
                z.getInputStream(e).use { RenpyPrep.parseVersion(RenpyPrep.readText(it, 4096)) }
            }.getOrNull()
            if (v != null) return v
        }
        return if (deep) versionFromPrivate(z) else null
    }

    /** Sin script_version.txt: busca renpy/vc_version.py(c) dentro de assets/private.mp3 (tar.gz). */
    private fun versionFromPrivate(z: ZipFile): String? {
        val entry = z.getEntry("assets/private.mp3") ?: return null
        var budget = PRIVATE_SCAN_LIMIT
        return try {
            z.getInputStream(entry).use { raw ->
                GzipCompressorInputStream(raw.buffered(1 shl 16)).use { gz ->
                    TarArchiveInputStream(gz).use { tar ->
                        while (budget > 0) {
                            val e = tar.nextEntry ?: break
                            if (e.isDirectory) continue
                            if (e.name == "renpy/vc_version.py" || e.name == "renpy/vc_version.pyc") {
                                return RenpyPrep.parseVersion(RenpyPrep.readText(tar, 32768))
                            }
                            budget -= minOf(e.size, budget)
                        }
                        null
                    }
                }
            }
        } catch (e: Exception) { null }
    }

    private fun save(ctx: Context, tmp: File, version: String?): File {
        val out = File(dir(ctx), "renpy-${version ?: "unknown"}.apk")
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
        return out
    }

    /** Importación manual: el usuario elige un APK de un juego Ren'Py. */
    fun importFromUri(ctx: Context, uri: Uri): RenpyTemplate {
        val tmp = File(ctx.cacheDir, "renpy_template.apk")
        ctx.contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            ?: error("No se puede leer el APK elegido")
        try {
            val t = inspect(tmp)
                ?: error("El APK no es una plantilla Ren'Py compatible (faltan librenpython.so, assets/private.mp3 o assets/x-game).")
            return t.copy(file = save(ctx, tmp, t.version))
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** Crea la plantilla a partir de una app Ren'Py instalada (la que eligió el usuario). */
    fun importFromPackage(ctx: Context, packageName: String): RenpyTemplate {
        val pm = ctx.packageManager
        val ai = try { pm.getApplicationInfo(packageName, 0) } catch (e: Exception) {
            error("La app elegida ya no está instalada")
        }
        val tmp = File(ctx.cacheDir, "renpy_template.apk")
        File(ai.sourceDir).copyTo(tmp, overwrite = true)
        try {
            val t = inspect(tmp)
                ?: error("La app elegida no es una plantilla Ren'Py compatible para este teléfono.")
            return t.copy(file = save(ctx, tmp, t.version))
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** Lista apps Ren'Py instaladas (con lanzador) que pueden servir de plantilla. */
    fun findInstalled(ctx: Context): List<InstalledRenpy> {
        val pm = ctx.packageManager
        val out = ArrayList<InstalledRenpy>()
        val seen = HashSet<String>()
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = pm.queryIntentActivities(launcher, 0)
        for (ri in resolved) {
            val ai = ri.activityInfo?.applicationInfo ?: continue
            if (ai.packageName == ctx.packageName || !seen.add(ai.packageName)) continue
            val t = inspect(File(ai.sourceDir), deep = false) ?: continue
            out += InstalledRenpy(ai.packageName, pm.getApplicationLabel(ai).toString(), t.version, false)
        }
        return out.sortedBy { it.label.lowercase() }
    }

    private fun parts(v: String?) = v?.split('.')?.mapNotNull { it.toIntOrNull() }.orEmpty()

    /** 4 = misma versión, 3 = mismo major.minor, 2 = mismo major, 0 = desconocida, -1 = incompatible. */
    private fun rank(v: String?, want: String?): Int {
        if (want == null) return 1
        if (v == null) return 0
        if (v == want) return 4
        val a = parts(v)
        val b = parts(want)
        if (a.size < 2 || b.size < 2 || a[0] != b[0]) return -1
        return if (a[1] == b[1]) 3 else 2
    }

    private fun warning(v: String?, want: String?): String? = when {
        want == null -> "No se pudo leer la versión de Ren'Py del juego; se usó la plantilla ${v ?: "guardada"}. " +
            "Si el juego falla, importa una plantilla de la misma versión."
        v == null -> "No se pudo leer la versión de la plantilla Ren'Py; si el juego falla, importa una plantilla de la misma versión ($want)."
        v == want || v == baseVersionFor(want) -> null
        else -> "La plantilla Ren'Py es $v y el juego se hizo con $want. Si el juego falla al abrir, " +
            "importa una plantilla de la misma versión."
    }

    /**
     * Base Ren'Py por defecto según la versión del juego:
     * 7.x -> 7.8.4; 8.6 o más -> 8.6.2; 8.0 a 8.5 (o desconocida) -> 8.5.3.
     * Los juegos hechos con 8.6 usan SDL3 y funciones nuevas, por eso no van con 8.5.3.
     */
    fun baseVersionFor(want: String?): String {
        val p = parts(want)
        return when {
            p.size >= 2 && p[0] == 7 -> "7.8.4"
            p.size >= 2 && p[0] == 8 && p[1] >= 6 -> "8.6.2"
            else -> "8.5.3"
        }
    }

    /** Descarga la plantilla base de Ren'Py desde la release 'renpy-base' del repo. */
    fun download(ctx: Context, version: String, progress: (Int, String) -> Unit): RenpyTemplate {
        val name = "renpy-$version.apk"
        val tmp = File(ctx.cacheDir, "$name.part")
        return try {
            val c = URL("$BASE_RELEASE_URL/$name").openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = true
            if (c.responseCode !in 200..299) error("No se pudo descargar la plantilla Ren'Py $version (HTTP ${c.responseCode}).")
            val total = c.contentLengthLong
            var done = 0L
            c.inputStream.use { i -> tmp.outputStream().use { o ->
                val buf = ByteArray(1 shl 16); var n: Int
                while (i.read(buf).also { n = it } > 0) {
                    o.write(buf, 0, n); done += n
                    if (total > 0) progress(5 + (done * 3 / total).toInt().coerceAtMost(3), "Descargando plantilla Ren'Py $version: ${done / 1048576} MB")
                }
            } }
            val t = inspect(tmp) ?: error("La plantilla descargada no es un APK Ren'Py compatible.")
            t.copy(file = save(ctx, tmp, t.version ?: version))
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /**
     * Garantiza una plantilla compatible: usa una guardada o importa una app Ren'Py instalada.
     * Devuelve la plantilla y un aviso si la versión no es exacta.
     */
    fun ensure(ctx: Context, want: String?, progress: (Int, String) -> Unit, baseVersion: String? = null): Pair<RenpyTemplate, String?> {
        val saved = dir(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".apk") }.orEmpty()
            .mapNotNull { f ->
                val nameVer = Regex("^renpy-([0-9]+\\.[0-9]+\\.[0-9]+)\\.apk$").find(f.name)?.groupValues?.get(1)
                inspect(f, deep = false)?.let { it.copy(file = f, version = nameVer ?: it.version) }
            }
        val prefer = baseVersionFor(want)
        val order = compareBy<RenpyTemplate> { rank(it.version, want) }
            .thenBy { if (it.version == prefer) 1 else 0 }
        val best = saved.maxWithOrNull(order)
        // Acepta la guardada si es la preferida para esta versión o de la misma minor.
        // Así un juego 8.0-8.5 no reutiliza una base 8.6.2 ya descargada.
        fun ok(v: String?) = want == null || rank(v, want) >= 3 || v == prefer
        if (best != null && ok(best.version)) {
            return best to warning(best.version, want)
        }

        val p = ctx.getSharedPreferences(PREFS, 0)
        if (p.getBoolean("renpy_installed", true)) {
            progress(6, "Buscando una plantilla Ren'Py en tus apps instaladas")
            val found = runCatching { findInstalled(ctx) }.getOrDefault(emptyList())
                .filter { ok(it.version) }
                .sortedWith(compareByDescending<InstalledRenpy> { rank(it.version, want) }
                    .thenByDescending { it.version == prefer })
            for (app in found) {
                runCatching {
                    val t = importFromPackage(ctx, app.packageName)
                    return t to warning(t.version, want)
                }
            }
        }

        val remote = p.getBoolean("renpy_remote", true)
        val bv = baseVersion ?: baseVersionFor(want)
        var err: String? = null
        if (remote) {
            runCatching {
                progress(6, "Descargando la plantilla Ren'Py $bv")
                val t = download(ctx, bv, progress)
                return t to warning(t.version, want)
            }.onFailure { err = it.message ?: it.javaClass.simpleName }
        }

        // Si no se pudo descargar la base preferida, usa una guardada del mismo major.
        if (best != null && (want == null || rank(best.version, want) >= 2)) {
            return best to warning(best.version, want)
        }

        val name = if (want == null) "" else " $want"
        val why = if (remote) " No se pudo descargar la base $bv" + (if (err != null) " ($err)" else "") +
            ". Comprueba tu conexión a internet o importa el APK de un juego Ren'Py de la misma versión en Plantillas → Ren'Py."
            else " Importa el APK de un juego Ren'Py de la misma versión en Plantillas → Ren'Py, o activa la descarga automática."
        error("No hay plantilla de Ren'Py$name. La plantilla es el motor.$why")
    }
}
