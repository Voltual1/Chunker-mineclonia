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

    /// 压缩并追加写入单个 Chunk 的 NBT 字节到 .mca 文件（4KB 扇区对齐）
    pub fn write_chunk_nbt(&self, chunk_x: i32, chunk_z: i32, nbt_bytes: &[u8]) -> Result<(), String> {
        let path = self.region_file_path(chunk_x, chunk_z);
        let is_new = !path.exists();

        let mut file = OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .open(&path)
            .map_err(|e| format!("Failed to open mca for write {:?}: {}", path, e))?;

        if is_new {
            // 初始化 8KB 文件头 (4KB 位置表 + 4KB 时间戳表)
            let empty_header = vec![0u8; 8192];
            file.write_all(&empty_header).map_err(|e| e.to_string())?;
        }

        // Zlib 压缩
        let mut encoder = ZlibEncoder::new(Vec::new(), Compression::default());
        encoder.write_all(nbt_bytes).map_err(|e| e.to_string())?;
        let compressed = encoder.finish().map_err(|e| e.to_string())?;

        let payload_len = compressed.len() + 1; // +1 byte for compression type
        let total_len = 4 + payload_len;
        let sectors_needed = ((total_len + 4095) / 4096) as u8;

        // 追加到文件末尾并对齐 4KB
        let file_len = file.seek(SeekFrom::End(0)).map_err(|e| e.to_string())?;
        let sector_offset = (file_len / 4096) as u32;

        file.write_u32::<BigEndian>(payload_len as u32).map_err(|e| e.to_string())?;
        file.write_u8(2).map_err(|e| e.to_string())?; // 2 = Zlib
        file.write_all(&compressed).map_err(|e| e.to_string())?;

        let padding = (sectors_needed as usize * 4096) - total_len;
        if padding > 0 {
            let pad_bytes = vec![0u8; padding];
            file.write_all(&pad_bytes).map_err(|e| e.to_string())?;
        }

        // 更新位置表
        let index = (((chunk_x & 31) + (chunk_z & 31) * 32) * 4) as u64;
        file.seek(SeekFrom::Start(index)).map_err(|e| e.to_string())?;
        file.write_u8(((sector_offset >> 16) & 0xFF) as u8).map_err(|e| e.to_string())?;
        file.write_u8(((sector_offset >> 8) & 0xFF) as u8).map_err(|e| e.to_string())?;
        file.write_u8((sector_offset & 0xFF) as u8).map_err(|e| e.to_string())?;
        file.write_u8(sectors_needed).map_err(|e| e.to_string())?;

        Ok(())
    }
}