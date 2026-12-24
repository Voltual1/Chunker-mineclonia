pub mod bedrock;
pub mod checkpoint;
pub mod java_mca;

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jint, jlong, jsize};
use jni::JNIEnv;
use log::{error, info};
use once_cell::sync::Lazy;
use std::collections::HashMap;
use std::path::Path;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::Mutex;

use crate::bedrock::BedrockDbEngine;
use crate::checkpoint::CheckpointManager;
use crate::java_mca::JavaMcaEngine;

static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
static BEDROCK_ENGINES: Lazy<Mutex<HashMap<i64, BedrockDbEngine>>> =
    Lazy::new(|| Mutex::new(HashMap::new()));
static JAVA_MCA_ENGINES: Lazy<Mutex<HashMap<i64, JavaMcaEngine>>> =
    Lazy::new(|| Mutex::new(HashMap::new()));
static CHECKPOINTS: Lazy<Mutex<HashMap<i64, CheckpointManager>>> =
    Lazy::new(|| Mutex::new(HashMap::new()));

#[no_mangle]
pub extern "system" fn JNI_OnLoad(_vm: jni::JavaVM, _reserved: *mut std::ffi::c_void) -> jni::sys::jint {
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag("RustWrapper"),
    );
    info!("Chunker rust-wrapper JNI Bridge Loaded (bedrock-crustaceans/leveldb)");
    jni::sys::JNI_VERSION_1_6
}

