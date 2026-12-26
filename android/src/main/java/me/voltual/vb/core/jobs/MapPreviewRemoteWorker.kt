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
import com.hivemc.chunker.conversion.encoding.EncodingType
import com.hivemc.chunker.conversion.encoding.base.Converter
import com.hivemc.chunker.conversion.handlers.ColumnConversionHandler
import com.hivemc.chunker.conversion.handlers.LevelConversionHandler
import com.hivemc.chunker.conversion.handlers.WorldConversionHandler
import com.hivemc.chunker.conversion.intermediate.column.ChunkerColumn
import com.hivemc.chunker.conversion.intermediate.column.biome.ChunkerBiome
import com.hivemc.chunker.conversion.intermediate.column.chunk.ChunkCoordPair
import com.hivemc.chunker.conversion.intermediate.column.chunk.RegionCoordPair
import com.hivemc.chunker.conversion.intermediate.level.ChunkerLevel
import com.hivemc.chunker.conversion.intermediate.level.ChunkerLevelSettings
import com.hivemc.chunker.conversion.intermediate.world.ChunkerWorld
import com.hivemc.chunker.conversion.intermediate.world.Dimension
import com.hivemc.chunker.conversion.intermediate.world.DimensionRegistry
import com.hivemc.chunker.mapping.resolver.MappingsFileResolvers
import com.hivemc.chunker.scheduling.task.FutureTask
import com.hivemc.chunker.scheduling.task.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import me.voltual.vb.core.database.dao.ArtifactDao
import me.voltual.vb.core.workspace.WorkspaceManager
import me.voltual.vb.ui.map.ComposeMapPreviewWriter
import org.koin.core.component.inject
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 迁入新底座的地图预览瓦片生成 Worker。
 * 瓦片缓存按 <artifactId>_rev<revision> 隔离于 caches/previews/ 下，
 * 任何对源制品的修改都会因 revision 递增而自动使旧缓存失效。
 */
class MapPreviewRemoteWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : BaseHeavyRemoteWorker(appContext, workerParams) {

    override val notificationTitle: String = "生成地图预览瓦片"

