// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.core.jobs

import android.content.ComponentName
import android.content.Context
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.multiprocess.RemoteCoroutineWorker
import androidx.work.multiprocess.RemoteListenableWorker
import androidx.work.multiprocess.RemoteWorkManager
import androidx.work.multiprocess.RemoteWorkerService
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.voltual.vb.core.database.dao.JobDao
import me.voltual.vb.core.database.entity.JobEntity
import me.voltual.vb.core.workspace.JobState
import me.voltual.vb.core.workspace.JobType
import me.voltual.vb.core.workspace.QueueTier
import me.voltual.vb.core.workspace.WorkspaceManager
import java.util.UUID

/**
 * 全局任务编排器。
 * 所有业务模块统一通过此类入队/取消/观察任务，禁止 UI 层直接调用 WorkManager。
 */
class JobOrchestrator(
    private val context: Context,
    private val jobDao: JobDao,
    private val workspaceManager: WorkspaceManager,
    private val telemetryStore: JobTelemetryDataStore
) {
    private val json = Json { encodeDefaults = true }

    val activeJobsFlow: Flow<List<JobEntity>> = jobDao.observeActiveJobs()
    val allJobsFlow: Flow<List<JobEntity>> = jobDao.observeAll()
    val telemetryFlow: Flow<JobTelemetrySnapshot> = telemetryStore.telemetryFlow

    suspend fun enqueueChunkerConvert(params: ChunkerConvertParams): String {
        val outputArtifactId = workspaceManager.allocateArtifactId()
        return enqueueHeavyJob(
            workerClass = ChunkerConvertRemoteWorker::class.java,
            type = JobType.CONVERT_WORLD,
            inputArtifactIds = listOf(params.sourceArtifactId),
            outputArtifactId = outputArtifactId,
            paramsJson = json.encodeToString(params)
        )
    }

    suspend fun enqueueMapPreview(params: MapPreviewParams): String {
        return enqueueHeavyJob(
            workerClass = MapPreviewRemoteWorker::class.java,
            type = JobType.BUILD_PREVIEW,
            inputArtifactIds = listOf(params.sourceArtifactId),
            outputArtifactId = null,
            paramsJson = json.encodeToString(params)
        )
    }

    suspend fun enqueuePackConvert(params: PackConvertParams): String {
        val outputArtifactId = workspaceManager.allocateArtifactId()
        return enqueueHeavyJob(
            workerClass = PackConvertRemoteWorker::class.java,
            type = JobType.CONVERT_PACK,
            inputArtifactIds = listOf(params.sourceArtifactId),
            outputArtifactId = outputArtifactId,
            paramsJson = json.encodeToString(params)
        )
    }

    suspend fun enqueueStitchWorld(params: StitchWorldParams): String {
        return enqueueHeavyJob(
            workerClass = StitchRemoteWorker::class.java,
            type = JobType.STITCH_WORLD,
            inputArtifactIds = listOf(params.sourceArtifactId, params.destArtifactId),
            outputArtifactId = null,
            paramsJson = json.encodeToString(params)
        )
    }

    suspend fun enqueueHeavyJob(
        workerClass: Class<out RemoteCoroutineWorker>,
        type: JobType,
        inputArtifactIds: List<String>,
        outputArtifactId: String? = null,
        paramsJson: String = "{}",
        extraInputData: Data = Data.EMPTY
    ): String {
        val jobId = UUID.randomUUID().toString()
        val logFile = workspaceManager.getJobLogFile(jobId)
        val checkpointDir = workspaceManager.getJobCheckpointDir(jobId)

        val jobEntity = JobEntity(
            id = jobId,
            type = type.name,
            queueTier = QueueTier.HEAVY_SERIAL.name,
            state = JobState.QUEUED.name,
            inputArtifactIdsCsv = inputArtifactIds.joinToString(","),
            outputArtifactId = outputArtifactId,
            paramsJson = paramsJson,
            logFilePath = logFile.absolutePath,
            checkpointDir = checkpointDir.absolutePath
        )
        jobDao.insert(jobEntity)

        val serviceComponent = ComponentName(context, RemoteWorkerService::class.java)
        val inputData = Data.Builder()
            .putAll(extraInputData)
            .putString(BaseHeavyRemoteWorker.KEY_JOB_ID, jobId)
            .putString(RemoteListenableWorker.ARGUMENT_PACKAGE_NAME, serviceComponent.packageName)
            .putString(RemoteListenableWorker.ARGUMENT_CLASS_NAME, serviceComponent.className)
            .build()

        val request = OneTimeWorkRequest.Builder(workerClass)
            .setInputData(inputData)
            .addTag(TAG_HEAVY_QUEUE)
            .addTag("job:$jobId")
            .build()

        jobDao.updateWorkRequestId(jobId, request.stringId)

        // 使用 APPEND_OR_REPLACE 保证重型任务严格 FIFO 串行，绝不误杀正在执行的任务
        RemoteWorkManager.getInstance(context).enqueueUniqueWork(
            HEAVY_ENGINE_UNIQUE_QUEUE,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
        return jobId
    }

    suspend fun cancelJob(jobId: String) {
        val job = jobDao.getById(jobId) ?: return
        val workId = job.workRequestId
        if (!workId.isNullOrBlank()) {
            WorkManager.getInstance(context).cancelWorkById(UUID.fromString(workId))
        }
        jobDao.markFinished(
            id = jobId,
            state = JobState.CANCELLED.name,
            progress = job.progress,
            stageLabel = "已取消"
        )
        workspaceManager.releaseLeasesForJob(jobId)
        telemetryStore.clear(jobId)
    }

    companion object {
        const val HEAVY_ENGINE_UNIQUE_QUEUE = "vb_heavy_engine_queue"
        const val TAG_HEAVY_QUEUE = "vb_heavy_queue"
    }
}