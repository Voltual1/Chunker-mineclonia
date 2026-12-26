// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.core.jobs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.MultiProcessDataStoreFactory
import androidx.datastore.core.Serializer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream

@Serializable
data class JobTelemetrySnapshot(
    val activeJobId: String? = null,
    val progress: Float = 0f,
    val stageLabel: String = "",
    val heapUsedMb: Long = 0L,
    val heapMaxMb: Long = 0L,
    val updatedAt: Long = 0L
)

object JobTelemetrySerializer : Serializer<JobTelemetrySnapshot> {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override val defaultValue: JobTelemetrySnapshot = JobTelemetrySnapshot()

    override suspend fun readFrom(input: InputStream): JobTelemetrySnapshot {
        return try {
            val bytes = input.readBytes()
            if (bytes.isEmpty()) return defaultValue
            json.decodeFromString(JobTelemetrySnapshot.serializer(), bytes.decodeToString())
        } catch (_: Exception) {
            defaultValue
        }
    }

    override suspend fun writeTo(t: JobTelemetrySnapshot, output: OutputStream) {
        withContext(Dispatchers.IO) {
            output.write(json.encodeToString(JobTelemetrySnapshot.serializer(), t).encodeToByteArray())
        }
    }
}

/**
 * 基于 MultiProcessDataStoreFactory 的跨进程高频遥测通道。
 * 用于 :conversion 进程向主进程实时同步当前重型任务的进度、阶段与堆内存状态。
 */
class JobTelemetryDataStore(context: Context) {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val dataStore: DataStore<JobTelemetrySnapshot> = MultiProcessDataStoreFactory.create(
        serializer = JobTelemetrySerializer,
        scope = scope,
        produceFile = {
            val dir = File(context.filesDir, "workspaces/caches")
            dir.mkdirs()
            File(dir, "job_telemetry.json")
        }
    )

    val telemetryFlow: Flow<JobTelemetrySnapshot> = dataStore.data

    suspend fun update(
        jobId: String?,
        progress: Float,
        stageLabel: String
    ) {
        val runtime = Runtime.getRuntime()
        val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)
        val maxMb = runtime.maxMemory() / (1024L * 1024L)
        dataStore.updateData {
            JobTelemetrySnapshot(
                activeJobId = jobId,
                progress = progress.coerceIn(0f, 1f),
                stageLabel = stageLabel,
                heapUsedMb = usedMb,
                heapMaxMb = maxMb,
                updatedAt = System.currentTimeMillis()
            )
        }
    }

    suspend fun clear(jobId: String) {
        dataStore.updateData { current ->
            if (current.activeJobId == jobId) JobTelemetrySnapshot() else current
        }
    }
}