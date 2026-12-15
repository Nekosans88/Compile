package com.example.unityport.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.unityport.core.*
import com.example.unityport.work.PortWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File

data class UiState(
    val treeUri: Uri? = null, val pkg: String = "com.port.mygame", val name: String = "My Game",
    val iconUri: Uri? = null, val quality: Quality = Quality.MEDIUM,
    val buttons: List<TouchButton> = PortConfig("", "", "").buttons,
    val sourceIsApk: Boolean = false, val running: Boolean = false, val pct: Int = 0, val msg: String = "", val error: String? = null, val apk: File? = null
)

/** mode: 0 sistema, 1 oscuro, 2 claro. bgStamp = 0 si no hay fondo. */
data class Look(val mode: Int = 1, val bgStamp: Long = 0L, val dim: Float = 0.55f)

class PortViewModel(app: Application) : AndroidViewModel(app) {
    private val _s = MutableStateFlow(UiState()); val state = _s.asStateFlow()
    private val wm = WorkManager.getInstance(app)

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

    fun setTree(u: Uri) = _s.update { it.copy(treeUri = u, sourceIsApk = false) }
    fun setApk(u: Uri) = _s.update { it.copy(treeUri = u, sourceIsApk = true) }
    fun setPkg(v: String) = _s.update { it.copy(pkg = v) }
    fun setName(v: String) = _s.update { it.copy(name = v) }
    fun setIcon(u: Uri?) = _s.update { it.copy(iconUri = u) }
    fun setQuality(q: Quality) = _s.update { it.copy(quality = q) }
    fun moveButton(i: Int, x: Float, y: Float) = _s.update { s -> s.copy(buttons = s.buttons.toMutableList().also { it[i] = it[i].copy(x = x, y = y) }) }
    fun addButton(label: String, key: String) = _s.update { it.copy(buttons = it.buttons + TouchButton(label, key, 0.5f, 0.5f)) }

    fun start() {
        val s = _s.value
        val validPkg = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$").matches(s.pkg)
        if (s.treeUri == null || !validPkg) { _s.update { it.copy(error = "Carpeta o paquete inválido") }; return }
        val cfg = PortConfig(s.treeUri.toString(), s.pkg, s.name, s.iconUri?.toString(), s.sourceIsApk, s.quality, s.buttons)
        val req = PortWorker.request(Json.encodeToString(PortConfig.serializer(), cfg))
        wm.enqueue(req)
        _s.update { it.copy(running = true, error = null, apk = null, pct = 0) }
        viewModelScope.launch {
            wm.getWorkInfoByIdFlow(req.id).filterNotNull().collect { w ->
                when (w.state) {
                    WorkInfo.State.RUNNING -> _s.update { it.copy(pct = w.progress.getInt(PortWorker.KEY_PCT, it.pct), msg = w.progress.getString(PortWorker.KEY_MSG) ?: it.msg) }
                    WorkInfo.State.SUCCEEDED -> _s.update { it.copy(running = false, pct = 100, apk = File(w.outputData.getString(PortWorker.KEY_APK)!!)) }
                    WorkInfo.State.FAILED -> _s.update { it.copy(running = false, error = w.outputData.getString(PortWorker.KEY_ERR)) }
                    else -> {}
                }
            }
        }
    }
    fun install() = _s.value.apk?.let { ApkInstaller.install(getApplication(), it) }
}