    private val artifactDao: ArtifactDao by inject()
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun executeEngine(
        jobId: String,
        paramsJson: String,
        inputArtifactIds: List<String>,
        outputArtifactId: String?,
        directories: WorkspaceManager.JobDirectories
    ): Result = withContext(Dispatchers.IO) {
        val params = json.decodeFromString(MapPreviewParams.serializer(), paramsJson)
        val artifact = artifactDao.getById(params.sourceArtifactId)
            ?: return@withContext Result.failure(workDataOf(KEY_ERROR to "源制品不存在: ${params.sourceArtifactId}"))

        val worldDir = workspaceManager.getArtifactPayloadDir(artifact.id)
        if (!worldDir.exists()) {
            return@withContext Result.failure(workDataOf(KEY_ERROR to "源制品目录不存在: ${artifact.id}"))
        }

        val limitMode = params.targetRegionX != null && params.targetRegionZ != null
        val outputDir = workspaceManager.getPreviewCacheDir(artifact.id, artifact.revision)
        if (!limitMode && params.forceRebuild) {
            outputDir.deleteRecursively()
        }
        outputDir.mkdirs()

        appendLog("[PREVIEW] artifact=${artifact.id} rev=${artifact.revision} -> ${outputDir.absolutePath}")
        reportProgress(jobId, 0.05f, "正在解析存档结构...", force = true)

        val regionRGBAData =
            ConcurrentHashMap<Pair<Dimension, RegionCoordPair>, ConcurrentHashMap<ChunkCoordPair, IntArray>>()
        val flushedRegions = AtomicInteger(0)

        val converterStub = object : Converter {
            override fun shouldLevelDBCompaction() = false
            override fun shouldProcessMaps() = false
            override fun shouldProcessItems() = false
            override fun shouldProcessEntities() = false
            override fun shouldProcessBlockEntities() = false
            override fun shouldProcessLootTables() = false
            override fun shouldProcessBiomes() = false
            override fun shouldProcessHeightMap() = false
            override fun shouldProcessColumnPreTransform() = false
            override fun shouldProcessLighting() = false

            override fun shouldProcessDimension(dimension: Dimension?): Boolean {
                if (limitMode && params.targetDimension != null) {
                    return dimension?.identifier == params.targetDimension
                }
                return true
            }

            override fun shouldProcessRegion(dimension: Dimension?, regionPair: RegionCoordPair?): Boolean {
                if (limitMode && regionPair != null) {
                    return regionPair.regionX() == params.targetRegionX &&
                        regionPair.regionZ() == params.targetRegionZ
                }
                return true
            }

            override fun shouldProcessColumn(dimension: Dimension?, columnPair: ChunkCoordPair?): Boolean {
                if (limitMode && columnPair != null) {
                    val r = columnPair.region
                    return r.regionX() == params.targetRegionX && r.regionZ() == params.targetRegionZ
                }
                return true
            }

            override fun shouldAllowNBTCopying() = false
            override fun shouldAllowCustomIdentifiers() = false
            override fun getBlockMappings(): MappingsFileResolvers? = null
            override fun getDimensionRegistry() = DimensionRegistry()
            override fun shouldDiscardEmptyChunks() = true
            override fun shouldPreventYBiomeBlending() = false
            override fun getNewDimension(dimension: Dimension?) = Optional.ofNullable(dimension)
            override fun getNewBiome(biome: ChunkerBiome?) = biome
            override fun level() = Optional.empty<ChunkerLevel>()
        }

        val readerOpt = EncodingType.findReader(worldDir, converterStub)
        if (!readerOpt.isPresent) {
            return@withContext Result.failure(workDataOf(KEY_ERROR to "无法识别存档格式"))
        }

        val levelReader = readerOpt.get()
        val isBedrockFormat = levelReader.encodingType == EncodingType.BEDROCK

        val previewWriter = ComposeMapPreviewWriter(
            onColumnRendered = { dimension, region, chunk, argb ->
                val dimRegion = Pair(dimension, region)
                val chunksInRegion = regionRGBAData.computeIfAbsent(dimRegion) { ConcurrentHashMap() }
                chunksInRegion[chunk] = argb
            },
            onFlushRegion = { dimension, region ->
                val dimRegion = Pair(dimension, region)
                val chunkMap = regionRGBAData.remove(dimRegion)
                if (chunkMap != null) {
                    val pixels = IntArray(512 * 512)
                    for ((chunkCoord, argbArray) in chunkMap) {
                        if (argbArray.isEmpty()) continue
                        val startX = (chunkCoord.chunkX() and 31) shl 4
                        val startY = (chunkCoord.chunkZ() and 31) shl 4
                        for (cz in 0 until 16) {
                            for (cx in 0 until 16) {
                                pixels[(startY + cz) * 512 + (startX + cx)] = argbArray[cz * 16 + cx]
                            }
                        }
                    }
                    val dimId = dimension.identifier.replace(":", "_")
                    val tempFile = File(outputDir, "${dimId}_${region.regionX()}_${region.regionZ()}.tmp")
                    val finalFile = File(outputDir, "${dimId}_${region.regionX()}_${region.regionZ()}.bin")

                    DataOutputStream(FileOutputStream(tempFile).buffered()).use { dos ->
                        for (p in pixels) dos.writeInt(p)
                    }
                    tempFile.renameTo(finalFile)
                    flushedRegions.incrementAndGet()
                }
            }
        )

        val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)
        val environment = Task.environment("Map Preview Worker", threads, { it.printStackTrace() }, null)
        try {
            levelReader.readLevel(object : LevelConversionHandler {
                override fun convertLevel(level: ChunkerLevel?): Task<WorldConversionHandler> {
                    val safeLevel = level ?: ChunkerLevel(ChunkerLevelSettings(), null, emptyList(), null, emptyList())
                    val worldWriter = previewWriter.writeLevel(safeLevel)
                    val worldHandler = object : WorldConversionHandler {
                        override fun convertWorld(world: ChunkerWorld?): Task<ColumnConversionHandler> {
                            val columnWriter = worldWriter.writeWorld(world ?: throw NullPointerException())
                            val columnHandler = object : ColumnConversionHandler {
                                override fun convertColumn(column: ChunkerColumn) {
                                    columnWriter.writeColumn(column)
                                }

                                override fun flushRegion(regionCoordPair: RegionCoordPair) {
                                    columnWriter.flushRegion(regionCoordPair)
                                }

                                override fun flushColumns() {
                                    columnWriter.flushColumns()
                                }
                            }
                            return FutureTask(CompletableFuture.completedFuture(columnHandler))
                        }

                        override fun flushWorld(world: ChunkerWorld?) {
                            worldWriter.flushWorld(world)
                        }

                        override fun flushWorlds() {
                            worldWriter.flushWorlds()
                        }
                    }
                    return FutureTask(CompletableFuture.completedFuture(worldHandler))
                }

                override fun flushLevel() {
                    previewWriter.flushLevel()
                }
            })
            environment.close()
            environment.future().get()
        } catch (e: Exception) {
            appendLog("[PREVIEW_ERROR] ${e.message}")
            return@withContext Result.failure(workDataOf(KEY_ERROR to (e.message ?: "解析出错")))
        } finally {
            try {
                levelReader.free()
            } catch (_: Exception) {
            }
        }

        appendLog("[PREVIEW_SUCCESS] Flushed ${flushedRegions.get()} regions")
        reportProgress(jobId, 1f, "预览生成完成", force = true)
        Result.success(
            workDataOf(
                "isBedrock" to isBedrockFormat,
                "cacheDir" to outputDir.absolutePath,
                "regionCount" to flushedRegions.get()
            )
        )
    }
}