// =========================================================================
// Checkpoint API
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_openCheckpoint(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jlong {
    let path_str: String = match env.get_string(&path) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };

    match CheckpointManager::open(&path_str) {
        Ok(mgr) => {
            let handle = NEXT_HANDLE.fetch_add(1, Ordering::SeqCst);
            CHECKPOINTS.lock().unwrap().insert(handle, mgr);
            handle
        }
        Err(e) => {
            error!("openCheckpoint failed: {}", e);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_isChunkCompleted(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    dimension: jint,
    x: jint,
    z: jint,
) -> jboolean {
    let map = CHECKPOINTS.lock().unwrap();
    if let Some(mgr) = map.get(&handle) {
        if mgr.is_completed(dimension, x, z) {
            return jni::sys::JNI_TRUE;
        }
    }
    jni::sys::JNI_FALSE
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_markChunkCompleted(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    dimension: jint,
    x: jint,
    z: jint,
) -> jboolean {
    let mut map = CHECKPOINTS.lock().unwrap();
    if let Some(mgr) = map.get_mut(&handle) {
        if mgr.mark_completed(dimension, x, z).is_ok() {
            return jni::sys::JNI_TRUE;
        }
    }
    jni::sys::JNI_FALSE
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_clearCheckpoint(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    let mut map = CHECKPOINTS.lock().unwrap();
    if let Some(mgr) = map.remove(&handle) {
        return if mgr.clear().is_ok() {
            jni::sys::JNI_TRUE
        } else {
            jni::sys::JNI_FALSE
        };
    }
    jni::sys::JNI_FALSE
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_closeCheckpoint(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let mut map = CHECKPOINTS.lock().unwrap();
    if let Some(mut mgr) = map.remove(&handle) {
        let _ = mgr.flush();
    }
}

// =========================================================================
// Bedrock LevelDB API
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_openBedrockDb(
    mut env: JNIEnv,
    _class: JClass,
    db_path: JString,
) -> jlong {
    let path_str: String = match env.get_string(&db_path) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };

    match BedrockDbEngine::open(&path_str) {
        Ok(engine) => {
            let handle = NEXT_HANDLE.fetch_add(1, Ordering::SeqCst);
            BEDROCK_ENGINES.lock().unwrap().insert(handle, engine);
            handle
        }
        Err(e) => {
            error!("openBedrockDb failed: {}", e);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_bedrockPut(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    key: JByteArray,
    value: JByteArray,
) -> jboolean {
    let k = match env.convert_byte_array(&key) {
        Ok(v) => v,
        Err(_) => return jni::sys::JNI_FALSE,
    };
    let v = match env.convert_byte_array(&value) {
        Ok(v) => v,
        Err(_) => return jni::sys::JNI_FALSE,
    };

    let map = BEDROCK_ENGINES.lock().unwrap();
    if let Some(engine) = map.get(&handle) {
        if engine.put(&k, &v).is_ok() {
            return jni::sys::JNI_TRUE;
        }
    }
    jni::sys::JNI_FALSE
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_bedrockGet(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    key: JByteArray,
) -> jni::sys::jbyteArray {
    let k = match env.convert_byte_array(&key) {
        Ok(v) => v,
        Err(_) => return std::ptr::null_mut(),
    };

    let map = BEDROCK_ENGINES.lock().unwrap();
    if let Some(engine) = map.get(&handle) {
        if let Ok(Some(val)) = engine.get(&k) {
            if let Ok(arr) = env.byte_array_from_slice(&val) {
                return arr.into_raw();
            }
        }
    }
    std::ptr::null_mut()
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_bedrockDelete(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    key: JByteArray,
) -> jboolean {
    let k = match env.convert_byte_array(&key) {
        Ok(v) => v,
        Err(_) => return jni::sys::JNI_FALSE,
    };

    let map = BEDROCK_ENGINES.lock().unwrap();
    if let Some(engine) = map.get(&handle) {
        if engine.delete(&k).is_ok() {
            return jni::sys::JNI_TRUE;
        }
    }
    jni::sys::JNI_FALSE
}

/// 支持同时批处理 Put 和 Delete
/// batch_payload 格式：
/// [op_type(1 byte: 1=Put, 2=Delete), key_len(4), key, (val_len(4), val 仅当 op_type==1), ...]
#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_bedrockWriteBatchOps(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    batch_payload: JByteArray,
) -> jboolean {
    let raw = match env.convert_byte_array(&batch_payload) {
        Ok(v) => v,
        Err(_) => return jni::sys::JNI_FALSE,
    };

    let mut puts = Vec::new();
    let mut deletes = Vec::new();
    let mut cursor = 0;
    while cursor < raw.len() {
        let op_type = raw[cursor];
        cursor += 1;
        if cursor + 4 > raw.len() { break; }
        let k_len = u32::from_le_bytes(raw[cursor..cursor + 4].try_into().unwrap()) as usize;
        cursor += 4;
        if cursor + k_len > raw.len() { break; }
        let k = raw[cursor..cursor + k_len].to_vec();
        cursor += k_len;

        if op_type == 1 {
            // Put
            if cursor + 4 > raw.len() { break; }
            let v_len = u32::from_le_bytes(raw[cursor..cursor + 4].try_into().unwrap()) as usize;
            cursor += 4;
            if cursor + v_len > raw.len() { break; }
            let v = raw[cursor..cursor + v_len].to_vec();
            cursor += v_len;
            puts.push((k, v));
        } else if op_type == 2 {
            // Delete
            deletes.push(k);
        }
    }

    let map = BEDROCK_ENGINES.lock().unwrap();
    let Some(engine) = map.get(&handle) else {
        return jni::sys::JNI_FALSE;
    };

    if engine.write_batch_ops(&puts, &deletes).is_ok() {
        jni::sys::JNI_TRUE
    } else {
        jni::sys::JNI_FALSE
    }
}

/// 一次性写入一个 Column 的全部 Key-Value 并在成功后原子记入 Checkpoint
/// payload 格式：[key1_len(4), key1, val1_len(4), val1, key2_len(4), ...]
#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_bedrockWriteColumnBatch(
    env: JNIEnv,
    _class: JClass,
    db_handle: jlong,
    checkpoint_handle: jlong,
    dimension: jint,
    chunk_x: jint,
    chunk_z: jint,
    batch_payload: JByteArray,
) -> jboolean {
    let raw = match env.convert_byte_array(&batch_payload) {
        Ok(v) => v,
        Err(_) => return jni::sys::JNI_FALSE,
    };

    let mut entries = Vec::new();
    let mut cursor = 0;
    while cursor + 4 <= raw.len() {
        let k_len = u32::from_le_bytes(raw[cursor..cursor + 4].try_into().unwrap()) as usize;
        cursor += 4;
        if cursor + k_len > raw.len() { break; }
        let k = raw[cursor..cursor + k_len].to_vec();
        cursor += k_len;

        if cursor + 4 > raw.len() { break; }
        let v_len = u32::from_le_bytes(raw[cursor..cursor + 4].try_into().unwrap()) as usize;
        cursor += 4;
        if cursor + v_len > raw.len() { break; }
        let v = raw[cursor..cursor + v_len].to_vec();
        cursor += v_len;

        entries.push((k, v));
    }

    let db_map = BEDROCK_ENGINES.lock().unwrap();
    let Some(engine) = db_map.get(&db_handle) else {
        return jni::sys::JNI_FALSE;
    };

    let mut cp_map = CHECKPOINTS.lock().unwrap();
    let cp_opt = cp_map.get_mut(&checkpoint_handle);

    match engine.write_column_atomic(dimension, chunk_x, chunk_z, &entries, cp_opt) {
        Ok(_) => jni::sys::JNI_TRUE,
        Err(e) => {
            error!("bedrockWriteColumnBatch failed: {}", e);
            jni::sys::JNI_FALSE
        }
    }
}

/// 扫描库中包含版本键的所有 Chunk 坐标，返回长整型数组：高 32 位 chunk_x，低 32 位 chunk_z
#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_bedrockScanColumnVersions(
    env: JNIEnv,
    _class: JClass,
    db_handle: jlong,
    dimension_filter: jint,
) -> jni::sys::jlongArray {
    let db_map = BEDROCK_ENGINES.lock().unwrap();
    let Some(engine) = db_map.get(&db_handle) else {
        return std::ptr::null_mut();
    };

    match engine.scan_column_versions() {
        Ok(chunks) => {
            let packed: Vec<i64> = chunks
                .into_iter()
                .filter(|&(dim, _, _)| dim == dimension_filter)
                .map(|(_, x, z)| ((x as i64) << 32) | ((z as i64) & 0xFFFFFFFF))
                .collect();

            if let Ok(arr) = env.new_long_array(packed.len() as i32) {
                if env.set_long_array_region(&arr, 0, &packed).is_ok() {
                    return arr.into_raw();
                }
            }
            std::ptr::null_mut()
        }
        Err(e) => {
            error!("bedrockScanColumnVersions failed: {}", e);
            std::ptr::null_mut()
        }
    }
}

/// 根据前缀提取键值对列表（序列化为交替的 byte 数组矩阵）
#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_bedrockGetByPrefix(
    mut env: JNIEnv,
    _class: JClass,
    db_handle: jlong,
    prefix: JByteArray,
) -> jni::sys::jobjectArray {
    let p = match env.convert_byte_array(&prefix) {
        Ok(v) => v,
        Err(_) => return std::ptr::null_mut(),
    };

    let db_map = BEDROCK_ENGINES.lock().unwrap();
    let Some(engine) = db_map.get(&db_handle) else {
        return std::ptr::null_mut();
    };

    match engine.get_by_prefix(&p) {
        Ok(kvs) => {
            let byte_array_class = match env.find_class("[B") {
                Ok(c) => c,
                Err(_) => return std::ptr::null_mut(),
            };
            let count = (kvs.len() * 2) as i32;
            let obj_array = match env.new_object_array(count, byte_array_class, JByteArray::default()) {
                Ok(a) => a,
                Err(_) => return std::ptr::null_mut(),
            };

            for (idx, (k, v)) in kvs.into_iter().enumerate() {
                let k_arr = env.byte_array_from_slice(&k).unwrap();
                let v_arr = env.byte_array_from_slice(&v).unwrap();
                let _ = env.set_object_array_element(&obj_array, (idx * 2) as i32, k_arr);
                let _ = env.set_object_array_element(&obj_array, (idx * 2 + 1) as i32, v_arr);
            }

            obj_array.into_raw()
        }
        Err(e) => {
            error!("bedrockGetByPrefix failed: {}", e);
            std::ptr::null_mut()
        }
    }
}

/// 分页扫描全库键值对：从 start_key 开始扫描 limit 个 entry
#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_bedrockScanRange(
    mut env: JNIEnv,
    _class: JClass,
    db_handle: jlong,
    start_key: JByteArray,
    limit: jint,
) -> jni::sys::jobjectArray {
    let sk = if start_key.is_null() {
        None
    } else {
        match env.convert_byte_array(&start_key) {
            Ok(v) => Some(v),
            Err(_) => None,
        }
    };

    let db_map = BEDROCK_ENGINES.lock().unwrap();
    let Some(engine) = db_map.get(&db_handle) else {
        return std::ptr::null_mut();
    };

    match engine.scan_range(sk.as_deref(), limit as usize) {
        Ok(kvs) => {
            let byte_array_class = match env.find_class("[B") {
                Ok(c) => c,
                Err(_) => return std::ptr::null_mut(),
            };
            let count = (kvs.len() * 2) as i32;
            let obj_array = match env.new_object_array(count, byte_array_class, JByteArray::default()) {
                Ok(a) => a,
                Err(_) => return std::ptr::null_mut(),
            };

            for (idx, (k, v)) in kvs.into_iter().enumerate() {
                let k_arr = env.byte_array_from_slice(&k).unwrap();
                let v_arr = env.byte_array_from_slice(&v).unwrap();
                let _ = env.set_object_array_element(&obj_array, (idx * 2) as i32, k_arr);
                let _ = env.set_object_array_element(&obj_array, (idx * 2 + 1) as i32, v_arr);
            }

            obj_array.into_raw()
        }
        Err(e) => {
            error!("bedrockScanRange failed: {}", e);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_bedrockCompactAll(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    let map = BEDROCK_ENGINES.lock().unwrap();
    if let Some(engine) = map.get(&handle) {
        if engine.compact_all().is_ok() {
            return jni::sys::JNI_TRUE;
        }
    }
    jni::sys::JNI_FALSE
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_closeBedrockDb(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let mut map = BEDROCK_ENGINES.lock().unwrap();
    if let Some(engine) = map.remove(&handle) {
        let _ = engine.close();
    }
}

// =========================================================================
// Java MCA API
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_openJavaMca(
    mut env: JNIEnv,
    _class: JClass,
    region_dir: JString,
) -> jlong {
    let path_str: String = match env.get_string(&region_dir) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };

    match JavaMcaEngine::new(&path_str) {
        Ok(engine) => {
            let handle = NEXT_HANDLE.fetch_add(1, Ordering::SeqCst);
            JAVA_MCA_ENGINES.lock().unwrap().insert(handle, engine);
            handle
        }
        Err(e) => {
            error!("openJavaMca failed: {}", e);
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_mcaListChunks(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    mca_path: JString,
) -> jni::sys::jlongArray {
    let path_str: String = match env.get_string(&mca_path) {
        Ok(s) => s.into(),
        Err(_) => return std::ptr::null_mut(),
    };

    let map = JAVA_MCA_ENGINES.lock().unwrap();
    let Some(engine) = map.get(&handle) else {
        return std::ptr::null_mut();
    };

    match engine.list_chunks_in_mca(Path::new(&path_str)) {
        Ok(chunks) => {
            let packed: Vec<i64> = chunks
                .into_iter()
                .map(|(x, z)| ((x as i64) << 32) | ((z as i64) & 0xFFFFFFFF))
                .collect();

            if let Ok(arr) = env.new_long_array(packed.len() as i32) {
                if env.set_long_array_region(&arr, 0, &packed).is_ok() {
                    return arr.into_raw();
                }
            }
            std::ptr::null_mut()
        }
        Err(e) => {
            error!("mcaListChunks failed: {}", e);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_javaReadChunkNbt(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    chunk_x: jint,
    chunk_z: jint,
) -> jni::sys::jbyteArray {
    let map = JAVA_MCA_ENGINES.lock().unwrap();
    if let Some(engine) = map.get(&handle) {
        if let Ok(Some(nbt)) = engine.read_chunk_nbt(chunk_x, chunk_z) {
            if let Ok(arr) = env.byte_array_from_slice(&nbt) {
                return arr.into_raw();
            }
        }
    }
    std::ptr::null_mut()
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_javaWriteChunkNbt(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    chunk_x: jint,
    chunk_z: jint,
    nbt_bytes: JByteArray,
) -> jboolean {
    let data = match env.convert_byte_array(&nbt_bytes) {
        Ok(v) => v,
        Err(_) => return jni::sys::JNI_FALSE,
    };

    let map = JAVA_MCA_ENGINES.lock().unwrap();
    if let Some(engine) = map.get(&handle) {
        if engine.write_chunk_nbt(chunk_x, chunk_z, &data).is_ok() {
            return jni::sys::JNI_TRUE;
        }
    }
    jni::sys::JNI_FALSE
}

#[no_mangle]
pub extern "system" fn Java_me_voltual_chunker_nativeio_RustWrapperLib_closeJavaMca(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    JAVA_MCA_ENGINES.lock().unwrap().remove(&handle);
}