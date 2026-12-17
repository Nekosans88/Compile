package com.example.unityport.core

object PcPaths {
    /** "Juego/Game_Data/Managed/x.dll" -> "Managed/x.dll". Null si la ruta no está bajo una carpeta *_Data. */
    fun relUnderData(name: String): String? {
        val parts = name.replace('\\', '/').split('/')
        val i = parts.indexOfFirst { it.endsWith("_Data") }
        if (i < 0 || i == parts.lastIndex) return null
        return parts.drop(i + 1).joinToString("/")
    }

    /** Qué archivos de un juego de PC tienen sentido dentro de un APK de Android. */
    fun keep(rel: String, backend: Backend): Boolean {
        val n = rel.substringAfterLast('/')
        if (rel.startsWith("il2cpp_data/") && backend != Backend.IL2CPP) return false
        if (n.endsWith(".exe", true) || n.endsWith(".pdb", true)) return false
        if (n.endsWith(".dll", true) && !rel.startsWith("Managed/")) return false // DLL nativas de Windows
        return true
    }
}
