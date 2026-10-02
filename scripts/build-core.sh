#!/usr/bin/env bash
#
# Cross-compile the `ptcore` Rust crate for Android and generate its UniFFI
# Kotlin bindings.
#
# Called from Gradle (`:app:buildRustCore`) and runnable by hand. The NDK path
# comes from the environment, never from a committed absolute path.

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE="$ROOT/core"
OUT_JNI="${1:-$ROOT/app/build/generated/jniLibs}"
OUT_KT="${2:-$ROOT/app/build/generated/uniffi}"
PROFILE="${CARGO_PROFILE:-release}"
API_LEVEL=26

sdk_dir() {
    if [[ -n "${ANDROID_HOME:-}" ]]; then echo "$ANDROID_HOME"; return; fi
    if [[ -n "${ANDROID_SDK_ROOT:-}" ]]; then echo "$ANDROID_SDK_ROOT"; return; fi
    if [[ -f "$ROOT/local.properties" ]]; then
        grep -E '^sdk\.dir=' "$ROOT/local.properties" | head -1 | cut -d= -f2-
        return
    fi
    echo ""
}

SDK="$(sdk_dir)"
if [[ -z "$SDK" || ! -d "$SDK" ]]; then
    echo "build-core: Android SDK not found. Set ANDROID_HOME or sdk.dir in local.properties." >&2
    exit 1
fi

# Highest installed NDK wins, so a machine with several does not need configuring.
NDK_DIR="$(ls -1d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
if [[ -z "$NDK_DIR" ]]; then
    echo "build-core: no NDK under $SDK/ndk." >&2
    exit 1
fi

HOST_TAG="darwin-x86_64"
case "$(uname -s)" in
    Linux) HOST_TAG="linux-x86_64" ;;
esac
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG"
if [[ ! -d "$TOOLCHAIN" ]]; then
    echo "build-core: NDK toolchain missing at $TOOLCHAIN" >&2
    exit 1
fi

export AR="$TOOLCHAIN/bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/bin/aarch64-linux-android${API_LEVEL}-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$TOOLCHAIN/bin/armv7a-linux-androideabi${API_LEVEL}-clang"
export CC_aarch64_linux_android="$TOOLCHAIN/bin/aarch64-linux-android${API_LEVEL}-clang"
export CC_armv7_linux_androideabi="$TOOLCHAIN/bin/armv7a-linux-androideabi${API_LEVEL}-clang"

# ABI ↔ Rust target, matching `ndk.abiFilters` in app/build.gradle.kts.
TARGETS=("aarch64-linux-android:arm64-v8a" "armv7-linux-androideabi:armeabi-v7a")

cd "$CORE"

for pair in "${TARGETS[@]}"; do
    target="${pair%%:*}"
    abi="${pair##*:}"
    echo "build-core: $target -> $abi"
    cargo build --target "$target" --profile "$PROFILE" --lib
    mkdir -p "$OUT_JNI/$abi"
    cp "target/$target/$PROFILE/libptcore.so" "$OUT_JNI/$abi/libptcore.so"
done

# The host build is what uniffi-bindgen reads metadata from, and it is also what
# the JVM unit tests load.
cargo build --profile "$PROFILE" --lib
HOST_LIB="$CORE/target/$PROFILE/libptcore.dylib"
[[ -f "$HOST_LIB" ]] || HOST_LIB="$CORE/target/$PROFILE/libptcore.so"

rm -rf "$OUT_KT"
mkdir -p "$OUT_KT"
cargo run --quiet --bin uniffi-bindgen -- generate \
    --library "$HOST_LIB" \
    --language kotlin \
    --no-format \
    --out-dir "$OUT_KT"

# The unit tests run on the JVM and load the host library through JNA.
HOST_RES="$ROOT/app/build/generated/hostLib"
mkdir -p "$HOST_RES"
cp "$HOST_LIB" "$HOST_RES/$(basename "$HOST_LIB")"

echo "build-core: done"
