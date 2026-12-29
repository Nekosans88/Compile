package com.example.unityport.core

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20

/** Nombre de la GPU del teléfono y su nivel orientativo (0 muy débil .. 4 alto). */
object GpuProfile {
    /** GL_RENDERER (por ejemplo "Adreno (TM) 610" o "Mali-G52 MC2"); null si no se puede leer. */
    fun renderer(): String? = try {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        if (dpy == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(dpy, ver, 0, ver, 1)) null else {
            val cfgAttr = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE
            )
            val cfg = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            EGL14.eglChooseConfig(dpy, cfgAttr, 0, cfg, 0, 1, n, 0)
            val ctxAttr = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            val ctx = if (n[0] > 0) EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, ctxAttr, 0)
                else EGL14.EGL_NO_CONTEXT
            val surfAttr = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            val surf = if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglCreatePbufferSurface(dpy, cfg[0], surfAttr, 0)
                else EGL14.EGL_NO_SURFACE
            try {
                if (ctx != EGL14.EGL_NO_CONTEXT && surf != EGL14.EGL_NO_SURFACE &&
                    EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) GLES20.glGetString(GLES20.GL_RENDERER) else null
            } finally {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf)
                if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
                EGL14.eglTerminate(dpy)
            }
        }
    } catch (e: Throwable) { null }

    private val MALI_TIER = mapOf(
        "31" to 0, "51" to 0, "52" to 0, "57" to 0, "310" to 0,
        "71" to 1, "72" to 1, "68" to 1, "510" to 1,
        "76" to 2, "77" to 2, "78" to 2, "610" to 2, "615" to 2, "620" to 2,
        "710" to 3, "715" to 3, "720" to 3, "725" to 3,
        "925" to 4
    )

    private fun maliCores(gpu: String): Int =
        Regex("(?:MC|MP)(\\d+)", RegexOption.IGNORE_CASE).find(gpu)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun maliTier(n: String): Int {
        val model = Regex("mali-g(\\d+)(?!\\d)").find(n)?.groupValues?.get(1) ?: return -1
        return MALI_TIER[model] ?: -1
    }

    /** Calidad aconsejada para la GPU: LOW, MEDIUM o HIGH; null si el nivel es desconocido. */
    fun qualityForTier(tier: Int): Quality? = when {
        tier < 0 -> null
        tier <= 1 -> Quality.LOW
        tier == 2 -> Quality.MEDIUM
        else -> Quality.HIGH
    }

    /** Texto corto del nivel de GPU para mostrar en la app. */
    fun tierLabel(tier: Int): String = when (tier) {
        0 -> "muy débil"
        1 -> "débil"
        2 -> "medio"
        3 -> "fuerte"
        4 -> "alto"
        else -> "desconocido"
    }

    /** Nivel de la GPU: 0 muy débil, 1 débil, 2 medio, 3 fuerte, 4 alto; -1 si no se conoce. */
    fun tier(gpu: String?): Int {
        if (gpu.isNullOrBlank()) return -1
        val n = gpu.lowercase().replace("(tm)", "").replace(Regex("\\s+"), " ").trim()
        val num = Regex("""(\d{3})""").find(n)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        var t = when {
            n.contains("adreno") -> when (num) {
                in 300..512 -> 0
                530 -> 1
                540 -> 2
                in 600..612 -> 0
                in 613..620 -> 1
                in 630..644 -> 2
                in 650..699 -> 3
                in 702..712 -> 1
                in 720..729 -> 2
                in 730..739 -> 3
                in 740..999 -> 4
                else -> -1
            }
            Regex("mali-t\\d").containsMatchIn(n) -> 0
            n.contains("immortalis") -> 4
            n.contains("mali-g1-ultra") -> 4
            n.contains("mali-g1-premium") -> 3
            n.contains("mali-g1-pro") -> 2
            n.contains("mali") -> maliTier(n)
            n.contains("xclipse") -> when (num) {
                in 500..599 -> 1
                in 900..929 -> 3
                in 930..999 -> 4
                else -> -1
            }
            n.contains("maleoon") -> 2
            n.contains("powervr") || Regex("\\b(bxm|bxe|dxt)-").containsMatchIn(n) -> when {
                n.contains("dxt") -> 2
                n.contains("bxm") -> 1
                else -> 0
            }
            else -> -1
        }
        if (t >= 0 && n.contains("mali")) {
            val cores = maliCores(gpu)
            if (cores in 1..2 && t > 0) t--
            else if (cores >= 10 && t < 4) t++
        }
        return t
    }
}
