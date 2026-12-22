pub mod bedrock;
pub mod checkpoint;
pub mod java_mca;

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jint, jlong};
use jni::JNIEnv;
use log::{error, info};
use once_cell::sync::Lazy;
use std::collections::HashMap;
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