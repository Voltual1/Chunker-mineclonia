package me.voltual.chunker.nativeio

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object RustWrapperLib {
    init {
        System.loadLibrary("rust_wrapper")
    }

    // ==========================================
    // Checkpoint API
    // ==========================================
    @JvmStatic
    external fun openCheckpoint(path: String): Long

    @JvmStatic
    external fun isChunkCompleted(handle: Long, dimension: Int, x: Int, z: Int): Boolean

    @JvmStatic
    external fun markChunkCompleted(handle: Long, dimension: Int, x: Int, z: Int): Boolean

    @JvmStatic
    external fun clearCheckpoint(handle: Long): Boolean

    @JvmStatic
    external fun closeCheckpoint(handle: Long)

    // ==========================================
    // Bedrock LevelDB API
    // ==========================================
    @JvmStatic
    external fun openBedrockDb(dbPath: String): Long

    @JvmStatic
    external fun bedrockPut(handle: Long, key: ByteArray, value: ByteArray): Boolean

    @JvmStatic
    external fun bedrockGet(handle: Long, key: ByteArray): ByteArray?

    @JvmStatic
    external fun bedrockDelete(handle: Long, key: ByteArray): Boolean

    @JvmStatic
    external fun bedrockWriteBatchOps(handle: Long, batchPayload: ByteArray): Boolean

    @JvmStatic
    external fun bedrockWriteColumnBatch(
        dbHandle: Long,
        checkpointHandle: Long,
        dimension: Int,
        chunkX: Int,
        chunkZ: Int,
        batchPayload: ByteArray
    ): Boolean

    @JvmStatic
    external fun bedrockScanColumnVersions(dbHandle: Long, dimensionFilter: Int): LongArray?

    @JvmStatic
    external fun bedrockGetByPrefix(dbHandle: Long, prefix: ByteArray): Array<ByteArray>?

    @JvmStatic
    external fun bedrockScanRange(dbHandle: Long, startKey: ByteArray?, limit: Int): Array<ByteArray>?

    @JvmStatic
    external fun bedrockCompactAll(handle: Long): Boolean

    @JvmStatic
    external fun closeBedrockDb(handle: Long)

    // ==========================================
    // Java MCA API
    // ==========================================
    @JvmStatic
    external fun openJavaMca(regionDir: String): Long

    @JvmStatic
    external fun mcaListChunks(handle: Long, mcaPath: String): LongArray?

    @JvmStatic
    external fun javaReadChunkNbt(handle: Long, chunkX: Int, chunkZ: Int): ByteArray?

    @JvmStatic
    external fun javaWriteChunkNbt(handle: Long, chunkX: Int, chunkZ: Int, nbtBytes: ByteArray): Boolean

    @JvmStatic
    external fun closeJavaMca(handle: Long)

    /**
     * 将键值对列表打包为高效的扁平化二进制 payload：
     * [key1_len(4), key1, val1_len(4), val1, key2_len(4), val2...]
     */
    fun packBatchPayload(entries: List<Pair<ByteArray, ByteArray>>): ByteArray {
        val totalSize = entries.sumOf { 8 + it.first.size + it.second.size }
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        for ((k, v) in entries) {
            buf.putInt(k.size)
            buf.put(k)
            buf.putInt(v.size)
            buf.put(v)
        }
        return buf.array()
    }

    /**
     * 将包含 Put 和 Delete 的操作打包为统一的二进制 batch payload：
     * [op_type(1=Put, 2=Delete), key_len(4), key, (val_len(4), val 仅当 op_type==1)...]
     */
    fun packBatchOpsPayload(puts: List<Pair<ByteArray, ByteArray>>, deletes: List<ByteArray>): ByteArray {
        var totalSize = 0
        for ((k, v) in puts) {
            totalSize += 1 + 4 + k.size + 4 + v.size
        }
        for (k in deletes) {
            totalSize += 1 + 4 + k.size
        }
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        for ((k, v) in puts) {
            buf.put(1.toByte())
            buf.putInt(k.size)
            buf.put(k)
            buf.putInt(v.size)
            buf.put(v)
        }
        for (k in deletes) {
            buf.put(2.toByte())
            buf.putInt(k.size)
            buf.put(k)
        }
        return buf.array()
    }
}