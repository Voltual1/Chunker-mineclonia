use flate2::read::DeflateDecoder;
use flate2::write::DeflateEncoder;
use flate2::Compression;
use leveldb::compressor::{Compressor, CompressorId};
use leveldb::{CompactionMode, Options, WriteBatch, DB};
use std::io::{Read, Write};
use std::num::NonZeroU8;
use std::path::Path;
use std::sync::Arc;

use crate::checkpoint::CheckpointManager;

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

    /// 删除单个键
    pub fn delete(&self, key: &[u8]) -> Result<(), String> {
        self.db
            .delete(key)
            .map_err(|e| format!("LevelDB delete failed: {}", e))
    }

    /// 批量原子写入与删除
    /// puts: &[(key, value)]
    /// deletes: &[key]
    pub fn write_batch_ops(&self, puts: &[(Vec<u8>, Vec<u8>)], deletes: &[Vec<u8>]) -> Result<(), String> {
        let mut batch = WriteBatch::new();
        for (k, v) in puts {
            batch.put(k, v);
        }
        for k in deletes {
            batch.delete(k);
        }
        self.db
            .write(batch, false)
            .map_err(|e| format!("LevelDB write batch failed: {}", e))
    }

    /// 批量原子写入
    pub fn write_batch(&self, entries: &[(Vec<u8>, Vec<u8>)]) -> Result<(), String> {
        self.write_batch_ops(entries, &[])
    }

    /// 一次性原子写入单个 Column 的全部数据，并自动记录断点完成标记
    pub fn write_column_atomic(
        &self,
        dimension: i32,
        chunk_x: i32,
        chunk_z: i32,
        entries: &[(Vec<u8>, Vec<u8>)],
        checkpoint: Option<&mut CheckpointManager>,
    ) -> Result<(), String> {
        self.write_batch(entries)?;
        if let Some(cp) = checkpoint {
            cp.mark_completed(dimension, chunk_x, chunk_z)?;
        }
        Ok(())
    }

    /// 扫描数据库中所有包含版本键 (0x2C / 0x76) 的列坐标
    /// 返回值：每个 Chunk 编码为一个 (dimension_id, chunk_x, chunk_z) 元组
    pub fn scan_column_versions(&self) -> Result<Vec<(i32, i32, i32)>, String> {
        let mut result = Vec::new();
        let iter = self.db.new_iter().map_err(|e| e.to_string())?;

        for entry in iter.entries() {
            let (key, _) = entry.map_err(|e| e.to_string())?;
            let len = key.len();
            if len != 9 && len != 13 {
                continue;
            }

            // 过滤已知非 chunk 前缀
            if key.starts_with(b"map_")
                || key.starts_with(b"actorprefix")
                || key.starts_with(b"digp")
                || key == b"~local_player"
            {
                continue;
            }

            let type_byte = key[len - 1];
            // 0x2C (44) = Version, 0x76 (118) = Legacy Version
            if type_byte != 44 && type_byte != 118 {
                continue;
            }

            // 读取坐标
            let x = i32::from_le_bytes(key[0..4].try_into().unwrap());
            let z = i32::from_le_bytes(key[4..8].try_into().unwrap());
            let dimension = if len == 13 {
                i32::from_le_bytes(key[8..12].try_into().unwrap())
            } else {
                0 // Overworld
            };

            result.push((dimension, x, z));
        }

        Ok(result)
    }

    /// 根据前缀提取键值对列表（例如提取所有 "map_" 开头的地图 NBT）
    pub fn get_by_prefix(&self, prefix: &[u8]) -> Result<Vec<(Vec<u8>, Vec<u8>)>, String> {
        let mut results = Vec::new();
        let mut iter = self.db.new_iter().map_err(|e| e.to_string())?;
        iter.seek(prefix);

        while iter.valid() {
            if let Some(key) = iter.key() {
                if !key.starts_with(prefix) {
                    break;
                }
                if let Some(val) = iter.value() {
                    results.push((key.to_vec(), val.to_vec()));
                }
            } else {
                break;
            }
            iter.next();
        }

        iter.status().map_err(|e| e.to_string())?;
        Ok(results)
    }

    /// 分页提取全库键值对：从 start_key 开始向后读取最多 limit 项
    /// 返回值：Vec<(key, value)>
    pub fn scan_range(&self, start_key: Option<&[u8]>, limit: usize) -> Result<Vec<(Vec<u8>, Vec<u8>)>, String> {
        let mut results = Vec::with_capacity(limit.min(1024));
        let mut iter = self.db.new_iter().map_err(|e| e.to_string())?;
        if let Some(sk) = start_key {
            iter.seek(sk);
        } else {
            iter.seek_to_first();
        }

        while iter.valid() && results.len() < limit {
            if let (Some(k), Some(v)) = (iter.key(), iter.value()) {
                results.push((k.to_vec(), v.to_vec()));
            }
            iter.next();
        }

        iter.status().map_err(|e| e.to_string())?;
        Ok(results)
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