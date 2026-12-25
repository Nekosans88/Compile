package com.example.unityport.core

import android.app.ActivityManager
import android.content.Context

/** Ajusta la calidad según la RAM y la GPU del teléfono para evitar OOM y juegos lentos en gama media. */
object MemoryGuard {
    /** [gpuTier]: nivel de la GPU (0 muy débil .. 4 alto); -1 si no se conoce. */
    fun recommend(ctx: Context, requested: Quality, gpuTier: Int = -1): Quality {
        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        val gb = mi.totalMem / (1024.0 * 1024 * 1024)
        if (am.isLowRamDevice || mi.lowMemory || gb < 4) return Quality.LOW
        var q = requested
        if (gb < 6 && q == Quality.HIGH) q = Quality.MEDIUM
        // GPU muy débil: no pasar de LOW. GPU débil: no pasar de MEDIUM.
        if (gpuTier == 0) q = Quality.LOW
        else if (gpuTier == 1 && q == Quality.HIGH) q = Quality.MEDIUM
        return q
    }
    /** Presupuesto de texturas (bytes) ~ 25% de la RAM total. */
    fun textureBudget(ctx: Context): Long =
        ctx.getSystemService(ActivityManager::class.java).let { am -> ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem / 4 }
}
