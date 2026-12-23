package com.hivemc.chunker.conversion.encoding.java.base.reader.util;

import com.hivemc.chunker.conversion.encoding.base.Converter;
import com.hivemc.chunker.conversion.intermediate.column.chunk.ChunkCoordPair;
import com.hivemc.chunker.nbt.tags.Tag;
import com.hivemc.chunker.nbt.tags.collection.CompoundTag;
import com.hivemc.chunker.scheduling.task.Task;
import com.hivemc.chunker.scheduling.task.TaskWeight;
import me.voltual.chunker.nativeio.RustWrapperLib;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Utility for reading Java .mca files backed by rust-wrapper JavaMcaEngine.
 */
public class MCAReader implements AutoCloseable {
    private final Converter converter;
    private final File file;
    private final File folder;
    private long handle;

    /**
     * Create a new MCAReader (must be closed after).
     *
     * @param converter the converter instance.
     * @param file      the mca file to read.
     * @throws FileNotFoundException if the file wasn't present.
     */
    public MCAReader(Converter converter, File file) throws FileNotFoundException {
        if (!file.exists()) {
            throw new FileNotFoundException(file.getAbsolutePath());
        }
        this.converter = converter;
        this.file = file;
        this.folder = file.getParentFile();
        this.handle = RustWrapperLib.openJavaMca(folder.getAbsolutePath());
        if (this.handle <= 0) {
            throw new FileNotFoundException("Failed to open Java MCA via RustWrapperLib: " + folder.getAbsolutePath());
        }
    }

    /**
     * Read the offset table used for indexing the columns from the .mca file.
     *
     * @return the table of indexes for the columns (1024 columns in an MCA file).
     * @throws IOException if it failed to read the offset table.
     */
    public int[] readOffsetTable() throws IOException {
        int[] offsets = new int[1024];
        if (handle <= 0) return offsets;

        long[] chunks = RustWrapperLib.mcaListChunks(handle, file.getAbsolutePath());
        if (chunks != null) {
            for (long packed : chunks) {
                int cx = (int) (packed >> 32);
                int cz = (int) packed;
                int index = (cx & 31) + ((cz & 31) << 5);
                offsets[index] = 1;
            }
        }
        return offsets;
    }

    /**
     * Read a column at an offset.
     *
     * @param columnCoordPair the global position being read at the offset.
     * @param offset          the offset to read at (unused by Rust engine).
     * @return the task which is reading and decoding the chunk.
     * @throws IOException if it failed to read the .mca file.
     */
    public Task<CompoundTag> readColumn(ChunkCoordPair columnCoordPair, int offset) throws IOException {
        return Task.async(
                "Decompressing column data",
                TaskWeight.HIGH,
                () -> readColumnSync(columnCoordPair, offset)
        );
    }

    /**
     * Read and decompress a column synchronously on the caller's thread.
     *
     * @param columnCoordPair the global position being read.
     * @param offset          the offset to read at.
     * @return the decompressed CompoundTag.
     * @throws IOException if it failed to read or decompress the column.
     */
    public CompoundTag readColumnSync(ChunkCoordPair columnCoordPair, int offset) throws IOException {
        if (handle <= 0) return null;
        byte[] nbtBytes = RustWrapperLib.javaReadChunkNbt(handle, columnCoordPair.chunkX(), columnCoordPair.chunkZ());
        if (nbtBytes == null) return null;
        try {
            return Tag.readUncompressedJavaNBT(nbtBytes);
        } catch (Exception e) {
            throw new IOException("Failed to decode column %s inside %s".formatted(columnCoordPair, columnCoordPair.getRegion()), e);
        }
    }

    @Override
    public void close() throws IOException {
        if (handle > 0) {
            long h = handle;
            handle = -1;
            RustWrapperLib.closeJavaMca(h);
        }
    }
}