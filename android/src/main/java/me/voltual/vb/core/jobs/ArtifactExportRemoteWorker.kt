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
import android.net.Uri
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.anggrayudi.storage.StorageFile
import com.anggrayudi.storage.copyTo
import com.anggrayudi.storage.transfer.ConflictResolution
import com.anggrayudi.storage.transfer.TransferResult
import com.anggrayudi.storage.zipTo
import kotlinx.serialization.json.Json
import me.voltual.vb.core.workspace.WorkspaceManager

/**
 * 基于 SimpleStorage v3 StorageFile 的统一导出 Worker。
 * 对源制品持有 READ 租约，安全导出为 SAF 目录或 ZIP 文件。
 */
class ArtifactExportRemoteWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : BaseHeavyRemoteWorker(appContext, workerParams) {

    override val notificationTitle: String = "导出存档/资源包"

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun executeEngine(
        jobId: String,
        paramsJson: String,
        inputArtifactIds: List<String>,
        outputArtifactId: String?,
        directories: WorkspaceManager.JobDirectories
    ): Result {
        val params = json.decodeFromString(ArtifactExportParams.serializer(), paramsJson)
        val payloadDir = workspaceManager.getArtifactPayloadDir(params.sourceArtifactId)
        if (!payloadDir.exists()) {
            return Result.failure(workDataOf(KEY_ERROR to "源制品数据不存在: ${params.sourceArtifactId}"))
        }

        val targetFile = StorageFile.from(appContext, Uri.parse(params.targetUri))
            ?: return Result.failure(workDataOf(KEY_ERROR to "无法访问目标 URI: ${params.targetUri}"))

        val sourceStorageFile = StorageFile.from(appContext, payloadDir)
        appendLog("[EXPORT] artifact=${params.sourceArtifactId} -> ${params.targetUri} | zip=${params.exportAsZip}")
        reportProgress(jobId, 0.05f, "正在准备导出...", force = true)

        val result = if (params.exportAsZip) {
            listOf(sourceStorageFile).zipTo(targetFile) {
                updateInterval = 250L
                onProgress { p ->
                    val normalized = if (p.percent >= 0f) (p.percent / 100f) else 0.5f
                    reportProgress(
                        jobId = jobId,
                        progress = normalized,
                        stageLabel = "正在打包 (${p.percent.toInt()}%)..."
                    )
                }
            }
        } else {
            sourceStorageFile.copyTo(targetFile) {
                updateInterval = 250L
                onConflict { ConflictResolution.REPLACE }
                onProgress { p ->
                    val normalized = if (p.percent >= 0f) (p.percent / 100f) else 0.5f
                    reportProgress(
                        jobId = jobId,
                        progress = normalized,
                        stageLabel = "正在导出 (${p.percent.toInt()}%)..."
                    )
                }
            }
        }

        if (result is TransferResult.Failure) {
            val msg = result.message ?: result.errorCode.name
            appendLog("[EXPORT_FAILED] $msg")
            return Result.failure(workDataOf(KEY_ERROR to msg))
        }

        reportProgress(jobId, 1f, "导出完成", force = true)
        return Result.success(workDataOf("exportedUri" to params.targetUri))
    }
}