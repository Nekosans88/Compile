package com.example.unityport.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.example.unityport.core.*
import com.example.unityport.detector.EngineDetector
import com.example.unityport.detector.GameEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

class PortWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    companion object {
        const val TAG = "port_job"; const val JOB_TAG = "port_job_"; const val QUEUE = "port_queue"
        const val KEY_ID = "jobId"; const val KEY_CFG = "cfg"; const val KEY_PCT = "pct"; const val KEY_MSG = "msg"; const val KEY_APK = "apk"; const val KEY_NOTE = "note"; const val KEY_ERR = "err"
        fun request(cfgJson: String, jobId: String) = OneTimeWorkRequestBuilder<PortWorker>()
            .setInputData(workDataOf(KEY_CFG to cfgJson, KEY_ID to jobId))
            .addTag(TAG).addTag(JOB_TAG + jobId)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
    }

    override suspend fun getForegroundInfo() = foreground(0, "Iniciando…")

    private fun foreground(pct: Int, msg: String): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel("port", "Port", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, "port").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Creando APK").setContentText(msg).setProgress(100, pct, false).setOngoing(true).build()
        return if (android.os.Build.VERSION.SDK_INT >= 29)
            ForegroundInfo(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(1, n)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val jobId = inputData.getString(KEY_ID).orEmpty()
        fun log(line: String) { if (jobId.isNotEmpty()) BuildLog.append(ctx, jobId, line) }
        fun finish(apk: File, note: String? = null): Result {
            log("APK listo: ${apk.path}" + (note?.let { " ($it)" } ?: ""))
            if (jobId.isNotEmpty()) BuildQueue.update(ctx, jobId) {
                it.copy(state = "DONE", pct = 100, msg = "Listo", apk = apk.path, note = note, error = null, finishedAt = System.currentTimeMillis())
            }
            return Result.success(note?.let { workDataOf(KEY_APK to apk.path, KEY_NOTE to it) } ?: workDataOf(KEY_APK to apk.path))
        }
        try {
            val cfg = Json.decodeFromString<PortConfig>(inputData.getString(KEY_CFG)!!)
            if (jobId.isNotEmpty()) {
                BuildQueue.update(ctx, jobId) { it.copy(state = "RUNNING", pct = 0, msg = "Iniciando", error = null) }
                BuildLog.start(ctx, jobId,
                    "Registro de build de ${cfg.appName} (${cfg.packageName})\nInicio: ${BuildLog.stamp()}\n" +
                        "Fuente: ${if (cfg.sourceIsApk) "APK" else if (cfg.sourceIsZip) "ZIP" else "carpeta"}" +
                        " · Calidad pedida: ${cfg.quality.name}" +
                        (if (cfg.extraUri != null) " · Extra: ${if (cfg.extraIsZip) "ZIP" else "carpeta"}" else ""))
            }
            val qcfg = cfg.copy(quality = MemoryGuard.recommend(ctx, cfg.quality))
            setProgress(workDataOf(KEY_PCT to 2, KEY_MSG to "Analizando juego"))
            val an = UnityAnalyzer(ctx)
            var lastMsg = ""
            val progress = { pct: Int, msg: String ->
                if (msg != lastMsg) { lastMsg = msg; log("$pct% · $msg") }
                if (jobId.isNotEmpty()) BuildQueue.update(ctx, jobId) { if (it.state == "RUNNING") it.copy(pct = pct, msg = msg) else it }
                setForegroundAsync(foreground(pct, msg)); setProgressAsync(workDataOf(KEY_PCT to pct, KEY_MSG to msg)); Unit
            }
            if (qcfg.quality != cfg.quality) progress(3, "Calidad ajustada a ${qcfg.quality.name} por la memoria del teléfono")
            val uri = Uri.parse(cfg.gameTreeUri)
            Storage.requireSpaceFor(ctx, uri)
            val apk = if (cfg.sourceIsApk) {
                val info = an.analyzeApk(uri)
                require(info.backend != Backend.UNKNOWN) { "El APK no parece de Unity (sin Mono ni IL2CPP)" }
                require(info.hasArm64) { "El APK no trae librerías para este teléfono (${Abi.primary})." }
                if (info.backend == Backend.IL2CPP) require(info.metadataVersion != null) {
                    "global-metadata.dat ausente, cifrado o con formato no estándar (protección anti-mod)."
                }
                ApkRepacker(ctx, qcfg).build(progress)
            } else {
                val web = WebGameBuilder(ctx, qcfg)
                val webKind = web.probe()
                if (webKind != null) {
                    progress(3, "Juego web detectado: ${webKind.label}")
                    web.build(progress)
                } else {
                val unsupported = web.unsupportedEngine()
                web.release()
                val detected = detectGameEngine(ctx, qcfg, uri)
                // Motor detectado por nombres o firmas; si no, se usa el aviso por nombres de WebGameBuilder.
                val engine = when {
                    detected != GameEngine.UNKNOWN && detected != GameEngine.HTML5 -> detected
                    unsupported != null && unsupported.contains("Ren'Py") -> GameEngine.RENPY
                    unsupported != null && unsupported.contains("RGSS") -> GameEngine.RGSS
                    unsupported != null && unsupported.contains("WOLF", ignoreCase = true) -> GameEngine.WOLF_RPG
                    unsupported != null && unsupported.contains("GameMaker") -> GameEngine.GAMEMAKER_STUDIO
                    else -> null
                }
                if (detected.isGameMaker8) {
                    progress(3, "${detected.label} detectado: creando APK con el motor gm8runner")
                    val gb = GameMakerApkBuilder(ctx, qcfg)
                    val gm8Apk = gb.build(progress)
                    return@withContext finish(gm8Apk, gb.warning)
                }
                if (engine == GameEngine.GAMEMAKER_STUDIO) {
                    progress(3, "${detected.label} detectado: creando APK con el motor gmrunner")
                    val gb = GmStudioApkBuilder(ctx, qcfg)
                    val studioApk = gb.build(progress)
                    return@withContext finish(studioApk, gb.warning)
                }
                if (engine == GameEngine.RENPY) {
                    progress(3, "Ren'Py detectado: creando APK con la plantilla del motor")
                    val rb = RenpyApkBuilder(ctx, qcfg)
                    val renpyApk = rb.build(progress)
                    return@withContext finish(renpyApk, rb.warning)
                }
                if (engine == GameEngine.RGSS) {
                    progress(3, "RPG Maker XP/VX/VX Ace detectado: creando APK con motor mkxp-z")
                    val rb = RgssApkBuilder(ctx, qcfg)
                    val rgssApk = rb.build(progress)
                    return@withContext finish(rgssApk, rb.warning)
                }
                if (engine == GameEngine.WOLF_RPG) {
                    val useWolfrium = WolfRpgApkBuilder.importedEngine(ctx).exists()
                    if (useWolfrium) {
                        progress(3, "WOLF RPG detectado: creando APK con motor Wolfrium")
                        val rb = WolfRpgApkBuilder(ctx, qcfg)
                        val wolfApk = rb.build(progress)
                        return@withContext finish(wolfApk, rb.warning)
                    }
                    progress(3, "WOLF RPG detectado: creando APK con motor EasyWolf")
                    val rb = EasyWolfApkBuilder(ctx, qcfg)
                    val wolfApk = rb.build(progress)
                    return@withContext finish(wolfApk, rb.warning)
                }
                if (engine != null) error("Este juego parece ser de ${engine.label}. La app todavía no soporta ese motor.")
                unsupported?.let { error("Este juego parece ser de $it. La app todavía no soporta ese motor.") }
                val info = if (cfg.sourceIsZip) an.analyzeZip(uri) else an.analyze(uri)
                info.exeName?.let { progress(3, "Ejecutable detectado: $it (no se incluye en el APK)") }
                require(info.backend != Backend.UNKNOWN) { "No se detectó Mono ni IL2CPP" }
                require(info.backend != Backend.IL2CPP) {
                    "IL2CPP de PC: GameAssembly.dll es código x86-64 ya compilado y no puede ejecutarse en ARM64. " +
                    "Opciones: recompilar desde el proyecto Unity original o usar la versión de Android del juego (modo APK)."
                }
                TemplateStore.ensure(ctx, info, progress)
                ApkPackager(ctx, qcfg, info).build(progress)
                }
            }
            finish(apk)
        } catch (e: CancellationException) {
            log("Cancelado")
            if (jobId.isNotEmpty()) BuildQueue.update(ctx, jobId) {
                it.copy(state = "CANCELLED", error = "Cancelado", finishedAt = System.currentTimeMillis())
            }
            throw e
        } catch (e: Throwable) {
            val noSpace = Storage.isNoSpace(e)
            val msg = if (noSpace) "No hay espacio suficiente en el teléfono. Libera espacio e inténtalo otra vez." else (e.message ?: e.toString())
            log("ERROR: ${e.message ?: e.toString()}")
            if (noSpace) log("Sin espacio libre: libera archivos e inténtalo otra vez.")
            if (jobId.isNotEmpty()) BuildQueue.update(ctx, jobId) { it.copy(state = "FAILED", error = msg, finishedAt = System.currentTimeMillis()) }
            Result.failure(workDataOf(KEY_ERR to msg))
        }
    }

    /** Detecta el motor del juego: primero por todos los nombres de archivo, luego por firmas binarias. */
    private fun detectGameEngine(ctx: Context, cfg: PortConfig, uri: Uri): GameEngine {
        return try {
            if (cfg.sourceIsZip) detectFromZip(ctx, uri) else detectFromFolder(ctx, uri)
        } catch (e: Throwable) {
            GameEngine.UNKNOWN
        }
    }

    private fun detectFromZip(ctx: Context, uri: Uri): GameEngine {
        val tmp = File(ctx.cacheDir, "detect_src_${System.nanoTime()}.zip")
        ctx.contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            ?: return GameEngine.UNKNOWN
        try {
            java.util.zip.ZipFile(tmp).use { zf ->
                val entries = zf.entries().asSequence().filter { !it.isDirectory }.toList()
                val names = entries.map { it.name.replace('\\', '/') }
                val byName = EngineDetector.detectFromNames(names)
                if (byName != GameEngine.UNKNOWN && byName != GameEngine.HTML5) return byName
                val candidates = entries
                    .filter { EngineDetector.isBinaryCandidate(it.name) }
                    .sortedWith(compareBy<java.util.zip.ZipEntry> { EngineDetector.candidatePriority(it.name) }
                        .thenByDescending { it.size })
                    .take(12)
                for (e in candidates) {
                    val base = e.name.replace('\\', '/').substringAfterLast('/')
                    val engine = zf.getInputStream(e).use { s -> EngineDetector.detectFromStream(s, base) }
                    if (engine != GameEngine.UNKNOWN) return engine
                }
            }
            return GameEngine.UNKNOWN
        } finally {
            tmp.delete()
        }
    }

    private fun detectFromFolder(ctx: Context, uri: Uri): GameEngine {
        val root = DocumentFile.fromTreeUri(ctx, uri) ?: return GameEngine.UNKNOWN
        val names = ArrayList<String>()
        val candidates = ArrayList<DocumentFile>()
        fun walk(d: DocumentFile, rel: String, depth: Int) {
            if (depth > 10 || names.size >= 20000) return
            for (f in d.listFiles()) {
                val name = f.name ?: continue
                val r = if (rel.isEmpty()) name else "$rel/$name"
                if (f.isDirectory) walk(f, r, depth + 1)
                else {
                    names += r
                    if (EngineDetector.isBinaryCandidate(name) && candidates.size < 80) candidates += f
                    if (names.size >= 20000) return
                }
            }
        }
        walk(root, "", 0)
        val byName = EngineDetector.detectFromNames(names)
        if (byName != GameEngine.UNKNOWN && byName != GameEngine.HTML5) return byName
        val ordered = candidates
            .sortedWith(compareBy<DocumentFile> { EngineDetector.candidatePriority(it.name ?: "") }
                .thenByDescending { it.length() })
            .take(12)
        for (f in ordered) {
            val engine = ctx.contentResolver.openInputStream(f.uri)?.use { s ->
                EngineDetector.detectFromStream(s, f.name ?: "")
            } ?: continue
            if (engine != GameEngine.UNKNOWN) return engine
        }
        return GameEngine.UNKNOWN
    }
}
