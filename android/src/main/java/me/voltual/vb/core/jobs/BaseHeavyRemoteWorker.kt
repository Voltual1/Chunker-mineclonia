// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.core.jobs

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteCoroutineWorker
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.asSink
import kotlinx.io.buffered
import me.voltual.vb.core.database.dao.JobDao
import me.voltual.vb.core.workspace.JobState
import me.voltual.vb.core.workspace.LeaseMode
import me.voltual.vb.core.workspace.WorkspaceManager
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File
import java.io.FileOutputStream

/**
 * 所有运行在 :conversion 进程的重型引擎 Worker 基类。
 * 统一处理：
 * 1. 全局串行互斥锁兜底
 * 2. 前台服务保活通知
 * 3. 输入制品读租约申请与终态释放
 * 4. 200ms 节流的跨进程遥测上报
 * 5. kotlinx-io 缓冲文件日志写入
 */
abstract class BaseHeavyRemoteWorker(
    protected val appContext: Context,
    protected val workerParams: WorkerParameters
) : RemoteCoroutineWorker(appContext, workerParams), KoinComponent {

    protected val workspaceManager: WorkspaceManager by inject()
    protected val jobDao: JobDao by inject()
    private val telemetryStore: JobTelemetryDataStore by inject()

    private var lastTelemetryTimestamp = 0L
    private var logFile: File? = null

    protected abstract val notificationTitle: String

    protected open val inputLeaseMode: LeaseMode = LeaseMode.READ

    final override suspend fun doRemoteWork(): Result = heavyExecutionMutex.withLock {
        val jobId = inputData.getString(KEY_JOB_ID)
            ?: return@withLock Result.failure(workDataOf(KEY_ERROR to "Missing jobId"))

        val jobEntity = jobDao.getById(jobId)
            ?: return@withLock Result.failure(workDataOf(KEY_ERROR to "Job not found: $jobId"))

        val dirs = workspaceManager.prepareJobDirectories(jobId)
        logFile = dirs.logFile

        val inputIds = jobEntity.inputArtifactIdsCsv
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        for (artifactId in inputIds) {
            val acquired = workspaceManager.acquireLease(artifactId, jobId, inputLeaseMode)
            if (!acquired) {
                val msg = "Artifact $artifactId is busy (lease conflict)."
                appendLog("[ERROR] $msg")
                jobDao.markFinished(
                    id = jobId,
                    state = JobState.FAILED.name,
                    progress = 0f,
                    stageLabel = "租约冲突",
                    errorSummary = msg
                )
                return@withLock Result.failure(workDataOf(KEY_ERROR to msg))
            }
        }

        try {
            promoteToForeground(jobId, "初始化引擎...", 0f)
            jobDao.updateProgress(jobId, JobState.RUNNING.name, 0f, "初始化引擎...")
            telemetryStore.update(jobId, 0f, "初始化引擎...")

            val result = executeEngine(
                jobId = jobId,
                paramsJson = jobEntity.paramsJson,
                inputArtifactIds = inputIds,
                outputArtifactId = jobEntity.outputArtifactId,
                directories = dirs
            )

            when (result) {
                is Result.Success -> {
                    jobDao.markFinished(
                        id = jobId,
                        state = JobState.SUCCEEDED.name,
                        progress = 1f,
                        stageLabel = "已完成"
                    )
                }
                is Result.Failure -> {
                    val err = result.outputData.getString(KEY_ERROR) ?: "Engine failure"
                    jobDao.markFinished(
                        id = jobId,
                        state = JobState.FAILED.name,
                        progress = 0f,
                        stageLabel = "执行失败",
                        errorSummary = err
                    )
                }
                is Result.Retry -> {
                    jobDao.updateProgress(jobId, JobState.PAUSED_CHECKPOINT.name, 0f, "等待断点重试...")
                }
            }
            return@withLock result
        } catch (ce: CancellationException) {
            appendLog("[CANCELLED] Job $jobId cancelled.")
            jobDao.markFinished(
                id = jobId,
                state = JobState.CANCELLED.name,
                progress = 0f,
                stageLabel = "已取消"
            )
            throw ce
        } catch (t: Throwable) {
            val summary = t.message ?: t::class.java.simpleName
            appendLog("[FATAL] $summary\n${t.stackTraceToString()}")
            jobDao.markFinished(
                id = jobId,
                state = JobState.FAILED.name,
                progress = 0f,
                stageLabel = "异常终止",
                errorSummary = summary
            )
            return@withLock Result.failure(workDataOf(KEY_ERROR to summary))
        } finally {
            workspaceManager.releaseLeasesForJob(jobId)
            telemetryStore.clear(jobId)
        }
    }

    protected abstract suspend fun executeEngine(
        jobId: String,
        paramsJson: String,
        inputArtifactIds: List<String>,
        outputArtifactId: String?,
        directories: WorkspaceManager.JobDirectories
    ): Result

    protected suspend fun reportProgress(
        jobId: String,
        progress: Float,
        stageLabel: String,
        force: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        if (!force && now - lastTelemetryTimestamp < TELEMETRY_INTERVAL_MS) return
        lastTelemetryTimestamp = now

        val clamped = progress.coerceIn(0f, 1f)
        setProgress(
            workDataOf(
                KEY_JOB_ID to jobId,
                KEY_PROGRESS to clamped,
                KEY_STAGE to stageLabel
            )
        )
        telemetryStore.update(jobId, clamped, stageLabel)
    }

    protected suspend fun appendLog(line: String) = withContext(Dispatchers.IO) {
        val target = logFile ?: return@withContext
        try {
            FileOutputStream(target, true).asSink().buffered().use { sink ->
                sink.write((line + "\n").encodeToByteArray())
                sink.flush()
            }
        } catch (_: Exception) {
        }
    }

    private suspend fun promoteToForeground(jobId: String, stageLabel: String, progress: Float) {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Vector-Breakthrough Engine",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
        val percent = (progress * 100).toInt().coerceIn(0, 100)
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setContentTitle(notificationTitle)
            .setContentText(stageLabel)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setProgress(100, percent, progress <= 0f)
            .build()

        setForegroundAsync(ForegroundInfo(NOTIFICATION_ID_BASE + (jobId.hashCode() and 0x0FFF), notification))
    }

    companion object {
        const val KEY_JOB_ID = "job_id"
        const val KEY_PROGRESS = "progress"
        const val KEY_STAGE = "stage"
        const val KEY_ERROR = "error"

        private const val CHANNEL_ID = "vb_heavy_engine_channel"
        private const val NOTIFICATION_ID_BASE = 4000
        private const val TELEMETRY_INTERVAL_MS = 200L

        private val heavyExecutionMutex = Mutex()
    }
}