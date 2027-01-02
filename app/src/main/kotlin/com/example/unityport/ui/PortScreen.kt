package com.example.unityport.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.unityport.core.Background
import com.example.unityport.core.BuildJob
import com.example.unityport.core.GpuProfile
import com.example.unityport.core.Quality
import com.example.unityport.core.Storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PortScreen(vm: PortViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    val look by vm.look.collectAsStateWithLifecycle()
    val tpl by vm.tpl.collectAsStateWithLifecycle()
    val ctx = LocalContext.current

    val pickDir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        u?.let { ctx.contentResolver.takePersistableUriPermission(it, 1); vm.setTree(it) } }
    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        u?.let { ctx.contentResolver.takePersistableUriPermission(it, 1); vm.setApk(it) } }
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        u?.let { ctx.contentResolver.takePersistableUriPermission(it, 1); vm.setZip(it) } }
    val pickTpl = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let(vm::importTemplate) }
    val pickRenpy = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let(vm::importRenpyTemplate) }
    val pickRtp = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> u?.let(vm::setRtp) }
    val pickEngine = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let(vm::importEngine) }
    val pickWolf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let(vm::importWolfEngine) }
    val pickGm8 = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let(vm::importGm8Engine) }
    val pickGmStudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let(vm::importGmStudioEngine) }
    val pickExtraDir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        u?.let { ctx.contentResolver.takePersistableUriPermission(it, 1); vm.setExtraDir(it) } }
    val pickExtraZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        u?.let { ctx.contentResolver.takePersistableUriPermission(it, 1); vm.setExtraZip(it) } }
    val pickIcon = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { vm.setIcon(it) }
    val pickBg = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> u?.let(vm::setBackground) }

    val bg by produceState<ImageBitmap?>(null, look.bgStamp) {
        value = if (look.bgStamp == 0L) null else withContext(Dispatchers.IO) { Background.load(ctx) }
    }
    var showLook by remember { mutableStateOf(false) }
    var showTpl by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme

    // Al abrir Plantillas busca automáticamente apps Unity instaladas compatibles con el juego elegido.
    LaunchedEffect(showTpl, s.treeUri, s.sourceIsApk, s.sourceIsZip) {
        if (showTpl && !tpl.busy) vm.searchInstalledTemplates()
    }

    Box(Modifier.fillMaxSize().background(scheme.background)) {
        bg?.let {
            Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(scheme.background.copy(alpha = look.dim)))
        }
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text("Unity Port") },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    actions = {
                        TextButton(onClick = { showTpl = !showTpl }) { Text("Plantillas") }
                        TextButton(onClick = { showLook = !showLook }) { Text("Apariencia") }
                    }
                )
            }
        ) { pad ->
            Column(Modifier.padding(pad).padding(horizontal = 12.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {

                if (showLook) Panel {
                    Text("Tema")
                    val labels = listOf("Sistema", "Oscuro", "Claro")
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        labels.forEachIndexed { i, l -> SegmentedButton(look.mode == i, { vm.setMode(i) },
                            SegmentedButtonDefaults.itemShape(i, labels.size)) { Text(l) } }
                    }
                    Text("Fondo")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { pickBg.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Elegir de galería") }
                        OutlinedButton(onClick = vm::clearBackground, enabled = look.bgStamp != 0L) { Text("Quitar") }
                    }
                    if (bg != null) {
                        Text("Velo sobre la imagen: ${(look.dim * 100).toInt()}%")
                        Slider(look.dim, vm::setDim, valueRange = 0f..0.95f, onValueChangeFinished = vm::saveDim)
                    }
                }

                if (showTpl) Panel {
                    Text("Plantillas de Unity")
                    Text("Es el motor de Android de la misma versión que el juego. Guardadas: " + if (tpl.list.isEmpty()) "ninguna" else "")
                    tpl.list.forEach { n ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(n, Modifier.weight(1f))
                            TextButton(onClick = { vm.deleteTemplate(n) }) { Text("Borrar") }
                        }
                    }
                    Button(onClick = { pickTpl.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }, enabled = !tpl.busy) {
                        Text("Importar desde un APK de Unity")
                    }
                    tpl.msg?.let { Text(it) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(tpl.useInstalled, vm::setUseInstalled); Spacer(Modifier.width(8.dp))
                        Text("Buscar la plantilla en mis apps instaladas", Modifier.weight(1f))
                    }
                    OutlinedButton(onClick = vm::searchInstalledTemplates, enabled = !tpl.busy && !tpl.searching, modifier = Modifier.fillMaxWidth()) {
                        Text(if (tpl.searching) "Buscando apps Unity instaladas…" else "Buscar apps Unity instaladas compatibles")
                    }
                    tpl.found?.let { apps ->
                        if (apps.isNotEmpty()) {
                            Text("Apps instaladas compatibles con la versión del juego:")
                            apps.forEach { app ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(app.label)
                                        Text("Unity ${app.version} · ${app.backend.name.lowercase()} · ${app.packageName}", style = MaterialTheme.typography.bodySmall)
                                    }
                                    TextButton(onClick = { vm.useInstalledTemplate(app) }, enabled = !tpl.busy) { Text("Usar") }
                                }
                            }
                        }
                    }
                    tpl.searchMsg?.let { Text(it) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(tpl.useRemote, vm::setUseRemote); Spacer(Modifier.width(8.dp))
                        Text("Descargar plantillas de mi servidor", Modifier.weight(1f))
                    }
                    if (tpl.useRemote) OutlinedTextField(tpl.url, vm::setTplUrl, label = { Text("URL base del servidor") }, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(tpl.close, vm::setClose); Spacer(Modifier.width(8.dp))
                        Text("Aceptar versión parecida (mismo año.minor); puede fallar", Modifier.weight(1f))
                    }

                    Text("RPG Maker XP/VX/VX Ace (mkxp-z)")
                    Text("Motor mkxp-z: " + tpl.engine)
                    OutlinedButton(onClick = { pickEngine.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }) {
                        Text("Importar APK de mkxp-z")
                    }
                    Text("Carpeta RTP (con Graphics y Audio): " + if (tpl.rtp.isEmpty()) "ninguna" else tpl.rtp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickRtp.launch(null) }) { Text("Elegir carpeta RTP") }
                        OutlinedButton(onClick = vm::clearRtp, enabled = tpl.rtp.isNotEmpty()) { Text("Quitar") }
                    }

                    Text("WOLF RPG Editor (EasyWolf, por defecto)")
                    Text("Motor EasyWolf: " + tpl.easyWolf)
                    Text("WOLF RPG Editor (Wolfrium, alternativo)")
                    Text("Motor Wolfrium: " + tpl.wolfEngine)
                    OutlinedButton(onClick = { pickWolf.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }) {
                        Text("Importar APK de Wolfrium")
                    }

                    Text("Ren'Py (novelas visuales)")
                    Text("Se empaquetan con una plantilla del motor Ren'Py: el APK de un juego Ren'Py de la misma versión. " +
                        "Guardadas: " + if (tpl.renpy.isEmpty()) "ninguna" else "")
                    tpl.renpy.forEach { n ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(n, Modifier.weight(1f))
                            TextButton(onClick = { vm.deleteRenpyTemplate(n) }) { Text("Borrar") }
                        }
                    }
                    Button(onClick = { pickRenpy.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }, enabled = !tpl.renpyBusy) {
                        Text(if (tpl.renpyBusy) "Importando plantilla Ren'Py…" else "Importar APK de Ren'Py (plantilla)")
                    }
                    OutlinedButton(onClick = vm::downloadRenpyTemplate, enabled = !tpl.renpyBusy, modifier = Modifier.fillMaxWidth()) {
                        Text(if (tpl.renpyBusy) "Descargando plantilla Ren'Py…" else "Descargar plantilla Ren'Py (base)")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(tpl.renpyRemote, vm::setRenpyRemote); Spacer(Modifier.width(8.dp))
                        Text("Descargar automáticamente si falta", Modifier.weight(1f))
                    }
                    tpl.renpyMsg?.let { Text(it) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(tpl.renpyInstalled, vm::setRenpyInstalled); Spacer(Modifier.width(8.dp))
                        Text("Buscar la plantilla en mis apps Ren'Py instaladas", Modifier.weight(1f))
                    }
                    OutlinedButton(onClick = vm::searchRenpyTemplates, enabled = !tpl.renpySearching, modifier = Modifier.fillMaxWidth()) {
                        Text(if (tpl.renpySearching) "Buscando apps Ren'Py instaladas…" else "Buscar apps Ren'Py instaladas")
                    }
                    tpl.renpyFound?.forEach { app ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(app.label)
                                Text("Ren'Py ${app.version ?: "versión desconocida"} · ${app.packageName}", style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { vm.useInstalledRenpy(app) }, enabled = !tpl.renpyBusy) { Text("Usar") }
                        }
                    }

                    Text("GameMaker 8.0 / 8.1 / 8.2 (gm8runner)")
                    Text("Motor GameMaker 8: " + tpl.gm8Engine)
                    OutlinedButton(onClick = { pickGm8.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }, enabled = !tpl.gm8Busy) {
                        Text(if (tpl.gm8Busy) "Procesando motor GameMaker 8…" else "Importar APK de gm8runner")
                    }
                    OutlinedButton(onClick = vm::downloadGm8Engine, enabled = !tpl.gm8Busy, modifier = Modifier.fillMaxWidth()) {
                        Text(if (tpl.gm8Busy) "Descargando motor GameMaker 8…" else "Descargar motor GameMaker 8 (gm8runner)")
                    }
                    tpl.gm8Msg?.let { Text(it) }

                    Text("GameMaker: Studio / GameMaker 2 (gmrunner)")
                    Text("Motor GameMaker: Studio: " + tpl.gmStudioEngine)
                    Text("Sirve para juegos con data.win (GameMaker: Studio 1.4 y GameMaker 2 / 2.3+; no YYC).", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { pickGmStudio.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }, enabled = !tpl.gmStudioBusy) {
                        Text(if (tpl.gmStudioBusy) "Procesando motor GameMaker: Studio…" else "Importar APK de gmrunner")
                    }
                    OutlinedButton(onClick = vm::downloadGmStudioEngine, enabled = !tpl.gmStudioBusy, modifier = Modifier.fillMaxWidth()) {
                        Text(if (tpl.gmStudioBusy) "Descargando motor GameMaker: Studio…" else "Descargar motor GameMaker: Studio (gmrunner)")
                    }
                    tpl.gmStudioMsg?.let { Text(it) }
                }

                Panel {
                    Button(onClick = { pickDir.launch(null) }) { Text("Carpeta de juego PC (con su .exe)") }
                    Button(onClick = { pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) { Text("ZIP de juego PC (.zip)") }
                    Button(onClick = { pickApk.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }) { Text("APK de Android (Mono o IL2CPP)") }
                    s.treeUri?.let { Text((if (s.sourceIsApk) "APK: " else if (s.sourceIsZip) "ZIP: " else "Carpeta: ") + (it.lastPathSegment ?: it.toString())) }
                    Text("Archivos extra (traducciones, mods)")
                    Text("Se fusionan en la raíz del juego y reemplazan los archivos con el mismo nombre.", style = MaterialTheme.typography.bodySmall)
                    Text("Ruta según el motor: Ren'Py relativo a game/; RPG Maker a la raíz; web a la carpeta de index.html; Unity a *_Data; WOLF a la raíz del juego.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickExtraDir.launch(null) }) { Text("Carpeta extra") }
                        OutlinedButton(onClick = { pickExtraZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) { Text("ZIP extra") }
                    }
                    s.extraUri?.let {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text((if (s.extraIsZip) "Extra ZIP: " else "Extra carpeta: ") + (it.lastPathSegment ?: it.toString()), Modifier.weight(1f))
                            TextButton(onClick = vm::clearExtra) { Text("Quitar") }
                        }
                    }
                    OutlinedTextField(s.name, vm::setName, label = { Text("Nombre") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(s.pkg, vm::setPkg, label = { Text("Paquete") }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { pickIcon.launch("image/*") }) { Text(if (s.iconUri == null) "Elegir icono" else "Icono ✓") }
                    Text("Calidad gráfica")
                    SingleChoiceSegmentedButtonRow {
                        Quality.entries.forEachIndexed { i, q -> SegmentedButton(s.quality == q, { vm.setQuality(q) }, SegmentedButtonDefaults.itemShape(i, Quality.entries.size)) { Text(q.name) } }
                    }
                    GpuCard(s, vm)
                    Text("Controles por defecto (arrastra). Dentro del juego creado tendrás un menú ⚙ para modificarlos. En GameMaker 8 se convierten al mando de gm8runner y se editan con su píldora superior; en GameMaker: Studio usa el menú del motor.")
                    ButtonEditor(s, vm)
                    if (s.running) { LinearProgressIndicator(progress = { s.pct / 100f }, Modifier.fillMaxWidth()); Text("${s.pct}% · ${s.msg}") }
                    s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Text("Espacio libre: " + Storage.fmt(s.freeBytes), style = MaterialTheme.typography.bodySmall)
                    Button(onClick = vm::start, modifier = Modifier.fillMaxWidth()) { Text("Crear APK") }
                    s.note?.let { Text(it) }
                    if (s.apk != null) Button(onClick = vm::install, modifier = Modifier.fillMaxWidth()) { Text("Instalar") }
                }
                if (s.queue.isNotEmpty()) QueuePanel(s, vm)
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun QueuePanel(s: UiState, vm: PortViewModel) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Cola de builds", Modifier.weight(1f))
            TextButton(onClick = vm::clearFinishedJobs) { Text("Limpiar terminados") }
        }
        Text("Los builds se hacen en orden aunque cierres la app.", style = MaterialTheme.typography.bodySmall)
        s.queue.forEach { j ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(j.name + " · " + j.pkg, style = MaterialTheme.typography.bodyMedium)
                Text(jobLabel(j) + (if (j.state == "RUNNING" && j.msg.isNotEmpty()) " · " + j.msg else ""))
                j.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                j.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (j.state == "DONE" && j.apk != null) TextButton(onClick = { vm.installJob(j) }) { Text("Instalar") }
                    TextButton(onClick = { vm.shareLog(j) }) { Text("Compartir registro") }
                    if (j.state != "QUEUED" && j.state != "RUNNING") TextButton(onClick = { vm.removeJob(j.id) }) { Text("Quitar") }
                }
            }
            HorizontalDivider()
        }
    }
}

