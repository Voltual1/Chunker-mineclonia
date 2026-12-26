// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
// （或任意更新的版本）的条款重新分发和/或修改它。
// 本程序是基于希望它有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.
package me.voltual.vb.core.workspace

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.voltual.vb.core.database.dao.ArtifactDao
import me.voltual.vb.core.database.dao.ArtifactLeaseDao
import me.voltual.vb.core.database.entity.ArtifactEntity
import me.voltual.vb.core.database.entity.ArtifactLeaseEntity
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

class WorkspaceManager(
    private val context: Context,
    private val artifactDao: ArtifactDao,
    private val leaseDao: ArtifactLeaseDao
) {
    private val leaseMutex = Mutex()
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    val rootDir: File
        get() = File(context.filesDir, "workspaces").apply { mkdirs() }

    val artifactsRootDir: File
        get() = File(rootDir, "artifacts").apply { mkdirs() }

    val stagingRootDir: File
        get() = File(rootDir, "staging").apply { mkdirs() }

    val cachesRootDir: File
        get() = File(rootDir, "caches").apply { mkdirs() }

    val previewsRootDir: File
        get() = File(cachesRootDir, "previews").apply { mkdirs() }

    val logsRootDir: File
        get() = File(cachesRootDir, "logs").apply { mkdirs() }

    fun getArtifactDir(artifactId: String): File = File(artifactsRootDir, artifactId)

    fun getArtifactPayloadDir(artifactId: String): File = File(getArtifactDir(artifactId), "payload")

    fun getArtifactManifestFile(artifactId: String): File = File(getArtifactDir(artifactId), "manifest.json")

    fun getJobStagingDir(jobId: String): File = File(stagingRootDir, jobId)

    fun getJobWorkDir(jobId: String): File = File(getJobStagingDir(jobId), "work_dir")

    fun getJobCheckpointDir(jobId: String): File = File(getJobStagingDir(jobId), "checkpoint")

    fun getJobLogFile(jobId: String): File {
        logsRootDir.mkdirs()
        return File(logsRootDir, "job_$jobId.log")
    }

    fun getPreviewCacheDir(artifactId: String, revision: Int): File =
        File(previewsRootDir, "${artifactId}_rev$revision")

    suspend fun allocateArtifactId(): String = UUID.randomUUID().toString()

    suspend fun prepareJobDirectories(jobId: String): JobDirectories = withContext(Dispatchers.IO) {
        val workDir = getJobWorkDir(jobId).apply { mkdirs() }
        val checkpointDir = getJobCheckpointDir(jobId).apply { mkdirs() }
        val logFile = getJobLogFile(jobId).apply {
            if (!exists()) createNewFile()
        }
        JobDirectories(workDir = workDir, checkpointDir = checkpointDir, logFile = logFile)
    }

    suspend fun acquireLease(artifactId: String, jobId: String, mode: LeaseMode): Boolean =
        leaseMutex.withLock {
            val existing = leaseDao.getLeasesForArtifact(artifactId)
            val conflict = when (mode) {
                LeaseMode.READ -> existing.any { it.mode == LeaseMode.WRITE.name && it.jobId != jobId }
                LeaseMode.WRITE -> existing.any { it.jobId != jobId }
            }
            if (conflict) return@withLock false
            leaseDao.insert(
                ArtifactLeaseEntity(
                    artifactId = artifactId,
                    jobId = jobId,
                    mode = mode.name
                )
            )
            true
        }

    suspend fun releaseLeasesForJob(jobId: String) = leaseMutex.withLock {
        leaseDao.releaseByJob(jobId)
    }

    suspend fun promoteStagingToArtifact(
        jobId: String,
        artifactId: String,
        name: String,
        kind: ArtifactKind,
        detectedVersion: String? = null,
        parentIds: List<String> = emptyList()
    ): ArtifactEntity = withContext(Dispatchers.IO) {
        val workDir = getJobWorkDir(jobId)
        val targetArtifactDir = getArtifactDir(artifactId)
        val targetPayloadDir = getArtifactPayloadDir(artifactId)

        if (targetArtifactDir.exists()) {
            targetArtifactDir.deleteRecursively()
        }
        targetArtifactDir.mkdirs()

        Files.move(
            workDir.toPath(),
            targetPayloadDir.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
        )

        val now = System.currentTimeMillis()
        val manifest = ArtifactManifest(
            id = artifactId,
            name = name,
            kind = kind.name,
            detectedVersion = detectedVersion,
            revision = 1,
            parentIds = parentIds,
            sourceJobId = jobId,
            createdAt = now
        )
        getArtifactManifestFile(artifactId).writeText(json.encodeToString(manifest))

        val entity = ArtifactEntity(
            id = artifactId,
            name = name,
            kind = kind.name,
            detectedVersion = detectedVersion,
            status = ArtifactStatus.READY.name,
            revision = 1,
            parentIdsCsv = parentIds.joinToString(","),
            sourceJobId = jobId,
            byteSize = calculateDirectorySize(targetPayloadDir),
            isPinned = false,
            createdAt = now,
            updatedAt = now
        )
        artifactDao.insert(entity)

        getJobStagingDir(jobId).deleteRecursively()
        entity
    }

    suspend fun cleanupPreviewCacheForArtifact(artifactId: String) = withContext(Dispatchers.IO) {
        previewsRootDir.listFiles()?.forEach { dir ->
            if (dir.name.startsWith("${artifactId}_rev")) {
                dir.deleteRecursively()
            }
        }
    }

    suspend fun deleteArtifactPhysically(artifactId: String) = withContext(Dispatchers.IO) {
        cleanupPreviewCacheForArtifact(artifactId)
        getArtifactDir(artifactId).deleteRecursively()
        artifactDao.deleteById(artifactId)
    }

    suspend fun reconcileOnStartup() = withContext(Dispatchers.IO) {
        leaseMutex.withLock {
            leaseDao.clearAll()
        }
        artifactDao.replaceStatus(
            oldStatus = ArtifactStatus.IMPORTING.name,
            newStatus = ArtifactStatus.CORRUPTED.name
        )
        artifactDao.replaceStatus(
            oldStatus = ArtifactStatus.EDITING.name,
            newStatus = ArtifactStatus.READY.name
        )
    }

    fun calculateDirectorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    data class JobDirectories(
        val workDir: File,
        val checkpointDir: File,
        val logFile: File
    )
}