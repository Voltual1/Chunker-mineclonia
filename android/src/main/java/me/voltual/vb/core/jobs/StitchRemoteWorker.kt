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
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.hivemc.chunker.conversion.WorldConverter
import com.hivemc.chunker.conversion.intermediate.world.Dimension
import com.hivemc.chunker.conversion.stitch.WorldStitcher
import com.hivemc.chunker.pruning.PruningConfig
import com.hivemc.chunker.pruning.PruningRegion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import me.voltual.vb.core.database.dao.ArtifactDao
import me.voltual.vb.core.workspace.ArtifactStatus
import me.voltual.vb.core.workspace.LeaseMode
import me.voltual.vb.core.workspace.WorkspaceManager
import org.koin.core.component.inject
import java.util.UUID
import java.util.function.BiConsumer
import java.util.function.Consumer
import kotlin.math.abs

/**
 * 迁入新底座的世界缝合 Worker。
 * 运行于 :conversion 进程，对源与目标底图申请独占写租约，
 * 缝合成功后自动递增目标底图的 revision 并清理旧预览缓存。
 */
class StitchRemoteWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : BaseHeavyRemoteWorker(appContext, workerParams) {

    override val notificationTitle: String = "存档缝合执行中"
    override val inputLeaseMode: LeaseMode = LeaseMode.WRITE

    private val artifactDao: ArtifactDao by inject()
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun executeEngine(
        jobId: String,
        paramsJson: String,
        inputArtifactIds: List<String>,
        outputArtifactId: String?,
        directories: WorkspaceManager.JobDirectories
    ): Result = withContext(Dispatchers.IO) {
        val params = json.decodeFromString(StitchWorldParams.serializer(), paramsJson)
        val sourceDir = workspaceManager.getArtifactPayloadDir(params.sourceArtifactId)
        val destDir = workspaceManager.getArtifactPayloadDir(params.destArtifactId)

        if (!sourceDir.exists()) {
            return@withContext Result.failure(workDataOf(KEY_ERROR to "源制品目录不存在: ${params.sourceArtifactId}"))
        }
        if (!destDir.exists()) {
            return@withContext Result.failure(workDataOf(KEY_ERROR to "目标底图制品目录不存在: ${params.destArtifactId}"))
        }

        val dimension = when (params.dimension) {
            "minecraft:the_nether" -> Dimension.NETHER
            "minecraft:the_end" -> Dimension.THE_END
            else -> Dimension.OVERWORLD
        }

        val pruningConfig = PruningConfig(
            true,
            listOf(PruningRegion(params.minX, params.minZ, params.maxX, params.maxZ))
        )

        val sessionId = UUID.randomUUID()
        val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)

        val exceptionHandler = Consumer<Throwable> { t ->
            runBlocking { appendLog("[STITCH_WARN] ${t.message}") }
            t.printStackTrace()
        }
        val signalConsumer = BiConsumer<String, Any> { name, _ ->
            if (name == WorldConverter.SIGNAL_COMPACTION) {
                runBlocking { appendLog("[STITCH] LevelDB 压缩中...") }
            }
        }

        appendLog("[STITCH] Source=${params.sourceArtifactId} -> Dest=${params.destArtifactId} | Dim=${params.dimension}")
        reportProgress(jobId, 0.05f, "正在初始化缝合引擎...", force = true)
        artifactDao.updateStatus(params.destArtifactId, ArtifactStatus.EDITING.name)

        val stitcher = WorldStitcher(
            sessionId,
            sourceDir,
            destDir,
            threads,
            params.offsetX,
            params.offsetZ,
            exceptionHandler,
            signalConsumer
        )

        try {
            val env = stitcher.stitch(dimension, pruningConfig)

            val progressJob = launch {
                var lastP = -1.0
                while (!env.future().isDone) {
                    val p = env.progress
                    if (abs(p - lastP) > 0.01) {
                        lastP = p
                        reportProgress(
                            jobId = jobId,
                            progress = (0.05f + p.toFloat() * 0.90f).coerceIn(0.05f, 0.95f),
                            stageLabel = "正在缝合区块... ${(p * 100).toInt()}%"
                        )
                    }
                    delay(200)
                }
            }

            env.future().get()
            progressJob.join()

            val newSize = workspaceManager.calculateDirectorySize(destDir)
            artifactDao.bumpRevision(
                id = params.destArtifactId,
                byteSize = newSize,
                status = ArtifactStatus.READY.name
            )
            workspaceManager.cleanupPreviewCacheForArtifact(params.destArtifactId)

            appendLog("[STITCH_SUCCESS] 缝合已应用到底图 ${params.destArtifactId}")
            reportProgress(jobId, 1f, "缝合完成", force = true)
            Result.success(workDataOf("destArtifactId" to params.destArtifactId))
        } catch (e: Exception) {
            artifactDao.updateStatus(params.destArtifactId, ArtifactStatus.READY.name)
            appendLog("[STITCH_FAILED] ${e.message}")
            Result.failure(workDataOf(KEY_ERROR to (e.message ?: "Stitch Error")))
        }
    }
}