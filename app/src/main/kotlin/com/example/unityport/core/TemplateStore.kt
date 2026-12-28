package com.example.unityport.core

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class TemplateInfo(val version: String, val backend: Backend)

/** App Unity instalada cuyo runtime sirve como plantilla para el juego. */
data class InstalledTemplate(
    val packageName: String, val label: String, val version: String, val backend: Backend, val exact: Boolean
)

/**
 * Plantillas = runtime Unity de Android (libunity.so, clases, recursos) de la MISMA versión que el juego.
 * Orígenes, en orden: archivo local -> app instalada con esa versión -> servidor propio (por defecto, Releases del repo).
 */
object TemplateStore {
    const val DEFAULT_URL = "https://github.com/Nekosans88/Compile/releases/download/plantillas"

    fun dir(ctx: Context) = File(ctx.filesDir, "templates").apply { mkdirs() }
    fun fileFor(ctx: Context, version: String, backend: Backend) =
        File(dir(ctx), "$version-${backend.name.lowercase()}.zip")
    fun list(ctx: Context): List<String> =
        dir(ctx).listFiles()?.filter { it.name.endsWith(".zip") }?.map { it.name }?.sorted().orEmpty()

    private fun isClose(a: String, b: String) = a.split('.').take(2) == b.split('.').take(2)

    /** Recursos de icono de app (launcher): los APK generados no copian los de la plantilla. */
    fun isIconEntry(name: String): Boolean {
        val n = name.replace('\\', '/').lowercase()
        if (!n.startsWith("res/")) return false
        val rest = n.removePrefix("res/")
        val dir = rest.substringBefore('/', "")
        val isIconDir = dir.startsWith("mipmap") || dir.startsWith("drawable")
        if (!isIconDir) return false
        val base = rest.substringAfterLast('/').substringBeforeLast('.')
        if (base.startsWith("ic_launcher") || base.startsWith("launcher_icon")) return true
        if (base in setOf("icon", "ic_app", "app_icon", "ic_launcher_foreground", "ic_launcher_background", "ic_launcher_monochrome")) return true
        if (base.contains("icon") || base.contains("launcher")) return true
        if (dir.contains("anydpi") && (base.contains("icon") || base.contains("launcher"))) return true
        return false
    }

    private fun readN(s: java.io.InputStream, n: Int): ByteArray {
        val b = ByteArray(n); var off = 0
        while (off < n) { val r = s.read(b, off, n - off); if (r < 0) break; off += r }
        return b.copyOf(off)
    }

    /** Devuelve versión y backend si el archivo es un runtime Unity ARM64 utilizable; null si no. */
    fun inspect(ctx: Context, base: File, splits: List<File> = emptyList()): TemplateInfo? = try {
        var arm64 = false; var v7 = false; var il2cpp = false; var mono = false; var head: ByteArray? = null
        ZipFile(base).use { z ->
            if (z.getEntry("lib/arm64-v8a/libunity.so") != null) arm64 = true
            if (z.getEntry("lib/armeabi-v7a/libunity.so") != null) v7 = true
            if (z.getEntry("lib/arm64-v8a/libil2cpp.so") != null) il2cpp = true
            if (z.getEntry("lib/armeabi-v7a/libil2cpp.so") != null) il2cpp = true
            if (z.getEntry("assets/bin/Data/Managed/mscorlib.dll") != null) mono = true
            for (n in listOf("assets/bin/Data/globalgamemanagers", "assets/bin/Data/data.unity3d")) {
                val e = z.getEntry(n) ?: continue
                head = z.getInputStream(e).use { readN(it, 512) }
                break
            }
        }
        for (s in splits) ZipFile(s).use { z ->
            if (z.getEntry("lib/arm64-v8a/libunity.so") != null) arm64 = true
            if (z.getEntry("lib/armeabi-v7a/libunity.so") != null) v7 = true
            if (z.getEntry("lib/arm64-v8a/libil2cpp.so") != null) il2cpp = true
            if (z.getEntry("lib/armeabi-v7a/libil2cpp.so") != null) il2cpp = true
        }
        val p = head?.let { UnityAnalyzer(ctx).parseHead(it) }
        if (!(if (Abi.is64) arm64 || v7 else v7) || p == null) null else {
            val b = if (il2cpp) Backend.IL2CPP else if (mono) Backend.MONO else null
            b?.let { TemplateInfo(p.second, it) }
        }
    } catch (e: Exception) { null }

