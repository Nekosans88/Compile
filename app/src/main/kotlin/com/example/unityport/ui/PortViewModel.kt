package com.example.unityport.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.unityport.core.*
import com.example.unityport.work.PortWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

data class UiState(
    val treeUri: Uri? = null, val pkg: String = "com.port.mygame", val name: String = "My Game",
    val iconUri: Uri? = null, val quality: Quality = Quality.MEDIUM,
    val buttons: List<TouchButton> = PortConfig("", "", "").buttons,
    val sourceIsApk: Boolean = false, val sourceIsZip: Boolean = false,
    val extraUri: Uri? = null, val extraIsZip: Boolean = false,
    val running: Boolean = false, val pct: Int = 0, val msg: String = "", val error: String? = null, val note: String? = null, val apk: File? = null,
    val queue: List<BuildJob> = emptyList(), val freeBytes: Long = 0L,
    val gpu: String? = null, val gpuTier: Int = -1, val recQuality: Quality = Quality.MEDIUM
)

/** mode: 0 sistema, 1 oscuro, 2 claro. bgStamp = 0 si no hay fondo. */
data class Look(val mode: Int = 1, val bgStamp: Long = 0L, val dim: Float = 0.55f)

class PortViewModel(app: Application) : AndroidViewModel(app) {
    private val _s = MutableStateFlow(UiState()); val state = _s.asStateFlow()
    private val wm = WorkManager.getInstance(app)

    init {
        _s.update { it.copy(queue = BuildQueue.load(app), freeBytes = Storage.freeBytes(app)) }
        viewModelScope.launch {
            wm.getWorkInfosByTagFlow(PortWorker.TAG).collect { infos -> syncQueue(infos) }
        }
        // Tarjeta de rendimiento: nombre de la GPU, su nivel y la calidad aconsejada para este teléfono.
        viewModelScope.launch(Dispatchers.IO) {
            val gpu = GpuProfile.renderer()
            val tier = GpuProfile.tier(gpu)
            val rec = GpuProfile.qualityForTier(tier) ?: MemoryGuard.recommend(app, Quality.HIGH)
            _s.update { it.copy(gpu = gpu, gpuTier = tier, recQuality = rec) }
        }
    }

    /** Sincroniza la cola guardada con el estado real de WorkManager (sobrevive cierres de la app). */
    private fun syncQueue(infos: List<WorkInfo>) {
        val app = getApplication<Application>()
        val jobs = BuildQueue.load(app)
        val byId = infos.associateBy { w -> w.tags.firstOrNull { it.startsWith(PortWorker.JOB_TAG) }?.removePrefix(PortWorker.JOB_TAG).orEmpty() }
        var changed = false
        val updated = jobs.map { j ->
            val w = byId[j.id]
            if (w == null) {
                if (j.state == "QUEUED" || j.state == "RUNNING") {
                    changed = true
                    j.copy(state = "CANCELLED", error = "La tarea se interrumpió o se canceló.", finishedAt = System.currentTimeMillis())
                } else j
            } else when (w.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED ->
                    if (j.state != "QUEUED") { changed = true; j.copy(state = "QUEUED", pct = 0, msg = "En cola", error = null) } else j
                WorkInfo.State.RUNNING -> {
                    val pct = w.progress.getInt(PortWorker.KEY_PCT, j.pct)
                    val msg = w.progress.getString(PortWorker.KEY_MSG) ?: j.msg
                    if (j.state != "RUNNING" || j.pct != pct || j.msg != msg) { changed = true; j.copy(state = "RUNNING", pct = pct, msg = msg) } else j
                }
                WorkInfo.State.SUCCEEDED ->
                    if (j.state != "DONE") { changed = true; j.copy(state = "DONE", pct = 100, msg = "Listo", apk = w.outputData.getString(PortWorker.KEY_APK), note = w.outputData.getString(PortWorker.KEY_NOTE), error = null, finishedAt = System.currentTimeMillis()) } else j
                WorkInfo.State.FAILED ->
                    if (j.state != "FAILED") { changed = true; j.copy(state = "FAILED", error = w.outputData.getString(PortWorker.KEY_ERR) ?: "Error desconocido", finishedAt = System.currentTimeMillis()) } else j
                WorkInfo.State.CANCELLED ->
                    if (j.state != "CANCELLED") { changed = true; j.copy(state = "CANCELLED", error = "Cancelado", finishedAt = System.currentTimeMillis()) } else j
            }
        }
        if (changed) BuildQueue.save(app, updated)
        val activeInfos = infos.filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        val running = activeInfos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        val active = running ?: activeInfos.firstOrNull()
        val last = updated.lastOrNull()
        val latestDone = last?.takeIf { it.state == "DONE" }
        val newFail = last?.takeIf { j -> j.state == "FAILED" && jobs.firstOrNull { it.id == j.id }?.state != "FAILED" }
        _s.update { st ->
            st.copy(
                queue = updated,
                running = active != null,
                pct = if (running != null) running.progress.getInt(PortWorker.KEY_PCT, st.pct) else if (active != null) 0 else st.pct,
                msg = if (running != null) running.progress.getString(PortWorker.KEY_MSG) ?: st.msg else if (active != null) "En cola" else st.msg,
                apk = latestDone?.apk?.let { File(it) } ?: st.apk,
                note = if (latestDone != null) latestDone.note else st.note,
                error = newFail?.error ?: st.error,
                freeBytes = Storage.freeBytes(app)
            )
        }
    }

