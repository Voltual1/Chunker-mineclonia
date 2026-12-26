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
import com.hivemc.chunker.conversion.encoding.EncodingType
import com.hivemc.chunker.conversion.encoding.base.Version
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import me.voltual.vb.core.workspace.ArtifactKind
import me.voltual.vb.core.workspace.WorkspaceManager
import java.util.UUID

/**
 * 迁入新底座的 Chunker 世界转换 Worker。
 * 输入为只读源 Artifact（持有 READ 租约），输出先写入 staging/<jobId>/work_dir/，
 * 成功后原子晋升为新的 READY Artifact 并记录 parentIds 血缘。
 */
class ChunkerConvertRemoteWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : BaseHeavyRemoteWorker(appContext, workerParams) {

    override val notificationTitle: String = "世界格式转换 (Chunker)"

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun executeEngine(
        jobId: String,
        paramsJson: String,
        inputArtifactIds: List<String>,
        outputArtifactId: String?,
        directories: WorkspaceManager.JobDirectories
    ): Result = withContext(Dispatchers.IO) {
        val params = json.decodeFromString(ChunkerConvertParams.serializer(), paramsJson)
        val targetArtifactId = outputArtifactId ?: workspaceManager.allocateArtifactId()
        val inputDir = workspaceManager.getArtifactPayloadDir(params.sourceArtifactId)
        val outputDir = directories.workDir

        if (!inputDir.exists()) {
            val msg = "源制品目录不存在: ${params.sourceArtifactId}"
            appendLog("[FATAL] $msg")
            return@withContext Result.failure(workDataOf(KEY_ERROR to msg))
        }

        val targetTypeName = params.targetFormat.substringBefore("_")
        val targetVersionString = params.targetFormat.substringAfter("_").replace("_", ".")
        val encodingType = EncodingType.getTypes().find { it.name.equals(targetTypeName, ignoreCase = true) }
        val outputVersion = Version.fromString(targetVersionString)

        val safeThreads = params.threadCount.coerceIn(1, 4)

        appendLog("[CHUNKER] Job=$jobId")
        appendLog("[CHUNKER] SourceArtifact=${params.sourceArtifactId} (${inputDir.absolutePath})")
        appendLog("[CHUNKER] TargetFormat=${params.targetFormat} | Threads=$safeThreads | Maps=${params.processMaps}")

        val converter = WorldConverter(UUID.randomUUID())
        converter.setProcessItems(true)
        converter.setProcessEntities(params.processEntities)
        converter.setProcessBlockEntities(params.processBlockEntities)
        converter.setProcessBiomes(params.processBiomes)
        converter.setProcessLighting(false)
        converter.setProcessColumnPreTransform(false)
        converter.setThreadCount(safeThreads)
        converter.setProcessMaps(params.processMaps)

        reportProgress(jobId, 0.02f, "正在识别源存档格式...", force = true)
        val readerOptional = EncodingType.findReader(inputDir, converter)
        if (!readerOptional.isPresent) {
            val msg = "无法为源存档匹配合适的 Chunker Reader"
            appendLog("[FATAL] $msg")
            return@withContext Result.failure(workDataOf(KEY_ERROR to msg))
        }
        val reader = readerOptional.get()

        outputDir.deleteRecursively()
        outputDir.mkdirs()

        val writer = if (targetTypeName.equals("MINECLONIA", ignoreCase = true)) {
            me.voltual.mcl.writer.MclLevelWriter(outputDir)
        } else {
            val writerOpt = encodingType?.createWriter(outputDir, outputVersion, converter)
                ?: throw IllegalStateException("无法创建目标格式 Writer: ${params.targetFormat}")
            if (!writerOpt.isPresent) {
                throw IllegalStateException("无法创建目标格式 Writer: ${params.targetFormat}")
            }
            writerOpt.get()
        }

        try {
            reportProgress(jobId, 0.05f, "正在转换区块与映射...", force = true)
            val task = converter.convert(reader, writer)
            val future = task.future()

            var lastPercent = -1.0
            while (!future.isDone && !isStopped) {
                val polled = task.progress
                if (polled != lastPercent) {
                    lastPercent = polled
                    val pctText = "%.1f%%".format(polled * 100.0)
                    reportProgress(
                        jobId = jobId,
                        progress = (0.05f + polled.toFloat() * 0.90f).coerceIn(0.05f, 0.95f),
                        stageLabel = "正在转换区块... $pctText"
                    )
                }
                delay(150)
            }

            if (isStopped) {
                converter.cancel(null)
                appendLog("[CHUNKER] Conversion stopped/cancelled.")
                return@withContext Result.failure(workDataOf(KEY_ERROR to "任务已取消"))
            }

            future.get()
        } catch (ce: CancellationException) {
            converter.cancel(null)
            throw ce
        } finally {
            try {
                reader.free()
            } catch (_: Exception) {
            }
            try {
                writer.free()
            } catch (_: Exception) {
            }
        }

        val resultKind = when {
            targetTypeName.equals("MINECLONIA", ignoreCase = true) -> ArtifactKind.WORLD_MINECLONIA
            targetTypeName.equals("JAVA", ignoreCase = true) -> ArtifactKind.WORLD_JAVA
            else -> ArtifactKind.WORLD_BEDROCK
        }

        reportProgress(jobId, 0.97f, "正在提交转换产物...", force = true)
        workspaceManager.promoteStagingToArtifact(
            jobId = jobId,
            artifactId = targetArtifactId,
            name = params.outputName,
            kind = resultKind,
            detectedVersion = targetVersionString,
            parentIds = listOf(params.sourceArtifactId)
        )

        appendLog("[CHUNKER_SUCCESS] Promoted output to artifact $targetArtifactId")
        reportProgress(jobId, 1f, "转换完成", force = true)
        Result.success(workDataOf("artifactId" to targetArtifactId))
    }
}