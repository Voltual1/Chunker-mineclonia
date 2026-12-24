// Copyright (C) 2025 Voltual
// 本程序是自由软件：你可以根据自由软件基金会发布的 GNU 通用公共许可证第3版
//（或任意更新的版本）的条款重新分发 and/或 修改 it 的条款。
// 本程序是基于希望 it 有用而分发的，但没有任何担保；甚至没有适销性或特定用途适用性的隐含担保。
// 有关更多细节，请参阅 GNU 通用公共许可证。
//
// 你应该已经收到了一份 GNU 通用公共许可证的副本
// 如果没有，请查阅 <http://www.gnu.org/licenses/>.

package me.voltual.vb.ui.nbt

import com.hivemc.chunker.conversion.encoding.bedrock.util.LevelDBChunkType
import com.hivemc.chunker.conversion.encoding.bedrock.util.LevelDBKey
import com.hivemc.chunker.conversion.encoding.bedrock.util.RustLevelDBAdapter
import com.hivemc.chunker.conversion.intermediate.column.chunk.ChunkCoordPair
import com.hivemc.chunker.conversion.intermediate.world.Dimension
import com.hivemc.chunker.nbt.io.Reader
import com.hivemc.chunker.nbt.io.Writer
import com.hivemc.chunker.nbt.tags.Tag
import com.hivemc.chunker.nbt.tags.collection.CompoundTag
import com.hivemc.chunker.nbt.tags.collection.ListTag
import com.hivemc.chunker.nbt.tags.primitive.StringTag
import me.voltual.chunker.nativeio.RustWrapperLib
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

