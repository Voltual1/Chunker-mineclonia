use flate2::read::DeflateDecoder;
use flate2::write::DeflateEncoder;
use flate2::Compression;
use leveldb::compressor::{Compressor, CompressorId};
use leveldb::{CompactionMode, Options, WriteBatch, DB};
use std::io::{Read, Write};
use std::num::NonZeroU8;
use std::path::Path;
use std::sync::Arc;

/// Bedrock 专用的 Raw Deflate 压缩器 (ID = 4)
#[derive(Debug, Clone, Copy, Default)]
pub struct BedrockRawDeflateCompressor;

impl CompressorId for BedrockRawDeflateCompressor {
    const ID: NonZeroU8 = match NonZeroU8::new(4) {
        Some(id) => id,
        None => unreachable!(),
    };
}

impl Compressor for BedrockRawDeflateCompressor {
    fn encode(&self, block: &[u8]) -> leveldb::Result<Vec<u8>> {
        let mut encoder = DeflateEncoder::new(Vec::new(), Compression::default());
        encoder
            .write_all(block)
            .map_err(|e| leveldb::Status::new(leveldb::StatusCode::CompressionError, &e.to_string()))?;
        encoder
            .finish()
            .map_err(|e| leveldb::Status::new(leveldb::StatusCode::CompressionError, &e.to_string()))
    }

    fn decode(&self, block: &[u8]) -> leveldb::Result<Vec<u8>> {
        let mut decoder = DeflateDecoder::new(block);
        let mut decompressed = Vec::new();
        decoder
            .read_to_end(&mut decompressed)
            .map_err(|e| leveldb::Status::new(leveldb::StatusCode::Corruption, &e.to_string()))?;
        Ok(decompressed)
    }
}

/// 基于 bedrock-crustaceans/leveldb 的存储引擎实现
pub struct BedrockDbEngine {
    db: DB,
}

impl BedrockDbEngine {
    /// 打开 Bedrock LevelDB 数据库并配置 Bedrock 专用的压缩器
    pub fn open<P: AsRef<Path>>(db_dir: P) -> Result<Self, String> {
        let path = db_dir.as_ref();
        std::fs::create_dir_all(path)
            .map_err(|e| format!("Failed to create Bedrock db directory: {}", e))?;

        let mut opt = Options::default();
        opt.create_if_missing = true;
        opt.compaction_mode = CompactionMode::Background;
        opt.block_size = 160 * 1024; // 160KB，与 Bedrock 默认块大小一致
        opt.write_buffer_size = 64 * 1024 * 1024; // 64MB 写入缓冲

        // 注册并启用 Bedrock Raw Deflate 压缩器 (ID 4)
        Arc::make_mut(&mut opt.compressor_list).set(BedrockRawDeflateCompressor);
        opt.compressor = Some(BedrockRawDeflateCompressor::ID);

        let db = DB::open(path, opt)
            .map_err(|e| format!("Failed to open LevelDB at {:?}: {}", path, e))?;

        Ok(Self { db })
    }

    /// 写入单个键值对
    pub fn put(&self, key: &[u8], value: &[u8]) -> Result<(), String> {
        self.db
            .put(key, value)
            .map_err(|e| format!("LevelDB put failed: {}", e))
    }

    /// 读取单个键值对
    pub fn get(&self, key: &[u8]) -> Result<Option<Vec<u8>>, String> {
        self.db
            .try_get(key)
            .map_err(|e| format!("LevelDB get failed: {}", e))
    }

    /// 批量原子写入
    pub fn write_batch(&self, entries: &[(Vec<u8>, Vec<u8>)]) -> Result<(), String> {
        let mut batch = WriteBatch::new();
        for (k, v) in entries {
            batch.put(k, v);
        }
        self.db
            .write(batch, false)
            .map_err(|e| format!("LevelDB write batch failed: {}", e))
    }

    /// 触发全库压缩整理
    pub fn compact_all(&self) -> Result<(), String> {
        self.db
            .compact_range(None, None)
            .map_err(|e| format!("LevelDB compact_range failed: {}", e))
    }

    /// 关闭数据库连接
    pub fn close(&self) -> Result<(), String> {
        self.db
            .close()
            .map_err(|e| format!("LevelDB close failed: {}", e))
    }
}