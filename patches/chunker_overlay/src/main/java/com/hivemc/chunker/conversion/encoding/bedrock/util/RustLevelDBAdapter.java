package com.hivemc.chunker.conversion.encoding.bedrock.util;

import me.voltual.chunker.nativeio.RustWrapperLib;
import org.iq80.leveldb.*;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * 基于 rust-wrapper (bedrock-crustaceans/leveldb) 的 org.iq80.leveldb.DB 适配器。
 */
public class RustLevelDBAdapter implements DB {
    private long handle;

    public RustLevelDBAdapter(File dbDirectory) throws IOException {
        this.handle = RustWrapperLib.openBedrockDb(dbDirectory.getAbsolutePath());
        if (this.handle <= 0) {
            throw new IOException("Failed to open Bedrock LevelDB via RustWrapperLib: " + dbDirectory.getAbsolutePath());
        }
    }

    public long getHandle() {
        return handle;
    }

    @Override
    public byte[] get(byte[] key) throws DBException {
        if (handle <= 0) return null;
        return RustWrapperLib.bedrockGet(handle, key);
    }

    @Override
    public byte[] get(byte[] key, ReadOptions options) throws DBException {
        return get(key);
    }

    @Override
    public DBIterator iterator() {
        throw new UnsupportedOperationException("Use RustWrapperLib.bedrockScanColumnVersions / bedrockGetByPrefix instead of DBIterator");
    }

    @Override
    public DBIterator iterator(ReadOptions options) {
        return iterator();
    }

    @Override
    public void put(byte[] key, byte[] value) throws DBException {
        if (handle <= 0) return;
        if (!RustWrapperLib.bedrockPut(handle, key, value)) {
            throw new DBException("RustWrapperLib.bedrockPut failed");
        }
    }

    @Override
    public void delete(byte[] key) throws DBException {
        // 当前 rust-wrapper 未暴露 delete，若需支持可在 bedrock.rs 添加
    }

    @Override
    public void write(WriteBatch updates) throws DBException {
        if (handle <= 0 || !(updates instanceof RustWriteBatch batch)) return;
        List<byte[]> keys = batch.keys;
        List<byte[]> values = batch.values;
        if (keys.isEmpty()) return;

        int totalSize = 0;
        for (int i = 0; i < keys.size(); i++) {
            totalSize += 8 + keys.get(i).length + values.get(i).length;
        }
        ByteBuffer buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < keys.size(); i++) {
            byte[] k = keys.get(i);
            byte[] v = values.get(i);
            buf.putInt(k.length);
            buf.put(k);
            buf.putInt(v.length);
            buf.put(v);
        }

        if (!RustWrapperLib.bedrockWriteColumnBatch(handle, -1L, 0, 0, 0, buf.array())) {
            throw new DBException("RustWrapperLib.bedrockWriteColumnBatch failed");
        }
    }

    @Override
    public WriteBatch createWriteBatch() {
        return new RustWriteBatch();
    }

    @Override
    public Snapshot put(byte[] key, byte[] value, WriteOptions options) throws DBException {
        put(key, value);
        return null;
    }

    @Override
    public Snapshot delete(byte[] key, WriteOptions options) throws DBException {
        delete(key);
        return null;
    }

    @Override
    public Snapshot write(WriteBatch updates, WriteOptions options) throws DBException {
        write(updates);
        return null;
    }

    @Override
    public Snapshot getSnapshot() {
        return null;
    }

    @Override
    public long[] getApproximateSizes(Range... ranges) {
        return new long[ranges.length];
    }

    @Override
    public String getProperty(String name) {
        return null;
    }

    @Override
    public void suspendCompactions() throws InterruptedException {
    }

    @Override
    public void resumeCompactions() {
    }

    @Override
    public void compactRange(byte[] begin, byte[] end) throws DBException {
        if (handle <= 0) return;
        RustWrapperLib.bedrockCompactAll(handle);
    }

    @Override
    public void close() throws IOException {
        if (handle > 0) {
            long h = handle;
            handle = -1;
            RustWrapperLib.closeBedrockDb(h);
        }
    }

    public static class RustWriteBatch implements WriteBatch {
        final List<byte[]> keys = new ArrayList<>();
        final List<byte[]> values = new ArrayList<>();
        private int approximateSize = 0;

        @Override
        public int getApproximateSize() {
            return approximateSize;
        }

        @Override
        public int size() {
            return keys.size();
        }

        @Override
        public WriteBatch put(byte[] key, byte[] value) {
            keys.add(key);
            values.add(value);
            approximateSize += key.length + value.length;
            return this;
        }

        @Override
        public WriteBatch delete(byte[] key) {
            return this;
        }

        @Override
        public void close() {
            keys.clear();
            values.clear();
            approximateSize = 0;
        }
    }
}