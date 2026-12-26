// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.core.workspace

import android.net.Uri
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.voltual.vb.core.jobs.ArtifactExportParams
import me.voltual.vb.core.jobs.ArtifactExportRemoteWorker
import me.voltual.vb.core.jobs.ArtifactImportParams
import me.voltual.vb.core.jobs.ArtifactImportRemoteWorker
import me.voltual.vb.core.jobs.JobOrchestrator
import java.io.File

/**
 * SAF / FTP 与内部制品工作区之间的唯一边界网关。
 */
class ArtifactGateway(
    private val workspaceManager: WorkspaceManager,
    private val jobOrchestrator: JobOrchestrator
) {
    private val json = Json { encodeDefaults = true }

    suspend fun importFromUri(
        sourceUri: Uri,
        displayName: String,
        isArchive: Boolean,
        expectedKind: ArtifactKind? = null
    ): String {
        val outputArtifactId = workspaceManager.allocateArtifactId()
        val params = ArtifactImportParams(
            sourceUri = sourceUri.toString(),
            displayName = displayName,
            isArchive = isArchive,
            expectedKind = expectedKind?.name
        )
        return jobOrchestrator.enqueueHeavyJob(
            workerClass = ArtifactImportRemoteWorker::class.java,
            type = if (expectedKind == ArtifactKind.PACK_JAVA || expectedKind == ArtifactKind.PACK_BEDROCK) {
                JobType.IMPORT_PACK
            } else {
                JobType.IMPORT_WORLD
            },
            inputArtifactIds = emptyList(),
            outputArtifactId = outputArtifactId,
            paramsJson = json.encodeToString(params)
        )
    }

    suspend fun importFromLocalFile(
        localFile: File,
        displayName: String = localFile.nameWithoutExtension,
        expectedKind: ArtifactKind? = null
    ): String {
        val isArchive = localFile.isFile && (
            localFile.extension.equals("zip", ignoreCase = true) ||
                localFile.extension.equals("mcworld", ignoreCase = true) ||
                localFile.extension.equals("mcpack", ignoreCase = true)
            )
        return importFromUri(
            sourceUri = Uri.fromFile(localFile),
            displayName = displayName,
            isArchive = isArchive,
            expectedKind = expectedKind
        )
    }

    suspend fun exportToUri(
        sourceArtifactId: String,
        targetUri: Uri,
        outputName: String,
        exportAsZip: Boolean
    ): String {
        val params = ArtifactExportParams(
            sourceArtifactId = sourceArtifactId,
            targetUri = targetUri.toString(),
            exportAsZip = exportAsZip,
            outputName = outputName
        )
        return jobOrchestrator.enqueueHeavyJob(
            workerClass = ArtifactExportRemoteWorker::class.java,
            type = JobType.EXPORT_ARTIFACT,
            inputArtifactIds = listOf(sourceArtifactId),
            outputArtifactId = null,
            paramsJson = json.encodeToString(params)
        )
    }
}