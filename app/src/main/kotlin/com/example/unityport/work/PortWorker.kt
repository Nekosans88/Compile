package com.example.unityport.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.example.unityport.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class PortWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    companion object {
        const val KEY_CFG = "cfg"; const val KEY_PCT = "pct"; const val KEY_MSG = "msg"; const val KEY_APK = "apk"; const val KEY_NOTE = "note"; const val KEY_ERR = "err"
        fun request(cfgJson: String) = OneTimeWorkRequestBuilder<PortWorker>()
            .setInputData(workDataOf(KEY_CFG to cfgJson))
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
        try {
            val cfg = Json.decodeFromString<PortConfig>(inputData.getString(KEY_CFG)!!)
            val qcfg = cfg.copy(quality = MemoryGuard.recommend(applicationContext, cfg.quality))
            setProgress(workDataOf(KEY_PCT to 2, KEY_MSG to "Analizando juego"))
            val an = UnityAnalyzer(applicationContext)
            val progress = { pct: Int, msg: String ->
                setForegroundAsync(foreground(pct, msg)); setProgressAsync(workDataOf(KEY_PCT to pct, KEY_MSG to msg)); Unit
            }
            if (qcfg.quality != cfg.quality) progress(3, "Calidad ajustada a ${qcfg.quality.name} por la memoria del teléfono")
            val uri = Uri.parse(cfg.gameTreeUri)
            val apk = if (cfg.sourceIsApk) {
                val info = an.analyzeApk(uri)
                require(info.backend != Backend.UNKNOWN) { "El APK no parece de Unity (sin Mono ni IL2CPP)" }
                require(info.hasArm64) { "El APK no trae librer\u00edas para este tel\u00e9fono (${Abi.primary})." }
                if (info.backend == Backend.IL2CPP) require(info.metadataVersion != null) {
                    "global-metadata.dat ausente, cifrado o con formato no est\u00e1ndar (protecci\u00f3n anti-mod)."
                }
                ApkRepacker(applicationContext, qcfg).build(progress)
            } else {
                val web = WebGameBuilder(applicationContext, qcfg)
                val webKind = web.probe()
                if (webKind != null) {
                    progress(3, "Juego web detectado: ${webKind.label}")
                    web.build(progress)
                } else {
                val unsupported = web.unsupportedEngine()
                web.release()
                if (unsupported != null && unsupported.contains("Ren'Py")) {
                    progress(3, "Ren'Py detectado: creando APK con la plantilla del motor")
                    val rb = RenpyApkBuilder(applicationContext, qcfg)
                    val renpyApk = rb.build(progress)
                    val out = rb.warning?.let { workDataOf(KEY_APK to renpyApk.path, KEY_NOTE to it) }
                        ?: workDataOf(KEY_APK to renpyApk.path)
                    return@withContext Result.success(out)
                }
                if (unsupported != null && unsupported.contains("RGSS")) {
                    progress(3, "RPG Maker XP/VX/VX Ace detectado: creando APK con motor mkxp-z")
                    val rb = RgssApkBuilder(applicationContext, qcfg)
                    val rgssApk = rb.build(progress)
                    val out = rb.warning?.let { workDataOf(KEY_APK to rgssApk.path, KEY_NOTE to it) }
                        ?: workDataOf(KEY_APK to rgssApk.path)
                    return@withContext Result.success(out)
                }
                if (unsupported != null && unsupported.contains("Wolf RPG")) {
                    val useWolfrium = WolfRpgApkBuilder.importedEngine(applicationContext).exists()
                    if (useWolfrium) {
                        progress(3, "WOLF RPG detectado: creando APK con motor Wolfrium")
                        val rb = WolfRpgApkBuilder(applicationContext, qcfg)
                        val wolfApk = rb.build(progress)
                        val out = rb.warning?.let { workDataOf(KEY_APK to wolfApk.path, KEY_NOTE to it) }
                            ?: workDataOf(KEY_APK to wolfApk.path)
                        return@withContext Result.success(out)
                    }
                    progress(3, "WOLF RPG detectado: creando APK con motor EasyWolf")
                    val rb = EasyWolfApkBuilder(applicationContext, qcfg)
                    val wolfApk = rb.build(progress)
                    val out = rb.warning?.let { workDataOf(KEY_APK to wolfApk.path, KEY_NOTE to it) }
                        ?: workDataOf(KEY_APK to wolfApk.path)
                    return@withContext Result.success(out)
                }
                unsupported?.let { error("Este juego parece ser de $it. La app todavía no soporta ese motor.") }
                val info = if (cfg.sourceIsZip) an.analyzeZip(uri) else an.analyze(uri)
                info.exeName?.let { progress(3, "Ejecutable detectado: $it (no se incluye en el APK)") }
                require(info.backend != Backend.UNKNOWN) { "No se detect\u00f3 Mono ni IL2CPP" }
                require(info.backend != Backend.IL2CPP) {
                    "IL2CPP de PC: GameAssembly.dll es c\u00f3digo x86-64 ya compilado y no puede ejecutarse en ARM64. " +
                    "Opciones: recompilar desde el proyecto Unity original o usar la versi\u00f3n de Android del juego (modo APK)."
                }
                TemplateStore.ensure(applicationContext, info, progress)
                ApkPackager(applicationContext, qcfg, info).build(progress)
                }
            }
            Result.success(workDataOf(KEY_APK to apk.path))
        } catch (e: Throwable) {
            Result.failure(workDataOf(KEY_ERR to (e.message ?: e.toString())))
        }
    }
}
