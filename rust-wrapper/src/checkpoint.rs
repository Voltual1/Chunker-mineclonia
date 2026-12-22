use byteorder::{LittleEndian, ReadBytesExt, WriteBytesExt};
use std::collections::HashSet;
use std::fs::{File, OpenOptions};
use std::io::{BufReader, BufWriter, Read, Write};
use std::path::{Path, PathBuf};

/// 单个 Chunk 的唯一标识 (dimension_id, chunk_x, chunk_z)
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct ChunkKey {
    pub dimension: i32,
    pub x: i32,
    pub z: i32,
}

/// Chunk 级断点续传管理器
/// 采用二进制追加日志 (12 bytes/chunk)，避免大存档占用过多内存
pub struct CheckpointManager {
    log_path: PathBuf,
    completed: HashSet<ChunkKey>,
    writer: Option<BufWriter<File>>,
}

impl CheckpointManager {
    /// 打开或恢复断点记录文件
    pub fn open<P: AsRef<Path>>(path: P) -> Result<Self, String> {
        let log_path = path.as_ref().to_path_buf();
        let mut completed = HashSet::new();

        if log_path.exists() {
            let file = File::open(&log_path)
                .map_err(|e| format!("Failed to open checkpoint file: {}", e))?;
            let mut reader = BufReader::new(file);

            loop {
                let dim = match reader.read_i32::<LittleEndian>() {
                    Ok(v) => v,
                    Err(ref e) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
                    Err(e) => return Err(format!("Checkpoint read error (dim): {}", e)),
                };
                let x = match reader.read_i32::<LittleEndian>() {
                    Ok(v) => v,
                    Err(_) => break, // 忽略末尾不完整的写入
                };
                let z = match reader.read_i32::<LittleEndian>() {
                    Ok(v) => v,
                    Err(_) => break,
                };
                completed.insert(ChunkKey { dimension: dim, x, z });
            }
        }

        if let Some(parent) = log_path.parent() {
            std::fs::create_dir_all(parent)
                .map_err(|e| format!("Failed to create checkpoint dir: {}", e))?;
        }

        let file = OpenOptions::new()
            .create(true)
            .append(true)
            .open(&log_path)
            .map_err(|e| format!("Failed to open checkpoint for append: {}", e))?;

        Ok(Self {
            log_path,
            completed,
            writer: Some(BufWriter::new(file)),
        })
    }

    /// 检查某个 Chunk 是否已经完成转换
    pub fn is_completed(&self, dimension: i32, x: i32, z: i32) -> bool {
        self.completed.contains(&ChunkKey { dimension, x, z })
    }

    /// 标记某个 Chunk 已完成并追加写入断点日志
    pub fn mark_completed(&mut self, dimension: i32, x: i32, z: i32) -> Result<(), String> {
        let key = ChunkKey { dimension, x, z };
        if self.completed.insert(key) {
            if let Some(ref mut writer) = self.writer {
                writer.write_i32::<LittleEndian>(dimension).map_err(|e| e.to_string())?;
                writer.write_i32::<LittleEndian>(x).map_err(|e| e.to_string())?;
                writer.write_i32::<LittleEndian>(z).map_err(|e| e.to_string())?;
            }
        }
        Ok(())
    }

    /// 刷盘断点日志
    pub fn flush(&mut self) -> Result<(), String> {
        if let Some(ref mut writer) = self.writer {
            writer.flush().map_err(|e| format!("Checkpoint flush failed: {}", e))?;
        }
        Ok(())
    }

    /// 清除断点文件并释放
    pub fn clear(mut self) -> Result<(), String> {
        drop(self.writer.take());
        if self.log_path.exists() {
            std::fs::remove_file(&self.log_path)
                .map_err(|e| format!("Failed to delete checkpoint file: {}", e))?;
        }
        self.completed.clear();
        Ok(())
    }

    /// 获取已完成 Chunk 数量
    pub fn completed_count(&self) -> usize {
        self.completed.len()
    }
}