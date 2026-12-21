package com.example.unityport.core

import android.app.ActivityManager
import android.content.Context

/** Ajusta calidad según RAM/clase del dispositivo para evitar OOM en gama media. */
object MemoryGuard {
    fun recommend(ctx: Context, requested: Quality): Quality {
        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        val gb = mi.totalMem / (1024.0 * 1024 * 1024)
        return when {
            am.isLowRamDevice || mi.lowMemory -> Quality.LOW
            gb < 4 -> Quality.LOW
            gb < 6 && requested == Quality.HIGH -> Quality.MEDIUM
            else -> requested
        }
    }
    /** Presupuesto de texturas (bytes) ~ 25% de la RAM total. */
    fun textureBudget(ctx: Context): Long =
        ctx.getSystemService(ActivityManager::class.java).let { am -> ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem / 4 }
}
