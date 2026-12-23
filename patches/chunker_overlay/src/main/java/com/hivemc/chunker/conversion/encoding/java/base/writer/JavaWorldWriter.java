package com.hivemc.chunker.conversion.encoding.java.base.writer;

import com.hivemc.chunker.conversion.encoding.base.Converter;
import com.hivemc.chunker.conversion.encoding.base.writer.ColumnWriter;
import com.hivemc.chunker.conversion.encoding.base.writer.WorldWriter;
import com.hivemc.chunker.conversion.encoding.java.base.resolver.JavaResolvers;
import com.hivemc.chunker.conversion.intermediate.column.chunk.ChunkCoordPair;
import com.hivemc.chunker.conversion.intermediate.world.ChunkerWorld;
import com.hivemc.chunker.conversion.intermediate.world.Dimension;
import com.hivemc.chunker.nbt.tags.Tag;
import com.hivemc.chunker.nbt.tags.collection.CompoundTag;
import me.voltual.chunker.nativeio.RustWrapperLib;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A writer for Java worlds backed by rust-wrapper JavaMcaEngine.
 */
public class JavaWorldWriter implements WorldWriter {
    public static final int OVERSIZED_THRESHOLD = 4096 * 256;
    protected final File outputFolder;
    protected final Converter converter;
    protected final JavaResolvers resolvers;
    protected final Map<File, Long> rustMcaHandles = new ConcurrentHashMap<>();

    /**
     * Create a new java writer.
     *
     * @param outputFolder the folder to write to.
     * @param converter    the converter instance.
     * @param resolvers    the resolvers to use.
     */
    public JavaWorldWriter(File outputFolder, Converter converter, JavaResolvers resolvers) {
        this.outputFolder = outputFolder;
        this.converter = converter;
        this.resolvers = resolvers;
    }

    @Override
    public ColumnWriter writeWorld(ChunkerWorld chunkerWorld) {
        // Make the output directory
        File directory = resolvers.javaLevelDirectoryResolver().getDimensionBaseDirectory(chunkerWorld.getDimension());
        directory.mkdirs();

        // Return a new column writer
        return createColumnWriter(chunkerWorld.getDimension());
    }

    @Override
    public void flushWorld(ChunkerWorld chunkerWorld) {
        // Not used, we flush preview data in the column writer
    }

    @Override
    public void flushWorlds() throws IOException {
        for (Long handle : rustMcaHandles.values()) {
            if (handle != null && handle > 0) {
                try {
                    RustWrapperLib.closeJavaMca(handle);
                } catch (Exception e) {
                    converter.logNonFatalException(e);
                }
            }
        }
        rustMcaHandles.clear();
    }

    /**
     * Write MCA chunk data to the disk.
     *
     * @param dimension      the dimension to write data for.
     * @param chunkCoordPair the chunk being written.
     * @param chunkData      the data for the chunk.
     * @throws Exception if it failed to write the data.
     */
    public void writeMCAData(Dimension dimension, ChunkCoordPair chunkCoordPair, CompoundTag chunkData) throws Exception {
        File directory = resolvers.javaLevelDirectoryResolver().getDimensionRegionDirectory(dimension);
        if (!directory.exists()) {
            directory.mkdirs();
        }
        File regionFile = new File(directory, "r." + chunkCoordPair.regionX() + "." + chunkCoordPair.regionZ() + ".mca");
        writeMCAData(regionFile, chunkCoordPair, chunkData);
    }

    /**
     * Write MCA POI data to the disk.
     *
     * @param dimension      the dimension to write data for.
     * @param chunkCoordPair the chunk being written.
     * @param chunkData      the data for the chunk.
     * @throws Exception if it failed to write the data.
     */
    public void writePOIData(Dimension dimension, ChunkCoordPair chunkCoordPair, CompoundTag chunkData) throws Exception {
        File directory = resolvers.javaLevelDirectoryResolver().getDimensionPOIDirectory(dimension);
        if (!directory.exists()) {
            directory.mkdirs();
        }
        File regionFile = new File(directory, "r." + chunkCoordPair.regionX() + "." + chunkCoordPair.regionZ() + ".mca");
        writeMCAData(regionFile, chunkCoordPair, chunkData);
    }

    /**
     * Write MCA data to the disk via RustWrapperLib.
     *
     * @param file           file to write data to.
     * @param chunkCoordPair the chunk being written.
     * @param chunkData      the data for the chunk.
     * @throws Exception if it failed to write the data.
     */
    protected void writeMCAData(File file, ChunkCoordPair chunkCoordPair, CompoundTag chunkData) throws Exception {
        File regionDir = file.getParentFile();
        long handle = rustMcaHandles.computeIfAbsent(regionDir, dir -> {
            long h = RustWrapperLib.openJavaMca(dir.getAbsolutePath());
            if (h <= 0) {
                throw new RuntimeException("Failed to open Java MCA directory via RustWrapperLib: " + dir.getAbsolutePath());
            }
            return h;
        });

        byte[] rawNbt = Tag.writeUncompressedJavaNBT(chunkData);
        if (!RustWrapperLib.javaWriteChunkNbt(handle, chunkCoordPair.chunkX(), chunkCoordPair.chunkZ(), rawNbt)) {
            throw new IOException("RustWrapperLib.javaWriteChunkNbt failed for " + chunkCoordPair);
        }
    }

    /**
     * Create a new column writer.
     *
     * @param dimension the dimension the column is inside.
     * @return the newly made column writer.
     */
    public JavaColumnWriter createColumnWriter(Dimension dimension) {
        return new JavaColumnWriter(this, converter, resolvers, dimension);
    }
}