private fun jobLabel(j: BuildJob): String = when (j.state) {
    "QUEUED" -> "En cola"
    "RUNNING" -> "Creando… ${j.pct}%"
    "DONE" -> "Listo"
    "FAILED" -> "Error"
    "CANCELLED" -> "Cancelado"
    else -> j.state
}

/** Tarjeta de rendimiento: GPU del teléfono, su nivel y la calidad aconsejada. */
@Composable
private fun GpuCard(s: UiState, vm: PortViewModel) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Rendimiento del teléfono", style = MaterialTheme.typography.titleSmall)
            Text("GPU: " + (s.gpu ?: "no se pudo leer"), style = MaterialTheme.typography.bodySmall)
            Text("Nivel: " + GpuProfile.tierLabel(s.gpuTier), style = MaterialTheme.typography.bodySmall)
            Text("Calidad recomendada: " + s.recQuality.name + if (s.quality == s.recQuality) " (en uso)" else "",
                style = MaterialTheme.typography.bodySmall)
            if (s.quality != s.recQuality) TextButton(onClick = { vm.setQuality(s.recQuality) }) { Text("Usar recomendada") }
        }
    }
}

/** Tarjeta semitransparente: mantiene legible el texto sobre cualquier imagen de fondo. */
@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun ButtonEditor(s: UiState, vm: PortViewModel) {
    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF222222))) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        s.buttons.forEachIndexed { i, b ->
            var px by remember(b) { mutableFloatStateOf(b.x * w) }; var py by remember(b) { mutableFloatStateOf(b.y * h) }
            Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(px.toInt(), py.toInt()) }.size(44.dp).clip(CircleShape).background(Color(0xAAFFFFFF))
                .pointerInput(i) { detectDragGestures(onDragEnd = { vm.moveButton(i, px / w, py / h) }) { c, d -> c.consume(); px = (px + d.x).coerceIn(0f, w - 130f); py = (py + d.y).coerceIn(0f, h - 130f) } },
                contentAlignment = Alignment.Center) { Text(b.label, color = Color.Black) }
        }
    }
}
