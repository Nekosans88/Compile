package com.example.unityport

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.unityport.ui.*

class MainActivity : ComponentActivity() {
    private val vm: PortViewModel by viewModels()

    // Los permisos se piden solo cuando se necesitan: notificaciones al crear el APK e
    // "instalar apps desconocidas" al pulsar Instalar. La selección de juegos usa SAF.
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // Forzar verificación de libzipalign.so en nativeLibraryDir (donde Android lo extrae de jniLibs/).
        com.example.unityport.core.Tools.forceZipalignExtraction(this)
        setContent {
            val look by vm.look.collectAsStateWithLifecycle()
            val dark = when (look.mode) { 1 -> true; 2 -> false; else -> isSystemInDarkTheme() }
            DisposableEffect(dark) {
                val t = android.graphics.Color.TRANSPARENT
                val style = if (dark) SystemBarStyle.dark(t) else SystemBarStyle.light(t, t)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose { }
            }
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) { PortScreen(vm) }
        }
    }
}