class ChunkEditableNbt(
    private val worldDir: File,
    private val chunkX: Int,
    private val chunkZ: Int,
    private val dimension: Dimension,
    private val isEntity: Boolean,
    private val isBedrock: Boolean
) : EditableNbt() {

    private var _rootTag: CompoundTag = CompoundTag()
    override val rootTag: CompoundTag get() = _rootTag

    init {
        loadData()
    }

    private fun loadData() {
        if (isBedrock) {
            val dbDir = File(worldDir, "db")
            if (!dbDir.exists()) {
                _rootTag.put("DB_NOT_FOUND", StringTag("未能在 ${worldDir.name} 下找到 db 目录！"))
                return
            }

            try {
                File(dbDir, "LOCK").delete()
                RustLevelDBAdapter(dbDir).use { db ->
                    val chunkPair = ChunkCoordPair(chunkX, chunkZ)
                    val chunkType = if (isEntity) LevelDBChunkType.ENTITY else LevelDBChunkType.BLOCK_ENTITY

                    val key = LevelDBKey.key(dimension, chunkPair, chunkType)
                    val bytes = db.get(key)

                    if (bytes != null && bytes.isNotEmpty()) {
                        val listTag = ListTag<CompoundTag, Map<String, Tag<*>>>()
                        ByteArrayInputStream(bytes).use { bais ->
                            DataInputStream(bais).use { dis ->
                                val reader = Reader.toBedrockReader(dis)
                                while (bais.available() > 0) {
                                    val pair = Tag.decodeNamed(reader, CompoundTag::class.java) ?: break
                                    listTag.add(pair.tag())
                                }
                            }
                        }
                        _rootTag.put(if (isEntity) "Entities" else "BlockEntities", listTag)
                    } else {
                        _rootTag.put("EMPTY_CHUNK_DATA", StringTag("该区块 (${chunkX}, ${chunkZ}) 暂无${if (isEntity) "实体" else "方块实体"}数据。"))
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _rootTag.put("EXCEPTION", StringTag("LevelDB 读取失败: " + e.localizedMessage))
            }
            return
        }

        // Java MCA 读取：改用 RustWrapperLib
        val regionX = chunkX shr 5
        val regionZ = chunkZ shr 5
        val dimFolder = when (dimension) {
            Dimension.NETHER -> "DIM-1"
            Dimension.THE_END -> "DIM1"
            else -> ""
        }
        val typeFolder = if (isEntity) "entities" else "region"
        val regionDir = if (dimFolder.isEmpty()) File(worldDir, typeFolder) else File(worldDir, "$dimFolder/$typeFolder")
        val targetPath = File(regionDir, "r.$regionX.$regionZ.mca")

        if (!targetPath.exists()) {
            _rootTag.put("FILE_NOT_FOUND", StringTag("无法定位区域文件: ${targetPath.absolutePath}"))
            return
        }

        val handle = RustWrapperLib.openJavaMca(regionDir.absolutePath)
        if (handle <= 0) {
            _rootTag.put("EXCEPTION", StringTag("RustWrapperLib openJavaMca 失败"))
            return
        }

        try {
            val bytes = RustWrapperLib.javaReadChunkNbt(handle, chunkX, chunkZ)
            if (bytes != null && bytes.isNotEmpty()) {
                val tag = Tag.readUncompressedJavaNBT(bytes)
                if (tag != null) {
                    _rootTag = tag
                } else {
                    _rootTag.put("PARSE_ERROR", StringTag("无法解析 NBT 数据。"))
                }
            } else {
                _rootTag.put("UNGENERATED_CHUNK", StringTag("区块 ($chunkX, $chunkZ) 尚未生成。"))
            }
        } catch (e: Exception) {
            e.printStackTrace()
            _rootTag.put("EXCEPTION", StringTag(e.toString()))
        } finally {
            RustWrapperLib.closeJavaMca(handle)
        }
    }

    override fun getTags(): List<Pair<String, Tag<*>>> {
        return _rootTag.value?.entries?.map { it.key to it.value } ?: emptyList()
    }

    @Suppress("UNCHECKED_CAST")
    override fun save(): Boolean {
        if (isBedrock) {
            val dbDir = File(worldDir, "db")
            if (!dbDir.exists()) return false

            return try {
                File(dbDir, "LOCK").delete()
                RustLevelDBAdapter(dbDir).use { db ->
                    val chunkPair = ChunkCoordPair(chunkX, chunkZ)
                    val chunkType = if (isEntity) LevelDBChunkType.ENTITY else LevelDBChunkType.BLOCK_ENTITY
                    val key = LevelDBKey.key(dimension, chunkPair, chunkType)

                    val listName = if (isEntity) "Entities" else "BlockEntities"
                    val listTag = _rootTag.get(listName) as? ListTag<CompoundTag, *>

                    if (listTag != null && listTag.size() > 0) {
                        val bytes = ByteArrayOutputStream().use { baos ->
                            DataOutputStream(baos).use { dos ->
                                val writer = Writer.toBedrockWriter(dos)
                                for (compound in listTag.value) {
                                    Tag.encodeNamed(writer, "", compound)
                                }
                            }
                            baos.toByteArray()
                        }
                        db.put(key, bytes)
                    } else {
                        db.delete(key)
                    }
                }
                clearModified()
                true
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        } else {
            // Java MCA 写入：改用 RustWrapperLib
            val regionX = chunkX shr 5
            val regionZ = chunkZ shr 5
            val dimFolder = when (dimension) {
                Dimension.NETHER -> "DIM-1"
                Dimension.THE_END -> "DIM1"
                else -> ""
            }
            val typeFolder = if (isEntity) "entities" else "region"
            val regionDir = if (dimFolder.isEmpty()) File(worldDir, typeFolder) else File(worldDir, "$dimFolder/$typeFolder")

            val handle = RustWrapperLib.openJavaMca(regionDir.absolutePath)
            if (handle <= 0) return false

            return try {
                val rawNbt = Tag.writeUncompressedJavaNBT(_rootTag)
                val success = RustWrapperLib.javaWriteChunkNbt(handle, chunkX, chunkZ, rawNbt)
                if (success) {
                    clearModified()
                }
                success
            } catch (e: Exception) {
                e.printStackTrace()
                false
            } finally {
                RustWrapperLib.closeJavaMca(handle)
            }
        }
    }

    override fun getRootTitle(): String = "区块 ($chunkX, $chunkZ) ${if (isEntity) "实体" else "信息"}"

    override fun addRootTag(name: String, tag: Tag<*>) {
        _rootTag.put(name, tag)
        markModified()
    }

    override fun removeRootTag(name: String) {
        _rootTag.remove(name)
        markModified()
    }
}