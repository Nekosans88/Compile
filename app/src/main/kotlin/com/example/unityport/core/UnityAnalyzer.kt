package com.example.unityport.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

class UnityAnalyzer(private val ctx: Context) {

    /** Carpeta de juego de PC (…_Data). */
    fun analyze(treeUri: Uri): UnityInfo {
        val root = DocumentFile.fromTreeUri(ctx, treeUri) ?: error("Carpeta inaccesible")
        val data = root.listFiles().firstOrNull { it.name?.endsWith("_Data") == true } ?: root
        val names = data.listFiles().mapNotNull { it.name }.toSet()
        val backend = when {
            data.findFile("Managed")?.findFile("Assembly-CSharp.dll") != null -> Backend.MONO
            data.findFile("il2cpp_data")?.findFile("Metadata")?.findFile("global-metadata.dat") != null ||
                root.findFile("GameAssembly.dll") != null -> Backend.IL2CPP
            else -> Backend.UNKNOWN
        }
        val header = listOf("globalgamemanagers", "level0", "resources.assets", "data.unity3d")
            .firstNotNullOfOrNull { n -> data.findFile(n) ?: root.findFile(n) }
            ?: error("No se reconoce el juego: no es Unity (carpeta *_Data), ni web (index.html), ni NW.js empaquetado. Archivos en la carpeta: ${names.take(12)}")
        val head = ctx.contentResolver.openInputStream(header.uri)!!.use { readN(it, 512) }
        val p = parseHead(head) ?: error("Cabecera Unity no reconocida")
        val exe = root.listFiles().firstOrNull {
            val n = it.name.orEmpty(); n.endsWith(".exe", true) && !n.startsWith("UnityCrashHandler", true) }?.name
        return UnityInfo(p.second, backend, p.third, p.first, exeName = exe)
    }

    /** ZIP de un juego de PC. Se lee en streaming, sin extraer a disco. */
    fun analyzeZip(zipUri: Uri): UnityInfo {
        var mono = false; var il2cpp = false; var exe: String? = null
        var head: ByteArray? = null; var rank = Int.MAX_VALUE
        val order = listOf("globalgamemanagers", "data.unity3d", "level0", "resources.assets")
        ctx.contentResolver.openInputStream(zipUri)!!.use { raw ->
            ZipArchiveInputStream(raw.buffered(1 shl 16), "UTF-8", true, true).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (!e.isDirectory && zis.canReadEntryData(e)) {
                        val rel = PcPaths.relUnderData(e.name)
                        if (rel != null) {
                            when {
                                rel == "Managed/Assembly-CSharp.dll" -> mono = true
                                rel == "il2cpp_data/Metadata/global-metadata.dat" -> il2cpp = true
                                else -> { val r = order.indexOf(rel)
                                    if (r in 0 until rank) { head = readN(zis, 512); rank = r } }
                            }
                        } else {
                            val base = e.name.replace('\\', '/').substringAfterLast('/')
                            if (base == "GameAssembly.dll") il2cpp = true
                            if (exe == null && base.endsWith(".exe", true) && !base.startsWith("UnityCrashHandler", true)) exe = base
                        }
                    }
                    e = zis.nextEntry
                }
            }
        }
        val backend = if (il2cpp) Backend.IL2CPP else if (mono) Backend.MONO else Backend.UNKNOWN
        val p = head?.let { parseHead(it) } ?: error("El ZIP no contiene una carpeta *_Data de Unity reconocible")
        return UnityInfo(p.second, backend, p.third, p.first, exeName = exe)
    }

    /** APK de Android ya compilado (Mono o IL2CPP). No hay que extraerlo: se lee el ZIP en streaming. */
    fun analyzeApk(apkUri: Uri): UnityInfo {
        var il2cpp = false; var mono = false; var arm64 = false; var v7 = false
        var metaVer: Int? = null; var head: ByteArray? = null
        ctx.contentResolver.openInputStream(apkUri)!!.use { raw ->
            ZipInputStream(raw.buffered(1 shl 16)).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    when (e.name) {
                        "lib/arm64-v8a/libunity.so" -> arm64 = true
                        "lib/armeabi-v7a/libunity.so" -> v7 = true
                        "lib/armeabi-v7a/libil2cpp.so" -> { il2cpp = true; v7 = true }
                        "lib/arm64-v8a/libil2cpp.so" -> { il2cpp = true; arm64 = true }
                        "assets/bin/Data/Managed/Assembly-CSharp.dll" -> mono = true
                        "assets/bin/Data/Managed/Metadata/global-metadata.dat" ->
                            metaVer = Il2cppCheck.metadataVersion(readN(zis, 8))
                        "assets/bin/Data/globalgamemanagers", "assets/bin/Data/data.unity3d" ->
                            if (head == null) head = readN(zis, 512)
                    }
                    e = zis.nextEntry
                }
            }
        }
        val backend = if (il2cpp) Backend.IL2CPP else if (mono) Backend.MONO else Backend.UNKNOWN
        val p = head?.let { parseHead(it) }
        return UnityInfo(p?.second ?: "desconocida", backend, 13, p?.first ?: 0, (if (Abi.is64) arm64 || v7 else v7), metaVer)
    }

    private fun readN(s: InputStream, n: Int): ByteArray {
        val b = ByteArray(n); var off = 0
        while (off < n) { val r = s.read(b, off, n - off); if (r < 0) break; off += r }
        return b.copyOf(off)
    }

    /** Devuelve (formatVersion, unityVersion, buildTarget). Soporta SerializedFile y UnityFS. */
    internal fun parseHead(h: ByteArray): Triple<Int, String, Int>? {
        if (h.size > 12 && String(h, 0, 7, Charsets.ISO_8859_1) == "UnityFS") {
            val fmt = ((h[8].toInt() and 255) shl 24) or ((h[9].toInt() and 255) shl 16) or
                ((h[10].toInt() and 255) shl 8) or (h[11].toInt() and 255)
            var p = 12
            fun cstr(): String { val st = p; while (p < h.size && h[p].toInt() != 0) p++
                return String(h, st, p - st, Charsets.ISO_8859_1).also { p++ } }
            cstr()                  // versión del player de bundle (p.ej. 5.x.x)
            return Triple(fmt, cstr(), -1) // revisión del engine (p.ej. 2021.3.16f1)
        }
        val parts = NativeProbe.parseSerializedHeader(h)?.split("|") ?: return null
        return Triple(parts[0].toInt(), parts[1], parts[2].toInt())
    }
}
