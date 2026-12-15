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
        const val KEY_CFG = "cfg"; const val KEY_PCT = "pct"; const val KEY_MSG = "msg"; const val KEY_APK = "apk"; const val KEY_ERR = "err"
        fun request(cfgJson: String) = OneTimeWorkRequestBuilder<PortWorker>()
            .setInputData(workDataOf(KEY_CFG to cfgJson))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
    }

    override suspend fun getForegroundInfo() = foreground(0, "Iniciando…")

    private fun foreground(pct: Int, msg: String): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("port", "Port", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, "port").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Creando APK").setContentText(msg).setProgress(100, pct, false).setOngoing(true).build()
        return if (android.os.Build.VERSION.SDK_INT >= 29)
            ForegroundInfo(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(1, n)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val cfg = Json.decodeFromString<PortConfig>(inputData.getString(KEY_CFG)!!)
            setProgress(workDataOf(KEY_PCT to 2, KEY_MSG to "Analizando juego"))
            val info = UnityAnalyzer(applicationContext).analyze(Uri.parse(cfg.gameTreeUri))
            require(info.backend != Backend.UNKNOWN) { "No se detectó Mono ni IL2CPP" }
            require(info.backend != Backend.IL2CPP || info.buildTarget == 13) {
                "IL2CPP de PC: GameAssembly.dll es código x86-64 y no puede ejecutarse en ARM64. " +
                "Necesitas rebuild desde el proyecto Unity original."
            }
            val q = MemoryGuard.recommend(applicationContext, cfg.quality)
            val apk = ApkPackager(applicationContext, cfg.copy(quality = q), info).build { pct, msg ->
                setForegroundAsync(foreground(pct, msg)); setProgressAsync(workDataOf(KEY_PCT to pct, KEY_MSG to msg))
            }
            Result.success(workDataOf(KEY_APK to apk.path))
        } catch (e: Throwable) {
            Result.failure(workDataOf(KEY_ERR to (e.message ?: e.toString())))
        }
    }
}
