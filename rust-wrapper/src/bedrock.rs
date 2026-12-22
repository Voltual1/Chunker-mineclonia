use leveldb_mcpe::database::batch::{Batch, Writebatch};
use leveldb_mcpe::database::compaction::Compaction;
use leveldb_mcpe::database::kv::KV;
use leveldb_mcpe::database::options::{Compression, Options, ReadOptions, WriteOptions};
use leveldb_mcpe::database::Database;
use std::path::Path;

pub struct BedrockDbEngine {
    db: Database<'static, Vec<u8>>,
}

impl BedrockDbEngine {
    /// 打开 Bedrock LevelDB 数据库 (ZlibRaw 压缩)
    pub fn open<P: AsRef<Path>>(db_dir: P) -> Result<Self, String> {
        let path = db_dir.as_ref();
        std::fs::create_dir_all(path)
            .map_err(|e| format!("Failed to create Bedrock db dir: {}", e))?;

        let mut options = Options::new();
        options.create_if_missing = true;
        options.compression = Compression::ZlibRaw;
        options.block_size = Some(160 * 1024); // 160KB
        options.write_buffer_size = Some(64 * 1024 * 1024); // 移动端友好：64MB

        let db = Database::open(path, options)
            .map_err(|e| format!("Failed to open Bedrock LevelDB: {}", e))?;

        Ok(Self { db })
    }

    /// 写入单个键值对
    pub fn put(&self, key: &[u8], value: &[u8]) -> Result<(), String> {
        let write_opts = WriteOptions::new();
        self.db
            .put(write_opts, key.to_vec(), value)
            .map_err(|e| format!("LevelDB put failed: {}", e))
    }

    /// 读取单个键值对
    pub fn get(&self, key: &[u8]) -> Result<Option<Vec<u8>>, String> {
        let read_opts = ReadOptions::new();
        self.db
            .get(read_opts, key.to_vec())
            .map_err(|e| format!("LevelDB get failed: {}", e))
    }

    /// 批量写入一个 Chunk 内的所有键值（原子性写入）
    pub fn write_batch(&self, entries: &[(Vec<u8>, Vec<u8>)]) -> Result<(), String> {
        let mut batch = Writebatch::new();
        for (k, v) in entries {
            batch.put(k.clone(), v);
        }
        let write_opts = WriteOptions::new();
        self.db
            .write(write_opts, &batch)
            .map_err(|e| format!("LevelDB write_batch failed: {}", e))
    }

    /// 触发全库压缩
    pub fn compact_all(&self) {
        let start: Vec<u8> = vec![];
        let limit: Vec<u8> = vec![0xFF; 32];
        self.db.compact(&start, &limit);
    }
}