    private val prefs = app.getSharedPreferences("look", 0)
    private val _look = MutableStateFlow(Look(prefs.getInt("mode", 1), prefs.getLong("bg", 0L), prefs.getFloat("dim", 0.55f)))
    val look = _look.asStateFlow()
    fun setMode(m: Int) { prefs.edit().putInt("mode", m).apply(); _look.update { it.copy(mode = m) } }
    fun setDim(d: Float) = _look.update { it.copy(dim = d) }
    fun saveDim() = prefs.edit().putFloat("dim", _look.value.dim).apply()
    fun setBackground(u: Uri) { viewModelScope.launch(Dispatchers.IO) {
        if (Background.import(getApplication(), u)) {
            val t = System.currentTimeMillis(); prefs.edit().putLong("bg", t).apply(); _look.update { it.copy(bgStamp = t) }
        } else _s.update { it.copy(error = "No se pudo usar esa imagen") }
    } }
    fun clearBackground() { Background.clear(getApplication()); prefs.edit().putLong("bg", 0L).apply(); _look.update { it.copy(bgStamp = 0L) } }

    data class TplState(
        val list: List<String> = emptyList(), val useInstalled: Boolean = true, val useRemote: Boolean = true,
        val close: Boolean = false, val url: String = TemplateStore.DEFAULT_URL, val msg: String? = null, val busy: Boolean = false,
        val found: List<InstalledTemplate>? = null, val searching: Boolean = false, val searchMsg: String? = null,
        val renpy: List<String> = emptyList(), val renpyInstalled: Boolean = true, val renpyBusy: Boolean = false,
        val renpyRemote: Boolean = true, val renpyMsg: String? = null, val renpyFound: List<InstalledRenpy>? = null, val renpySearching: Boolean = false,
        val rtp: String = "", val engine: String = "", val wolfEngine: String = "", val easyWolf: String = "",
        val gm8Engine: String = "", val gm8Busy: Boolean = false, val gm8Msg: String? = null,
        val gmStudioEngine: String = "", val gmStudioBusy: Boolean = false, val gmStudioMsg: String? = null
    )
    private val tprefs = app.getSharedPreferences("templates", 0)
    private val _tpl = MutableStateFlow(TplState(
        list = TemplateStore.list(app), useInstalled = tprefs.getBoolean("installed", true),
        useRemote = tprefs.getBoolean("remote", true), close = tprefs.getBoolean("close", false),
        url = tprefs.getString("url", TemplateStore.DEFAULT_URL) ?: TemplateStore.DEFAULT_URL,
        renpy = RenpyTemplateStore.list(app), renpyInstalled = tprefs.getBoolean("renpy_installed", true),
        renpyRemote = tprefs.getBoolean("renpy_remote", true),
        rtp = tprefs.getString("rtp_uri", null)?.let { Uri.parse(it).lastPathSegment ?: it } ?: "",
        engine = RgssApkBuilder.describeEngine(app),
        wolfEngine = WolfRpgApkBuilder.describeEngine(app),
        easyWolf = EasyWolfApkBuilder.describeEngine(app),
        gm8Engine = Gm8TemplateStore.describeEngine(app),
        gmStudioEngine = GmStudioTemplateStore.describeEngine(app)))
    val tpl = _tpl.asStateFlow()
    fun setUseInstalled(v: Boolean) { tprefs.edit().putBoolean("installed", v).apply(); _tpl.update { it.copy(useInstalled = v) } }
    fun setUseRemote(v: Boolean) { tprefs.edit().putBoolean("remote", v).apply(); _tpl.update { it.copy(useRemote = v) } }
    fun setClose(v: Boolean) { tprefs.edit().putBoolean("close", v).apply(); _tpl.update { it.copy(close = v) } }
    fun setTplUrl(v: String) { tprefs.edit().putString("url", v).apply(); _tpl.update { it.copy(url = v) } }
    fun deleteTemplate(name: String) {
        File(TemplateStore.dir(getApplication()), name).delete()
        _tpl.update { it.copy(list = TemplateStore.list(getApplication())) }
    }
    fun importTemplate(u: Uri) {
        _tpl.update { it.copy(busy = true, msg = "Analizando el APK…") }
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching { TemplateStore.importFromUri(getApplication(), u) }
            _tpl.update { st -> st.copy(busy = false, list = TemplateStore.list(getApplication()),
                msg = r.fold({ "Plantilla guardada: ${it.version} (${it.backend.name.lowercase()})" }, { "No se pudo importar: ${it.message}" })) }
        }
    }

    /** Busca apps Unity instaladas compatibles con la versión del juego elegido y las muestra para elegir una. */
    fun searchInstalledTemplates() {
        val s = _s.value
        val uri = s.treeUri
        if (uri == null) {
            _tpl.update { it.copy(found = null, searching = false, searchMsg = "Elegí primero el juego para saber qué versión de Unity necesita.") }
            return
        }
        if (s.sourceIsApk) {
            _tpl.update { it.copy(found = null, searching = false, searchMsg = "El modo APK no necesita plantilla: usa el motor del propio APK.") }
            return
        }
        _tpl.update { it.copy(found = null, searching = true, searchMsg = "Buscando apps Unity instaladas compatibles…") }
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val r = runCatching {
                val an = UnityAnalyzer(app)
                val info = if (s.sourceIsZip) an.analyzeZip(uri) else an.analyze(uri)
                require(info.backend != Backend.IL2CPP) { "Los juegos de PC con IL2CPP no usan plantilla: hay que recompilarlos para Android." }
                info to TemplateStore.findInstalled(app, info, tprefs.getBoolean("close", false))
            }
            _tpl.update { st -> r.fold({ (info, apps) ->
                st.copy(searching = false, found = apps, searchMsg = if (apps.isEmpty())
                    "No hay ninguna app Unity instalada compatible con Unity ${info.unityVersion} (${info.backend.name.lowercase()}). " +
                        "Instala una app hecha con Unity ${info.unityVersion} o importa un APK de Unity de esa versión." else null)
            }, { err -> st.copy(searching = false, found = null, searchMsg = "No se pudo buscar: ${err.message}") }) }
        }
    }

    /** Crea la plantilla con el runtime de la app instalada que el usuario eligió. */
    fun useInstalledTemplate(app: InstalledTemplate) {
        val s = _s.value
        val uri = s.treeUri
        _tpl.update { it.copy(busy = true, msg = "Copiando plantilla de ${app.label}…") }
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val r = runCatching {
                require(uri != null) { "Elegí primero el juego" }
                val an = UnityAnalyzer(ctx)
                val info = if (s.sourceIsZip) an.analyzeZip(uri) else an.analyze(uri)
                TemplateStore.importFromPackage(ctx, app.packageName, info, { _, _ -> })
            }
            _tpl.update { st -> st.copy(busy = false, list = TemplateStore.list(ctx),
                msg = r.fold({ "Plantilla guardada: ${it.version} (${it.backend.name.lowercase()})" }, { "No se pudo usar ${app.label}: ${it.message}" })) }
        }
    }

    fun setTree(u: Uri) = _s.update { it.copy(treeUri = u, sourceIsApk = false, sourceIsZip = false) }
    fun setApk(u: Uri) = _s.update { it.copy(treeUri = u, sourceIsApk = true, sourceIsZip = false) }
    fun setZip(u: Uri) = _s.update { it.copy(treeUri = u, sourceIsApk = false, sourceIsZip = true) }
    fun setExtraDir(u: Uri) = _s.update { it.copy(extraUri = u, extraIsZip = false) }
    fun setExtraZip(u: Uri) = _s.update { it.copy(extraUri = u, extraIsZip = true) }
    fun clearExtra() = _s.update { it.copy(extraUri = null, extraIsZip = false) }
    fun setPkg(v: String) = _s.update { it.copy(pkg = v) }
    fun setName(v: String) = _s.update { it.copy(name = v) }
    fun setIcon(u: Uri?) = _s.update { it.copy(iconUri = u) }
    fun setQuality(q: Quality) = _s.update { it.copy(quality = q) }
    fun moveButton(i: Int, x: Float, y: Float) = _s.update { s -> s.copy(buttons = s.buttons.toMutableList().also { it[i] = it[i].copy(x = x, y = y) }) }
    fun addButton(label: String, key: String) = _s.update { it.copy(buttons = it.buttons + TouchButton(label, key, 0.5f, 0.5f)) }

    fun importRenpyTemplate(u: Uri) {
        _tpl.update { it.copy(renpyBusy = true, renpyMsg = "Analizando la plantilla Ren'Py…") }
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val r = runCatching { RenpyTemplateStore.importFromUri(app, u) }
            _tpl.update { st -> st.copy(renpyBusy = false, renpy = RenpyTemplateStore.list(app),
                renpyMsg = r.fold({ "Plantilla Ren'Py guardada: ${it.version ?: "versión desconocida"}" },
                    { "No se pudo importar: ${it.message}" })) }
        }
    }
    fun deleteRenpyTemplate(name: String) {
        File(RenpyTemplateStore.dir(getApplication()), name).delete()
        _tpl.update { it.copy(renpy = RenpyTemplateStore.list(getApplication())) }
    }
    fun setRenpyInstalled(v: Boolean) {
        tprefs.edit().putBoolean("renpy_installed", v).apply()
        _tpl.update { it.copy(renpyInstalled = v) }
    }
    fun setRenpyRemote(v: Boolean) {
        tprefs.edit().putBoolean("renpy_remote", v).apply()
        _tpl.update { it.copy(renpyRemote = v) }
    }
    fun downloadRenpyTemplate() {
        _tpl.update { it.copy(renpyBusy = true, renpyMsg = "Descargando plantilla Ren'Py…") }
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val r = runCatching {
                RenpyTemplateStore.download(app, RenpyTemplateStore.BASE_VERSIONS.first(), { _, _ -> })
            }
            _tpl.update { st -> st.copy(renpyBusy = false, renpy = RenpyTemplateStore.list(app),
                renpyMsg = r.fold({ "Plantilla Ren'Py guardada: ${it.version ?: "versión desconocida"}" },
                    { "No se pudo descargar: ${it.message}" })) }
        }
    }
    fun searchRenpyTemplates() {
        _tpl.update { it.copy(renpyFound = null, renpySearching = true,
            renpyMsg = "Buscando apps Ren'Py instaladas…") }
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val r = runCatching { RenpyTemplateStore.findInstalled(app) }
            _tpl.update { st -> r.fold({ found -> st.copy(renpySearching = false, renpyFound = found,
                renpyMsg = if (found.isEmpty()) "No hay apps Ren'Py instaladas que sirvan de plantilla." else null) },
                { e -> st.copy(renpySearching = false, renpyFound = null, renpyMsg = "No se pudo buscar: ${e.message}") }) }
        }
    }
    fun useInstalledRenpy(appItem: InstalledRenpy) {
        _tpl.update { it.copy(renpyBusy = true, renpyMsg = "Copiando la plantilla de ${appItem.label}…") }
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val r = runCatching { RenpyTemplateStore.importFromPackage(app, appItem.packageName) }
            _tpl.update { st -> st.copy(renpyBusy = false, renpy = RenpyTemplateStore.list(app),
                renpyMsg = r.fold({ "Plantilla Ren'Py guardada: ${it.version ?: "versión desconocida"}" },
                    { "No se pudo usar ${appItem.label}: ${it.message}" })) }
        }
    }

    fun setRtp(u: Uri) {
        runCatching { getApplication<Application>().contentResolver.takePersistableUriPermission(u, 1) }
        tprefs.edit().putString("rtp_uri", u.toString()).apply()
        _tpl.update { it.copy(rtp = u.lastPathSegment ?: u.toString()) }
    }
    fun clearRtp() { tprefs.edit().remove("rtp_uri").apply(); _tpl.update { it.copy(rtp = "") } }

    fun importEngine(u: Uri) {
        val app = getApplication<Application>()
        _tpl.update { it.copy(engine = "importando…") }
        viewModelScope.launch(Dispatchers.IO) {
            val dst = RgssApkBuilder.importedEngine(app)
            dst.parentFile?.mkdirs()
            val ok = runCatching {
                app.contentResolver.openInputStream(u)!!.use { i -> dst.outputStream().use { i.copyTo(it) } }
                RgssApkBuilder.validate(dst)
            }.getOrDefault(false)
            if (!ok) dst.delete()
            _tpl.update { it.copy(engine = if (ok) RgssApkBuilder.describeEngine(app) else "APK no válido (¿es mkxp-z Reworked?)") }
        }
    }

    fun importWolfEngine(u: Uri) {
        val app = getApplication<Application>()
        _tpl.update { it.copy(wolfEngine = "importando…") }
        viewModelScope.launch(Dispatchers.IO) {
            val dst = WolfRpgApkBuilder.importedEngine(app)
            dst.parentFile?.mkdirs()
            val ok = runCatching {
                app.contentResolver.openInputStream(u)!!.use { i -> dst.outputStream().use { i.copyTo(it) } }
                WolfRpgApkBuilder.validate(dst)
            }.getOrDefault(false)
            if (!ok) dst.delete()
            _tpl.update { it.copy(wolfEngine = if (ok) WolfRpgApkBuilder.describeEngine(app) else "APK no válido (¿es Wolfrium?)") }
        }
    }

    fun importGm8Engine(u: Uri) {
        val app = getApplication<Application>()
        _tpl.update { it.copy(gm8Busy = true, gm8Msg = "Analizando el motor GameMaker 8…") }
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching { Gm8TemplateStore.importFromUri(app, u) }
            _tpl.update { st -> st.copy(gm8Busy = false, gm8Engine = Gm8TemplateStore.describeEngine(app),
                gm8Msg = r.fold({ "Motor GameMaker 8 guardado." }, { "No se pudo importar: ${it.message}" })) }
        }
    }

    fun downloadGm8Engine() {
        val app = getApplication<Application>()
        _tpl.update { it.copy(gm8Busy = true, gm8Msg = "Descargando motor GameMaker 8…") }
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching { Gm8TemplateStore.download(app) { _, _ -> } }
            _tpl.update { st -> st.copy(gm8Busy = false, gm8Engine = Gm8TemplateStore.describeEngine(app),
                gm8Msg = r.fold({ "Motor GameMaker 8 guardado." }, { "No se pudo descargar: ${it.message}" })) }
        }
    }

    fun importGmStudioEngine(u: Uri) {
        val app = getApplication<Application>()
        _tpl.update { it.copy(gmStudioBusy = true, gmStudioMsg = "Analizando el motor GameMaker: Studio…") }
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching { GmStudioTemplateStore.importFromUri(app, u) }
            _tpl.update { st -> st.copy(gmStudioBusy = false, gmStudioEngine = GmStudioTemplateStore.describeEngine(app),
                gmStudioMsg = r.fold({ "Motor GameMaker: Studio guardado." }, { "No se pudo importar: ${it.message}" })) }
        }
    }

    fun downloadGmStudioEngine() {
        val app = getApplication<Application>()
        _tpl.update { it.copy(gmStudioBusy = true, gmStudioMsg = "Descargando motor GameMaker: Studio…") }
        viewModelScope.launch(Dispatchers.IO) {
            val r = runCatching { GmStudioTemplateStore.download(app) { _, _ -> } }
            _tpl.update { st -> st.copy(gmStudioBusy = false, gmStudioEngine = GmStudioTemplateStore.describeEngine(app),
                gmStudioMsg = r.fold({ "Motor GameMaker: Studio guardado." }, { "No se pudo descargar: ${it.message}" })) }
        }
    }

    fun start() {
        val app = getApplication<Application>()
        val s = _s.value
        val validPkg = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$").matches(s.pkg)
        if (s.treeUri == null || !validPkg) { _s.update { it.copy(error = "Carpeta o paquete inválido") }; return }
        Storage.spaceMessage(app, s.treeUri)?.let { warn ->
            _s.update { it.copy(error = warn, freeBytes = Storage.freeBytes(app)) }
            return
        }
        val cfg = PortConfig(gameTreeUri = s.treeUri.toString(), packageName = s.pkg, appName = s.name, iconUri = s.iconUri?.toString(),
            sourceIsApk = s.sourceIsApk, sourceIsZip = s.sourceIsZip, quality = s.quality, buttons = s.buttons,
            extraUri = s.extraUri?.toString(), extraIsZip = s.extraIsZip)
        val cfgJson = Json.encodeToString(PortConfig.serializer(), cfg)
        val job = BuildJob(id = UUID.randomUUID().toString(), cfgJson = cfgJson, name = s.name.ifBlank { s.pkg }, pkg = s.pkg)
        BuildQueue.add(app, job)
        val req = PortWorker.request(cfgJson, job.id)
        wm.beginUniqueWork(PortWorker.QUEUE, ExistingWorkPolicy.APPEND_OR_REPLACE, req).enqueue()
        _s.update { it.copy(error = null, apk = null, note = null, freeBytes = Storage.freeBytes(app), queue = BuildQueue.load(app)) }
    }
    fun install() = _s.value.apk?.let { ApkInstaller.install(getApplication(), it) }
    fun installJob(job: BuildJob) { job.apk?.let { ApkInstaller.install(getApplication(), File(it)) } }

    fun removeJob(id: String) {
        val app = getApplication<Application>()
        val job = _s.value.queue.firstOrNull { it.id == id } ?: return
        if (job.state == "QUEUED" || job.state == "RUNNING") return
        BuildQueue.remove(app, id)
        _s.update { it.copy(queue = BuildQueue.load(app)) }
    }

    fun clearFinishedJobs() {
        val app = getApplication<Application>()
        BuildQueue.clearFinished(app)
        _s.update { it.copy(queue = BuildQueue.load(app)) }
    }

    /** Exporta el registro del build y abre el menú de compartir de Android. */
    fun shareLog(job: BuildJob) {
        val app = getApplication<Application>()
        val f = BuildLog.export(app, job.id, job.name) ?: return
        val uri = FileProvider.getUriForFile(app, app.packageName + ".files", f)
        val i = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Registro de build: ${job.name}")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching {
            app.startActivity(Intent.createChooser(i, "Compartir registro").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
