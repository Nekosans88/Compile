package com.example.unityport.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.platform.LocalDensity
import com.example.unityport.core.Quality

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PortScreen(vm: PortViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val pickDir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        u?.let { ctx.contentResolver.takePersistableUriPermission(it, 1); vm.setTree(it) } }
    val pickIcon = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { vm.setIcon(it) }

    Scaffold(topBar = { TopAppBar(title = { Text("Unity Port") }) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { pickDir.launch(null) }) { Text(s.treeUri?.lastPathSegment ?: "Seleccionar carpeta del juego") }
            OutlinedTextField(s.name, vm::setName, label = { Text("Nombre") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(s.pkg, vm::setPkg, label = { Text("Paquete") }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { pickIcon.launch("image/*") }) { Text(if (s.iconUri == null) "Elegir icono" else "Icono ✓") }
            Text("Calidad gráfica")
            SingleChoiceSegmentedButtonRow {
                Quality.entries.forEachIndexed { i, q -> SegmentedButton(s.quality == q, { vm.setQuality(q) }, SegmentedButtonDefaults.itemShape(i, Quality.entries.size)) { Text(q.name) } }
            }
            Text("Botones táctiles (arrastra)")
            ButtonEditor(s, vm)
            if (s.running) { LinearProgressIndicator(progress = { s.pct / 100f }, Modifier.fillMaxWidth()); Text("${s.pct}% · ${s.msg}") }
            s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = vm::start, enabled = !s.running, modifier = Modifier.fillMaxWidth()) { Text("Crear APK") }
            if (s.apk != null) Button(onClick = vm::install, modifier = Modifier.fillMaxWidth()) { Text("Instalar") }
        }
    }
}

@Composable
private fun ButtonEditor(s: UiState, vm: PortViewModel) {
    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF222222))) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        s.buttons.forEachIndexed { i, b ->
            var px by remember(b) { mutableFloatStateOf(b.x * w) }; var py by remember(b) { mutableFloatStateOf(b.y * h) }
            Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(px.toInt(), py.toInt()) }.size(44.dp).clip(CircleShape).background(Color(0xAAFFFFFF))
                .pointerInput(i) { detectDragGestures(onDragEnd = { vm.moveButton(i, px / w, py / h) }) { c, d -> c.consume(); px = (px + d.x).coerceIn(0f, w - 100f); py = (py + d.y).coerceIn(0f, h - 100f) } },
                contentAlignment = Alignment.Center) { Text(b.label, color = Color.Black) }
        }
    }
}
