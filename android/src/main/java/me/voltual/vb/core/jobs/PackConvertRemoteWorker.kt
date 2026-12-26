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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import me.voltual.vb.core.workspace.ArtifactKind
import me.voltual.vb.core.workspace.WorkspaceManager
import org.geysermc.pack.converter.PackConverter
import org.geysermc.pack.converter.pipeline.AssetConverters
import org.geysermc.pack.converter.util.IccProfileStore
import org.geysermc.pack.converter.util.LogListener
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 迁入新底座的 Geyser PackConverter Worker。
 * 运行于 :conversion 进程，输入为只读 Java 材质包 Artifact，
 * 输出写入 staging/<jobId>/work_dir/ 后原子晋升为新的 PACK_BEDROCK Artifact。
 */
class PackConvertRemoteWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : BaseHeavyRemoteWorker(appContext, workerParams) {

    override val notificationTitle: String = "材质包转换 (Java -> Bedrock)"

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun executeEngine(
        jobId: String,
        paramsJson: String,
        inputArtifactIds: List<String>,
        outputArtifactId: String?,
        directories: WorkspaceManager.JobDirectories
    ): Result {
        withContext(Dispatchers.Main) {
            try {
                Class.forName("org.apache.harmony.awt.gl.color.NativeImageFormat")
                Class.forName("org.apache.harmony.awt.gl.color.NativeCMM")
                Class.forName("ro.andob.awtcompat.nativec.AwtCompatNativeComponents")
            } catch (t: Throwable) {
                t.printStackTrace()
            }
        }

        return withContext(Dispatchers.IO) {
            val params = json.decodeFromString(PackConvertParams.serializer(), paramsJson)
            val targetArtifactId = outputArtifactId ?: workspaceManager.allocateArtifactId()
            val inputPayloadDir = workspaceManager.getArtifactPayloadDir(params.sourceArtifactId)

            if (!inputPayloadDir.exists()) {
                val msg = "源材质包制品不存在: ${params.sourceArtifactId}"
                appendLog("[FATAL] $msg")
                return@withContext Result.failure(workDataOf(KEY_ERROR to msg))
            }

            val vanillaPackZip = File(appContext.cacheDir, "Vanilla-Assets.zip")
            val tempInputZip = File(directories.checkpointDir, "input_pack.zip")
            val outputMcpack = File(directories.workDir, "${params.outputPackName}.mcpack")

            val logListener = object : LogListener {
                private fun write(level: String, message: String) {
                    runBlocking { appendLog("[$level] $message") }
                }

                override fun isDebugEnabled(): Boolean = params.debugMode
                override fun debug(message: String) {
                    if (params.debugMode) write("DEBUG", message)
                }

                override fun debugUnchecked(message: String) {
                    if (params.debugMode) write("DEBUG_UNCHECKED", message)
                }

                override fun info(message: String) = write("INFO", message)
                override fun warn(message: String) = write("WARN", message)
                override fun error(message: String) = write("ERROR", message)
                override fun error(message: String, error: Throwable?) {
                    if (error != null) {
                        write("ERROR", "$message\n${error.stackTraceToString()}")
                    } else {
                        write("ERROR", message)
                    }
                }
            }

            try {
                reportProgress(jobId, 0.05f, "正在初始化 AWT 色彩配置...", force = true)
                try {
                    val hello = ro.andob.awtcompat.nativec.AwtCompatNativeComponents.getHelloWorldMesssage()
                    logListener.info("AWT JNI 测试消息: $hello")
                } catch (t: Throwable) {
                    logListener.error("AWT JNI 加载失败，部分材质转换可能受限。", t)
                }
                IccProfileStore.install(appContext.cacheDir)

                reportProgress(jobId, 0.15f, "正在准备输入材质包...", force = true)
                zipDirectory(inputPayloadDir, tempInputZip)

                reportProgress(jobId, 0.30f, "正在执行材质包转换...", force = true)
                val converter = PackConverter()
                    .enforcePackCheck(true)
                    .input(Path.of(tempInputZip.absolutePath))
                    .output(Path.of(outputMcpack.absolutePath))
                    .packName(params.outputPackName)
                    .vanillaPackPath(Path.of(vanillaPackZip.absolutePath))
                    .converters(AssetConverters.converters(params.debugMode))
                    .logListener(logListener)

                converter.convert().pack()

                reportProgress(jobId, 0.92f, "正在提交转换产物...", force = true)
                workspaceManager.promoteStagingToArtifact(
                    jobId = jobId,
                    artifactId = targetArtifactId,
                    name = params.outputPackName,
                    kind = ArtifactKind.PACK_BEDROCK,
                    parentIds = listOf(params.sourceArtifactId)
                )

                logListener.info("导出完成！已晋升为 Artifact: $targetArtifactId")
                reportProgress(jobId, 1f, "材质包转换完成", force = true)
                Result.success(workDataOf("artifactId" to targetArtifactId))
            } catch (t: Throwable) {
                logListener.error("材质包转换失败", t)
                Result.failure(workDataOf(KEY_ERROR to (t.message ?: "PackConverter Error")))
            } finally {
                if (tempInputZip.exists()) {
                    tempInputZip.delete()
                }
            }
        }
    }

    private fun zipDirectory(sourceDir: File, targetZip: File) {
        if (targetZip.exists()) targetZip.delete()
        ZipOutputStream(FileOutputStream(targetZip).buffered()).use { zos ->
            sourceDir.walkTopDown().filter { it.isFile }.forEach { file ->
                val relPath = file.relativeTo(sourceDir).invariantSeparatorsPath
                zos.putNextEntry(ZipEntry(relPath))
                file.inputStream().buffered().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }
}