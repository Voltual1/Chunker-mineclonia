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
import com.anggrayudi.storage.unzipTo
import kotlinx.serialization.json.Json
import me.voltual.vb.core.workspace.ArtifactKind
import me.voltual.vb.core.workspace.WorkspaceManager
import java.io.File

/**
 * 基于 SimpleStorage v3 StorageFile 的统一导入 Worker。
 * 运行于 :conversion 进程，先写入 staging/<jobId>/work_dir/，
 * 校验并识别 ArtifactKind 后原子晋升至 artifacts/<artifactId>/。
 */
class ArtifactImportRemoteWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : BaseHeavyRemoteWorker(appContext, workerParams) {

    override val notificationTitle: String = "导入存档/资源包"

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun executeEngine(
        jobId: String,
        paramsJson: String,
        inputArtifactIds: List<String>,
        outputArtifactId: String?,
        directories: WorkspaceManager.JobDirectories
    ): Result {
        val params = json.decodeFromString(ArtifactImportParams.serializer(), paramsJson)
        val targetArtifactId = outputArtifactId ?: workspaceManager.allocateArtifactId()

        val sourceUri = Uri.parse(params.sourceUri)
        val sourceFile = StorageFile.from(appContext, sourceUri)
            ?: return Result.failure(workDataOf(KEY_ERROR to "无法访问源 URI: ${params.sourceUri}"))

        val destFolder = StorageFile.from(appContext, directories.workDir)

        appendLog("[IMPORT] Source=${params.sourceUri} | isArchive=${params.isArchive} | name=${params.displayName}")
        reportProgress(jobId, 0.05f, "正在准备导入...", force = true)

        val transferResult = if (params.isArchive) {
            sourceFile.unzipTo(destFolder) {
                updateInterval = 250L
                onConflict { ConflictResolution.REPLACE }
                onProgress { p ->
                    val normalized = if (p.percent >= 0f) (p.percent / 100f) * 0.9f else 0.5f
                    reportProgress(
                        jobId = jobId,
                        progress = normalized,
                        stageLabel = "正在解压 (${p.filesCompleted} 个文件)..."
                    )
                }
            }
        } else {
            sourceFile.copyTo(destFolder) {
                updateInterval = 250L
                onConflict { ConflictResolution.REPLACE }
                onProgress { p ->
                    val normalized = if (p.percent >= 0f) (p.percent / 100f) * 0.9f else 0.5f
                    reportProgress(
                        jobId = jobId,
                        progress = normalized,
                        stageLabel = "正在复制 (${p.percent.toInt()}%)..."
                    )
                }
            }
        }

        if (transferResult is TransferResult.Failure) {
            val msg = transferResult.message ?: transferResult.errorCode.name
            appendLog("[IMPORT_FAILED] $msg")
            return Result.failure(workDataOf(KEY_ERROR to msg))
        }

        // 若导入的是文件夹，SimpleStorage copyTo 会在 workDir 下多套一层同名目录，这里做扁平化规范
        flattenSingleRootFolderIfNeeded(directories.workDir)

        val detectedKind = params.expectedKind?.let { runCatching { ArtifactKind.valueOf(it) }.getOrNull() }
            ?: detectArtifactKind(directories.workDir)

        reportProgress(jobId, 0.95f, "正在校验并提交制品...", force = true)
        appendLog("[IMPORT] Detected kind: $detectedKind -> promoting to artifact $targetArtifactId")

        workspaceManager.promoteStagingToArtifact(
            jobId = jobId,
            artifactId = targetArtifactId,
            name = params.displayName,
            kind = detectedKind
        )

        reportProgress(jobId, 1f, "导入完成", force = true)
        return Result.success(workDataOf("artifactId" to targetArtifactId))
    }

    private fun flattenSingleRootFolderIfNeeded(workDir: File) {
        val children = workDir.listFiles()?.filter { !it.name.startsWith(".") } ?: return
        if (children.size == 1 && children[0].isDirectory) {
            val nested = children[0]
            nested.listFiles()?.forEach { entry ->
                entry.renameTo(File(workDir, entry.name))
            }
            nested.deleteRecursively()
        }
    }

    private fun detectArtifactKind(rootDir: File): ArtifactKind {
        return when {
            File(rootDir, "db").isDirectory -> ArtifactKind.WORLD_BEDROCK
            File(rootDir, "region").isDirectory -> ArtifactKind.WORLD_JAVA
            File(rootDir, "map.sqlite").isFile || File(rootDir, "world.mt").isFile -> ArtifactKind.WORLD_MINECLONIA
            File(rootDir, "manifest.json").isFile -> ArtifactKind.PACK_BEDROCK
            File(rootDir, "pack.mcmeta").isFile -> ArtifactKind.PACK_JAVA
            else -> ArtifactKind.WORLD_BEDROCK
        }
    }
}