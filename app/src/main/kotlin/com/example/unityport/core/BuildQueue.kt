package com.example.unityport.core

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** Un pedido de build guardado en la cola del teléfono. state: QUEUED, RUNNING, DONE, FAILED, CANCELLED. */
@Serializable
data class BuildJob(
    val id: String,
    val cfgJson: String,
    val name: String,
    val pkg: String,
    val state: String = "QUEUED",
    val pct: Int = 0,
    val msg: String = "",
    val error: String? = null,
    val note: String? = null,
    val apk: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null
)

/** Cola persistente en filesDir/build_queue.json; sobrevive si se cierra la app. */
object BuildQueue {
    private const val FILE = "build_queue.json"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val ser = ListSerializer(BuildJob.serializer())

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    @Synchronized
    fun load(ctx: Context): List<BuildJob> = runCatching {
        val f = file(ctx)
        if (!f.exists()) emptyList() else json.decodeFromString(ser, f.readText())
    }.getOrDefault(emptyList())

    @Synchronized
    fun save(ctx: Context, jobs: List<BuildJob>) {
        runCatching { file(ctx).writeText(json.encodeToString(ser, jobs)) }
    }

    @Synchronized
    fun add(ctx: Context, job: BuildJob): List<BuildJob> = (load(ctx) + job).also { save(ctx, it) }

    @Synchronized
    fun update(ctx: Context, id: String, transform: (BuildJob) -> BuildJob): List<BuildJob> {
        val out = load(ctx).map { if (it.id == id) transform(it) else it }
        save(ctx, out)
        return out
    }

    @Synchronized
    fun remove(ctx: Context, id: String): List<BuildJob> = load(ctx).filterNot { it.id == id }.also { save(ctx, it) }

    @Synchronized
    fun clearFinished(ctx: Context): List<BuildJob> =
        load(ctx).filter { it.state == "QUEUED" || it.state == "RUNNING" }.also { save(ctx, it) }
}
