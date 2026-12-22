#!/bin/bash
set -e

BASEDIR=$(dirname "$0")
cd "$BASEDIR"
BASEDIR=$(pwd)

# 临时将 Cargo 工具链加入 PATH（与 build-mcl-rust.sh 共享 tools/ 缓存）
export CARGO_HOME="$BASEDIR/tools/.cargo"
export RUSTUP_HOME="$BASEDIR/tools/.rustup"
export PATH="$CARGO_HOME/bin:$PATH"

echo "=== 1. Setting up Rust Toolchain ==="
if [ ! -f "tools/rustup.sh" ]; then
    mkdir -p tools/.cargo tools/.rustup
    curl https://sh.rustup.rs -sSf > tools/rustup.sh
    chmod +x tools/rustup.sh
    sh tools/rustup.sh --no-modify-path -y
fi
rustup default stable
rustup target add aarch64-linux-android
rustup target add armv7-linux-androideabi

echo "=== 2. Configuring Android NDK using cargo-ndk ==="
if ! command -v cargo-ndk &> /dev/null; then
    cargo install cargo-ndk
fi

# 确定 NDK 路径
if [ -z "$ANDROID_NDK_HOME" ]; then
    if [ -n "$ANDROID_NDK" ]; then
        export ANDROID_NDK_HOME="$ANDROID_NDK"
    elif [ -n "$ANDROID_NDK_LATEST_HOME" ]; then
        export ANDROID_NDK_HOME="$ANDROID_NDK_LATEST_HOME"
    else
        echo "Error: ANDROID_NDK_HOME is not set. Please set it to your NDK path."
        exit 1
    fi
fi
echo "Using NDK at: $ANDROID_NDK_HOME"

echo "=== 3. Building rust-wrapper JNI Shared Library ==="
cd rust-wrapper

export CMAKE_POLICY_VERSION_MINIMUM=3.5

# --- 编译 arm64-v8a ---
echo "Building librust_wrapper.so for arm64-v8a..."
cargo ndk -t arm64-v8a --platform 30 build --lib --release

# --- 编译 armeabi-v7a ---
echo "Building librust_wrapper.so for armeabi-v7a..."
cargo ndk -t armeabi-v7a --platform 30 build --lib --release

echo "=== 4. Moving compiled .so to Android jniLibs ==="
JNILIBS_V8A_DIR="$BASEDIR/android/src/main/jniLibs/arm64-v8a"
mkdir -p "$JNILIBS_V8A_DIR"
cp target/aarch64-linux-android/release/librust_wrapper.so "$JNILIBS_V8A_DIR/"

JNILIBS_V7A_DIR="$BASEDIR/android/src/main/jniLibs/armeabi-v7a"
mkdir -p "$JNILIBS_V7A_DIR"
cp target/armv7-linux-androideabi/release/librust_wrapper.so "$JNILIBS_V7A_DIR/"

echo "=== Compilation finished! ==="
ls -lh "$JNILIBS_V8A_DIR/librust_wrapper.so"
ls -lh "$JNILIBS_V7A_DIR/librust_wrapper.so"
