package me.voltual.chunker.nativeio

object RustWrapperLib {
    init {
        System.loadLibrary("rust_wrapper")
    }

    // Checkpoint API
    @JvmStatic
    external fun openCheckpoint(path: String): Long

    @JvmStatic
    external fun isChunkCompleted(handle: Long, dimension: Int, x: Int, z: Int): Boolean

    @JvmStatic
    external fun markChunkCompleted(handle: Long, dimension: Int, x: Int, z: Int): Boolean

    @JvmStatic
    external fun closeCheckpoint(handle: Long)

    // Bedrock LevelDB API
    @JvmStatic
    external fun openBedrockDb(dbPath: String): Long

    @JvmStatic
    external fun bedrockPut(handle: Long, key: ByteArray, value: ByteArray): Boolean

    @JvmStatic
    external fun bedrockCompactAll(handle: Long): Boolean

    @JvmStatic
    external fun closeBedrockDb(handle: Long)

    // Java MCA API
    @JvmStatic
    external fun openJavaMca(regionDir: String): Long

    @JvmStatic
    external fun javaWriteChunkNbt(handle: Long, chunkX: Int, chunkZ: Int, nbtBytes: ByteArray): Boolean

    @JvmStatic
    external fun closeJavaMca(handle: Long)
}