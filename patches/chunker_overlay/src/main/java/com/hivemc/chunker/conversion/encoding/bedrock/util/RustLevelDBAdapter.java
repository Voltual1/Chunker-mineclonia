package com.hivemc.chunker.conversion.encoding.bedrock.util;

import me.voltual.chunker.nativeio.RustWrapperLib;
import org.iq80.leveldb.*;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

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
        return new RustDBIterator(this);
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
        if (handle <= 0) return;
        if (!RustWrapperLib.bedrockDelete(handle, key)) {
            throw new DBException("RustWrapperLib.bedrockDelete failed");
        }
    }

    @Override
    public void write(WriteBatch updates) throws DBException {
        if (handle <= 0 || !(updates instanceof RustWriteBatch batch)) return;
        if (batch.ops.isEmpty()) return;

        int totalSize = 0;
        for (RustWriteBatch.Op op : batch.ops) {
            totalSize += 1 + 4 + op.key.length;
            if (op.isPut) {
                totalSize += 4 + op.value.length;
            }
        }

        ByteBuffer buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        for (RustWriteBatch.Op op : batch.ops) {
            if (op.isPut) {
                buf.put((byte) 1);
                buf.putInt(op.key.length);
                buf.put(op.key);
                buf.putInt(op.value.length);
                buf.put(op.value);
            } else {
                buf.put((byte) 2);
                buf.putInt(op.key.length);
                buf.put(op.key);
            }
        }

        if (!RustWrapperLib.bedrockWriteBatchOps(handle, buf.array())) {
            throw new DBException("RustWrapperLib.bedrockWriteBatchOps failed");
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
        static class Op {
            final boolean isPut;
            final byte[] key;
            final byte[] value;
            Op(boolean isPut, byte[] key, byte[] value) {
                this.isPut = isPut;
                this.key = key;
                this.value = value;
            }
        }

        final List<Op> ops = new ArrayList<>();
        private int approximateSize = 0;

        @Override
        public int getApproximateSize() {
            return approximateSize;
        }

        @Override
        public int size() {
            return ops.size();
        }

        @Override
        public WriteBatch put(byte[] key, byte[] value) {
            ops.add(new Op(true, key, value));
            approximateSize += key.length + value.length;
            return this;
        }

        @Override
        public WriteBatch delete(byte[] key) {
            ops.add(new Op(false, key, null));
            approximateSize += key.length;
            return this;
        }

        @Override
        public void close() {
            ops.clear();
            approximateSize = 0;
        }
    }

    public static class RustDBIterator implements DBIterator {
        private final RustLevelDBAdapter adapter;
        private byte[] currentSeekKey = null;
        private final ArrayDeque<Map.Entry<byte[], byte[]>> buffer = new ArrayDeque<>();
        private Map.Entry<byte[], byte[]> currentEntry = null;
        private boolean exhausted = false;

        public RustDBIterator(RustLevelDBAdapter adapter) {
            this.adapter = adapter;
        }

        private void fetchNextBatch() {
            if (exhausted || adapter.handle <= 0) return;
            byte[][] raw = RustWrapperLib.bedrockScanRange(adapter.handle, currentSeekKey, 256);
            if (raw == null || raw.length == 0) {
                exhausted = true;
                return;
            }

            int count = raw.length / 2;
            for (int i = 0; i < count; i++) {
                byte[] k = raw[i * 2];
                byte[] v = raw[i * 2 + 1];
                // 避免重复包含起点
                if (currentSeekKey != null && Arrays.equals(k, currentSeekKey)) {
                    continue;
                }
                buffer.add(new AbstractMap.SimpleEntry<>(k, v));
            }

            if (!buffer.isEmpty()) {
                currentSeekKey = buffer.peekLast().getKey();
            } else {
                exhausted = true;
            }
        }

        @Override
        public void seek(byte[] key) {
            buffer.clear();
            currentEntry = null;
            exhausted = false;
            currentSeekKey = key;
            fetchNextBatch();
            if (!buffer.isEmpty()) {
                currentEntry = buffer.pollFirst();
            }
        }

        @Override
        public void seekToFirst() {
            buffer.clear();
            currentEntry = null;
            exhausted = false;
            currentSeekKey = null;
            fetchNextBatch();
            if (!buffer.isEmpty()) {
                currentEntry = buffer.pollFirst();
            }
        }

        @Override
        public boolean hasNext() {
            if (currentEntry != null) return true;
            if (buffer.isEmpty() && !exhausted) {
                fetchNextBatch();
            }
            if (!buffer.isEmpty()) {
                currentEntry = buffer.pollFirst();
                return true;
            }
            return false;
        }

        @Override
        public Map.Entry<byte[], byte[]> next() {
            if (!hasNext()) throw new NoSuchElementException();
            Map.Entry<byte[], byte[]> entry = currentEntry;
            currentEntry = null;
            return entry;
        }

        @Override
        public Map.Entry<byte[], byte[]> peekNext() {
            if (!hasNext()) throw new NoSuchElementException();
            return currentEntry;
        }

        @Override
        public boolean hasPrev() {
            return false;
        }

        @Override
        public Map.Entry<byte[], byte[]> prev() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Map.Entry<byte[], byte[]> peekPrev() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void seekToLast() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() {
            buffer.clear();
            currentEntry = null;
            exhausted = true;
        }
    }
}