package com.example.unityport.core

import java.util.Locale

/**
 * Genera el archivo de mando táctil de gm8runner (formato GMTOUCH1) a partir de los botones
 * elegidos en UnityPort. Así el juego GameMaker 8 arranca con los controles ya colocados y
 * todavía se pueden mover con la píldora de edición de gm8runner.
 */
object Gm8TouchLayout {
    private const val ASPECT = 16f / 9f
    private val DIRS = setOf("Up", "Down", "Left", "Right")

    /** Tecla virtual de Windows (las que entiende GameMaker 8) para un nombre de tecla de UnityPort. */
    fun vk(key: String): Int = when (key) {
        "Up" -> 38; "Down" -> 40; "Left" -> 37; "Right" -> 39
        "Fire1" -> 90                 // Z (disparo/acción en GameMaker)
        "Fire2" -> 88                 // X
        "Fire3" -> 67                 // C
        "Ctrl" -> 162                  // LCTRL
        "Alt" -> 164                   // LALT
        "Shift", "Run" -> 160         // LSHIFT
        "Jump", "Space" -> 32
        "Submit", "Enter" -> 13
        "Cancel", "Esc" -> 27
        "Tab" -> 9
        else -> if (key.length == 1) {
            val c = key.uppercase(Locale.US)[0]
            if (c in 'A'..'Z' || c in '0'..'9') c.code else 0
        } else 0
    }

    private fun label(b: TouchButton): String {
        val dir = when (b.key) {
            "Up" -> "UP"; "Down" -> "DOWN"; "Left" -> "LEFT"; "Right" -> "RIGHT"; else -> null
        }
        val raw = if (dir != null) dir else b.label.ifBlank { b.key }
        return raw.filter { it.code in 32..126 }.take(10)
    }

    private fun cx(b: TouchButton): Float = b.x + (b.size / 2f) / ASPECT
    private fun cy(b: TouchButton): Float = b.y + b.size / 2f

    fun build(buttons: List<TouchButton>): String {
        val sb = StringBuilder()
        sb.append("GMTOUCH1\n")
        sb.append("opacity 0.8500\n")
        sb.append("snap 0\n")

        val dirs = buttons.filter { it.key in DIRS }.associateBy { it.key }
        val fullDpad = dirs.size == 4
        if (fullDpad) {
            val xs = dirs.values.map { cx(it) }
            val ys = dirs.values.map { cy(it) }
            val avgX = xs.average().toFloat().coerceIn(0.12f, 0.88f)
            val avgY = ys.average().toFloat().coerceIn(0.12f, 0.88f)
            val spreadX = (xs.max() - xs.min()) / 2f * ASPECT
            val spreadY = (ys.max() - ys.min()) / 2f
            val radius = dirs.values.map { it.size / 2f }.average().toFloat()
            val size = (maxOf(spreadX, spreadY) + radius).coerceIn(0.085f, 0.28f)
            sb.append(String.format(Locale.US, "dpad %.4f %.4f %.4f 37 38 39 40 0 \"DPAD\"%n", avgX, avgY, size))
        }

        var color = 1
        for (b in buttons) {
            if (fullDpad && b.key in DIRS) continue
            val v = vk(b.key)
            if (v == 0) continue
            val size = (b.size / 2f).coerceIn(0.026f, 0.16f)
            val x = cx(b).coerceIn(0f, 1f)
            val y = cy(b).coerceIn(0f, 1f)
            val lbl = label(b)
            sb.append(String.format(Locale.US, "btn %.4f %.4f %.4f 1.0000 %d 0 circle hold %d \"%s\"%n", x, y, size, v, color, lbl))
            color = if (color >= 5) 1 else color + 1
        }
        return sb.toString()
    }
}