    /** Guarda solo el runtime: sin datos del juego (assets/bin/Data), sin firma ni manifiesto. */
    private fun buildTemplate(sources: List<File>, out: File) {
        val seen = HashSet<String>()
        ZipOutputStream(out.outputStream().buffered(1 shl 16)).use { zo ->
            sources.forEachIndexed { i, src ->
                ZipFile(src).use { z ->
                    z.entries().asSequence().forEach { e ->
                        val n = e.name
                        val ok = !e.isDirectory && if (i == 0)
                            !(n.startsWith("META-INF/") || n.startsWith("assets/bin/Data/") || n == "AndroidManifest.xml")
                        else n.startsWith("lib/")
                        if (ok && seen.add(n)) {
                            val ne = ZipEntry(n)
                            if (e.method == ZipEntry.STORED) { ne.method = ZipEntry.STORED; ne.size = e.size; ne.compressedSize = e.size; ne.crc = e.crc }
                            zo.putNextEntry(ne); z.getInputStream(e).use { it.copyTo(zo) }; zo.closeEntry()
                        }
                    }
                }
            }
        }
    }

    /** Importación manual: el usuario elige un APK de Unity (Mono, ARM64) de cualquier juego/proyecto propio. */
    fun importFromUri(ctx: Context, uri: Uri): TemplateInfo {
        val tmp = File(ctx.cacheDir, "tpl_import.apk")
        ctx.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        try {
            val info = inspect(ctx, tmp) ?: error("No es un APK de Unity con ARM64 y versión legible")
            buildTemplate(listOf(tmp), fileFor(ctx, info.version, info.backend))
            return info
        } finally { tmp.delete() }
    }

    /** Lista las apps Unity instaladas cuyo runtime sirve para el juego: misma versión exacta (o parecida si close). */
    fun findInstalled(ctx: Context, want: UnityInfo, close: Boolean): List<InstalledTemplate> {
        val pm = ctx.packageManager
        val out = ArrayList<InstalledTemplate>()
        for (ai in pm.getInstalledApplications(0)) {
            if (ai.packageName == ctx.packageName) continue
            val base = File(ai.sourceDir)
            val hasUnity = try {
                ZipFile(base).use { z -> z.getEntry("assets/bin/Data/data.unity3d") != null || z.getEntry("assets/bin/Data/globalgamemanagers") != null }
            } catch (e: Exception) { false }
            if (!hasUnity) continue
            val splits = ai.splitSourceDirs?.map { File(it) }.orEmpty()
            val info = inspect(ctx, base, splits) ?: continue
            if (info.backend != want.backend) continue
            val exact = info.version == want.unityVersion
            if (!(exact || (close && isClose(info.version, want.unityVersion)))) continue
            out += InstalledTemplate(ai.packageName, pm.getApplicationLabel(ai).toString(), info.version, info.backend, exact)
        }
        return out.sortedWith(compareByDescending<InstalledTemplate> { it.exact }.thenBy { it.label.lowercase() })
    }

