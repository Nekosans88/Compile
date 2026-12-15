package com.example.unityport.core

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

class UnityAnalyzer(private val ctx: Context) {
    fun analyze(treeUri: Uri): UnityInfo {
        val root = DocumentFile.fromTreeUri(ctx, treeUri) ?: error("Carpeta inaccesible")
        val data = root.listFiles().firstOrNull { it.name?.endsWith("_Data") == true } ?: root
        val names = data.listFiles().mapNotNull { it.name }.toSet()
        val managed = data.findFile("Managed")
        val backend = when {
            managed?.findFile("Assembly-CSharp.dll") != null -> Backend.MONO
            data.findFile("il2cpp_data")?.findFile("Metadata")?.findFile("global-metadata.dat") != null ||
                root.findFile("GameAssembly.dll") != null -> Backend.IL2CPP
            else -> Backend.UNKNOWN
        }
        val header = listOf("globalgamemanagers", "level0", "resources.assets", "data.unity3d")
            .firstNotNullOfOrNull { n -> data.findFile(n) ?: root.findFile(n) }
            ?: error("No hay globalgamemanagers/level0/resources.assets. Archivos: $names")
        val head = ctx.contentResolver.openInputStream(header.uri)!!.use { s ->
    val b = ByteArray(512); val n = s.read(b); b.copyOf(maxOf(n, 0))
        }
        val parts = NativeProbe.parseSerializedHeader(head)?.split("|")
            ?: error("Cabecera Unity no reconocida (¿UnityFS empaquetado? usa un extractor previo)")
        return UnityInfo(parts[1], backend, parts[2].toInt(), parts[0].toInt())
    }
}
