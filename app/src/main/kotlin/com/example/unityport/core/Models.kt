package com.example.unityport.core

import kotlinx.serialization.Serializable

enum class Quality(val astcBlock: String, val maxTexSize: Int, val jpegQuality: Int, val renderScale: Float) {
    LOW("8x8", 1024, 75, 0.75f),
    MEDIUM("6x6", 2048, 85, 0.9f),
    HIGH("5x5", 4096, 100, 1f)
}
enum class Backend { MONO, IL2CPP, UNKNOWN }

@Serializable data class TouchButton(val label: String, val key: String, val x: Float, val y: Float, val size: Float = 0.12f)

@Serializable data class PortConfig(
    val gameTreeUri: String,
    val packageName: String,
    val appName: String,
    val iconUri: String? = null,
    val sourceIsApk: Boolean = false,
    val sourceIsZip: Boolean = false,
    val quality: Quality = Quality.MEDIUM,
    val buttons: List<TouchButton> = Presets.UNITY,
    val extraUri: String? = null,
    val extraIsZip: Boolean = false
)

data class UnityInfo(
    val unityVersion: String, val backend: Backend, val buildTarget: Int, val formatVersion: Int,
    val hasArm64: Boolean = true, val metadataVersion: Int? = null, val exeName: String? = null
)


object Presets {
    val UNITY = listOf(
        TouchButton("\u25B2", "Up", 0.12f, 0.50f), TouchButton("\u25BC", "Down", 0.12f, 0.78f),
        TouchButton("\u25C0", "Left", 0.04f, 0.64f), TouchButton("\u25B6", "Right", 0.20f, 0.64f),
        TouchButton("A", "Fire1", 0.85f, 0.70f), TouchButton("B", "Jump", 0.92f, 0.55f)
    )
    /** Novelas visuales (TyranoScript): saltar texto (Ctrl) y avanzar (Enter). */
    val NOVEL = listOf(
        TouchButton("Skip", "Ctrl", 0.80f, 0.55f), TouchButton("OK", "Enter", 0.88f, 0.70f)
    )
    /** RPG Maker / HTML5: flechas, Aceptar (Enter), Cancelar/Menú (Esc) y Correr (Shift). */
    val RPG = listOf(
        TouchButton("\u25B2", "Up", 0.12f, 0.50f), TouchButton("\u25BC", "Down", 0.12f, 0.78f),
        TouchButton("\u25C0", "Left", 0.04f, 0.64f), TouchButton("\u25B6", "Right", 0.20f, 0.64f),
        TouchButton("OK", "Enter", 0.86f, 0.70f), TouchButton("X", "Esc", 0.93f, 0.55f), TouchButton("Run", "Shift", 0.78f, 0.55f)
    )
}
