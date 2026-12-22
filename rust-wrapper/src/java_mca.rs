use byteorder::{BigEndian, ReadBytesExt, WriteBytesExt};
use flate2::read::{GzDecoder, ZlibDecoder};
use flate2::write::ZlibEncoder;
use flate2::Compression;
use std::fs::{File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

pub struct JavaMcaEngine {
    region_dir: PathBuf,
}

impl JavaMcaEngine {
    pub fn new<P: AsRef<Path>>(region_dir: P) -> Result<Self, String> {
        let path = region_dir.as_ref().to_path_buf();
        std::fs::create_dir_all(&path)
            .map_err(|e| format!("Failed to create region dir: {}", e))?;
        Ok(Self { region_dir: path })
    }

    /// 根据 Chunk 坐标获取对应的 .mca 文件路径
    pub fn region_file_path(&self, chunk_x: i32, chunk_z: i32) -> PathBuf {
        let rx = chunk_x >> 5;
        let rz = chunk_z >> 5;
        self.region_dir.join(format!("r.{}.{}.mca", rx, rz))
    }

    /// 扫描指定的 .mca 文件，快速获取其包含的所有有效 Chunk 列表 (chunk_x, chunk_z)
    pub fn list_chunks_in_mca(&self, mca_path: &Path) -> Result<Vec<(i32, i32)>, String> {
        if !mca_path.exists() {
            return Ok(Vec::new());
        }

        let file_name = mca_path
            .file_name()
            .and_then(|n| n.to_str())
            .ok_or_else(|| "Invalid MCA file name".to_string())?;

        let parts: Vec<&str> = file_name.split('.').collect();
        if parts.len() < 4 || parts[0] != "r" || parts[3] != "mca" {
            return Ok(Vec::new());
        }

        let rx: i32 = parts[1].parse().map_err(|e| format!("Invalid region X: {}", e))?;
        let rz: i32 = parts[2].parse().map_err(|e| format!("Invalid region Z: {}", e))?;

        let mut file = File::open(mca_path).map_err(|e| e.to_string())?;
        let mut header = [0u8; 4096];
        if file.read_exact(&mut header).is_err() {
            return Ok(Vec::new());
        }

        let mut chunks = Vec::new();
        for cz in 0..32 {
            for cx in 0..32 {
                let idx = ((cx + cz * 32) * 4) as usize;
                let offset = ((header[idx] as u32) << 16)
                    | ((header[idx + 1] as u32) << 8)
                    | (header[idx + 2] as u32);
                let sector_count = header[idx + 3];

                if offset != 0 && sector_count != 0 {
                    chunks.push(((rx << 5) + cx, (rz << 5) + cz));
                }
            }
        }

        Ok(chunks)
    }

    /// 读取并解压单个 Chunk 的原始 NBT 字节
    pub fn read_chunk_nbt(&self, chunk_x: i32, chunk_z: i32) -> Result<Option<Vec<u8>>, String> {
        let path = self.region_file_path(chunk_x, chunk_z);
        if !path.exists() {
            return Ok(None);
        }

        let mut file = File::open(&path)
            .map_err(|e| format!("Failed to open mca file {:?}: {}", path, e))?;

        let index = (((chunk_x & 31) + (chunk_z & 31) * 32) * 4) as u64;
        file.seek(SeekFrom::Start(index)).map_err(|e| e.to_string())?;

        let mut header = [0u8; 4];
        if file.read_exact(&mut header).is_err() {
            return Ok(None);
        }

        let sector_offset = ((header[0] as u64) << 16) | ((header[1] as u64) << 8) | (header[2] as u64);
        if sector_offset == 0 {
            return Ok(None);
        }

        file.seek(SeekFrom::Start(sector_offset * 4096)).map_err(|e| e.to_string())?;
        let length = file.read_u32::<BigEndian>().map_err(|e| e.to_string())?;
        let compression_type = file.read_u8().map_err(|e| e.to_string())?;

        let mut compressed = vec![0u8; (length - 1) as usize];
        file.read_exact(&mut compressed).map_err(|e| e.to_string())?;

        let mut decompressed = Vec::new();
        match compression_type {
            1 => {
                let mut decoder = GzDecoder::new(&compressed[..]);
                decoder.read_to_end(&mut decompressed).map_err(|e| e.to_string())?;
            }
            2 => {
                let mut decoder = ZlibDecoder::new(&compressed[..]);
                decoder.read_to_end(&mut decompressed).map_err(|e| e.to_string())?;
            }
            _ => return Err(format!("Unsupported MCA compression type: {}", compression_type)),
        }

        Ok(Some(decompressed))
    }

    /// 压缩并写入单个 Chunk 的 NBT 字节，使用标准的扇区对齐更新逻辑
    pub fn write_chunk_nbt(&self, chunk_x: i32, chunk_z: i32, nbt_bytes: &[u8]) -> Result<(), String> {
        let path = self.region_file_path(chunk_x, chunk_z);

        let mut file = OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .open(&path)
            .map_err(|e| format!("Failed to open mca for write {:?}: {}", path, e))?;

        let file_len = file.metadata().map_err(|e| e.to_string())?.len();
        if file_len < 8192 {
            file.set_len(8192).map_err(|e| e.to_string())?;
            file.seek(SeekFrom::Start(0)).map_err(|e| e.to_string())?;
            file.write_all(&vec![0u8; 8192]).map_err(|e| e.to_string())?;
        }

        // Zlib 压缩
        let mut encoder = ZlibEncoder::new(Vec::new(), Compression::default());
        encoder.write_all(nbt_bytes).map_err(|e| e.to_string())?;
        let compressed = encoder.finish().map_err(|e| e.to_string())?;

        let payload_len = compressed.len() + 1; // +1 byte 代表压缩算法 (2 = Zlib)
        let total_len = 4 + payload_len; // 4 bytes 长度头 + payload
        let sectors_needed = ((total_len + 4095) / 4096) as usize;

        // 读取现有的 4096 字节位置表
        file.seek(SeekFrom::Start(0)).map_err(|e| e.to_string())?;
        let mut loc_table = [0u8; 4096];
        file.read_exact(&mut loc_table).map_err(|e| e.to_string())?;

        let chunk_index = (((chunk_x & 31) + (chunk_z & 31) * 32) * 4) as usize;
        let old_sector_offset = (((loc_table[chunk_index] as usize) << 16)
            | ((loc_table[chunk_index + 1] as usize) << 8)
            | (loc_table[chunk_index + 2] as usize)) as usize;
        let old_sector_count = loc_table[chunk_index + 3] as usize;

        // 寻找满足 sectors_needed 的扇区偏移
        let write_sector = if old_sector_count >= sectors_needed && old_sector_offset >= 2 {
            // 原有扇区空间足够，原地复用
            old_sector_offset
        } else {
            // 在文件末尾按 4KB 对齐追加
            let cur_file_len = file.seek(SeekFrom::End(0)).map_err(|e| e.to_string())?;
            let mut sec = (cur_file_len / 4096) as usize;
            if sec < 2 {
                sec = 2;
            }
            sec
        };

        // 写入 Chunk 数据
        file.seek(SeekFrom::Start((write_sector * 4096) as u64)).map_err(|e| e.to_string())?;
        file.write_u32::<BigEndian>(payload_len as u32).map_err(|e| e.to_string())?;
        file.write_u8(2).map_err(|e| e.to_string())?;
        file.write_all(&compressed).map_err(|e| e.to_string())?;

        // 填充 4KB 扇区对齐空白
        let padding = (sectors_needed * 4096) - total_len;
        if padding > 0 {
            file.write_all(&vec![0u8; padding]).map_err(|e| e.to_string())?;
        }

        // 更新位置表
        loc_table[chunk_index] = ((write_sector >> 16) & 0xFF) as u8;
        loc_table[chunk_index + 1] = ((write_sector >> 8) & 0xFF) as u8;
        loc_table[chunk_index + 2] = (write_sector & 0xFF) as u8;
        loc_table[chunk_index + 3] = sectors_needed as u8;

        file.seek(SeekFrom::Start(0)).map_err(|e| e.to_string())?;
        file.write_all(&loc_table).map_err(|e| e.to_string())?;

        // 更新时间戳表
        let timestamp = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs() as u32)
            .unwrap_or(0);
        file.seek(SeekFrom::Start(4096 + chunk_index as u64)).map_err(|e| e.to_string())?;
        file.write_u32::<BigEndian>(timestamp).map_err(|e| e.to_string())?;

        Ok(())
    }
}