    /** Crea la plantilla a partir de una app instalada concreta (la que eligió el usuario). */
    fun importFromPackage(ctx: Context, packageName: String, want: UnityInfo, progress: (Int, String) -> Unit): TemplateInfo {
        val pm = ctx.packageManager
        val ai = try { pm.getApplicationInfo(packageName, 0) } catch (e: Exception) { error("La app elegida ya no está instalada") }
        val base = File(ai.sourceDir)
        val splits = ai.splitSourceDirs?.map { File(it) }.orEmpty()
        val info = inspect(ctx, base, splits) ?: error("La app elegida no tiene un runtime Unity utilizable para este teléfono")
        if (info.backend != want.backend) error("La app usa ${info.backend.name.lowercase()}, no ${want.backend.name.lowercase()}")
        progress(12, "Copiando plantilla de ${pm.getApplicationLabel(ai)}")
        buildTemplate(listOf(base) + splits, fileFor(ctx, want.unityVersion, want.backend))
        return info
    }

    private fun download(ctx: Context, baseUrl: String, want: UnityInfo, close: Boolean, progress: (Int, String) -> Unit): Boolean {
        val name = "${want.unityVersion}-${want.backend.name.lowercase()}.zip"
        val tmp = File(ctx.cacheDir, "$name.part")
        return try {
            val c = URL(baseUrl.trimEnd('/') + "/" + name).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = true
            if (c.responseCode !in 200..299) return false
            val total = c.contentLengthLong
            var done = 0L
            c.inputStream.use { i -> tmp.outputStream().use { o ->
                val buf = ByteArray(1 shl 16); var n: Int
                while (i.read(buf).also { n = it } > 0) {
                    o.write(buf, 0, n); done += n
                    if (total > 0) progress(10 + (done * 20 / total).toInt(), "Descargando plantilla ${done / 1048576} MB")
                }
            } }
            val info = inspect(ctx, tmp)
            val ok = info != null && info.backend == want.backend &&
                (info.version == want.unityVersion || (close && isClose(info.version, want.unityVersion)))
            if (ok) buildTemplate(listOf(tmp), fileFor(ctx, want.unityVersion, want.backend))
            ok
        } catch (e: Exception) { false } finally { tmp.delete() }
    }

    /** Garantiza que exista la plantilla; si no, la busca en las fuentes activadas. Lanza error claro si no hay. */
    fun ensure(ctx: Context, info: UnityInfo, progress: (Int, String) -> Unit) {
        val want = fileFor(ctx, info.unityVersion, info.backend)
        if (want.exists()) return
        val p = ctx.getSharedPreferences("templates", 0)
        val close = p.getBoolean("close", false)
        val suffix = "-${info.backend.name.lowercase()}.zip"
        if (close) {
            dir(ctx).listFiles()?.firstOrNull { f -> f.name.endsWith(suffix) && isClose(f.name.removeSuffix(suffix), info.unityVersion) }
                ?.let { it.copyTo(want); progress(10, "Usando plantilla de versión parecida: ${it.name}"); return }
        }
        if (p.getBoolean("installed", true)) {
            progress(8, "Buscando apps Unity instaladas con Unity ${info.unityVersion}")
            runCatching { findInstalled(ctx, info, close).firstOrNull()?.let { importFromPackage(ctx, it.packageName, info, progress) } }
                .onSuccess { if (it != null) return }
        }
        if (p.getBoolean("remote", true)) {
            progress(10, "Buscando plantilla en el servidor")
            if (download(ctx, p.getString("url", DEFAULT_URL) ?: DEFAULT_URL, info, close, progress)) return
        }
        val parts = ArrayList<String>()
        if (p.getBoolean("installed", true)) parts += "no encontré ninguna app Unity instalada compatible con Unity ${info.unityVersion} (${info.backend.name.lowercase()})"
        if (p.getBoolean("remote", true)) parts += "no se pudo descargar del servidor"
        error("No hay plantilla para Unity ${info.unityVersion} (${info.backend.name.lowercase()}): no está guardada" +
            (if (parts.isEmpty()) "" else " y " + parts.joinToString(" y ")) + ". " +
            "Abre Plantillas, elige una app Unity instalada compatible o importa un APK de Unity de esa versión.")
    }
}
