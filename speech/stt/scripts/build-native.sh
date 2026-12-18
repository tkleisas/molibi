#!/usr/bin/env bash
# Builds transcribe.cpp (if needed) and the Cohere JNI wrapper for Linux desktop or Android.
#   scripts/build-native.sh desktop
#   scripts/build-native.sh android arm64-v8a
# transcribe.cpp source: TRANSCRIBE_CPP_DIR env, or a cached checkout, otherwise
# cloned at the pinned commit into <repo>/.cache/transcribe.cpp.
set -euo pipefail

MODE="${1:-desktop}"
ABI="${2:-arm64-v8a}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$MODULE_DIR/../.." && pwd)"
CACHE_DIR="$REPO_ROOT/.cache"
TRANSCRIBE_COMMIT="fcdf11ce393741db1bf7a84c9d3b6d74c6684866"
JOBS="$(nproc 2>/dev/null || echo 4)"

if [ -n "${TRANSCRIBE_CPP_DIR:-}" ] && [ -d "$TRANSCRIBE_CPP_DIR" ]; then
  TRANSCRIBE_SRC="$(cd "$TRANSCRIBE_CPP_DIR" && pwd)"
elif [ -d "$CACHE_DIR/transcribe.cpp" ]; then
  TRANSCRIBE_SRC="$CACHE_DIR/transcribe.cpp"
elif [ -d "$REPO_ROOT/../../LocalSpeechRecognition/engines/transcribe.cpp" ]; then
  TRANSCRIBE_SRC="$(cd "$REPO_ROOT/../../LocalSpeechRecognition/engines/transcribe.cpp" && pwd)"
else
  mkdir -p "$CACHE_DIR"
  git clone --filter=blob:none --no-checkout https://github.com/handy-computer/transcribe.cpp.git "$CACHE_DIR/transcribe.cpp"
  git -C "$CACHE_DIR/transcribe.cpp" checkout "$TRANSCRIBE_COMMIT"
  TRANSCRIBE_SRC="$CACHE_DIR/transcribe.cpp"
fi
TRANSCRIBE_INCLUDE="$TRANSCRIBE_SRC/include"

build_transcribe_desktop() {
  local dir="$CACHE_DIR/desktop-transcribe"
  if [ -f "$dir/src/libtranscribe.a" ]; then
    echo "$dir"
    return
  fi
  cmake -S "$TRANSCRIBE_SRC" -B "$dir" \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DGGML_NATIVE=ON \
    -DGGML_OPENMP=OFF -DGGML_OPENMP_FETCH=OFF -DTRANSCRIBE_BUILD_SHARED=OFF \
    -DTRANSCRIBE_BUILD_EXAMPLES=OFF -DTRANSCRIBE_BUILD_TOOLS=OFF \
    -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_REAL_MODEL_TESTS=OFF \
    -DTRANSCRIBE_ENABLE_VALIDATION_HOOKS=OFF >/dev/null
  cmake --build "$dir" --target transcribe -j"$JOBS"
  echo "$dir"
}

build_transcribe_android() {
  local sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
  local ndk
  ndk="$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
  if [ -z "$ndk" ]; then
    echo "Android NDK not found under $sdk/ndk" >&2
    exit 1
  fi
  local dir="$CACHE_DIR/android-transcribe-$ABI"
  if [ ! -f "$dir/src/libtranscribe.a" ]; then
    cmake -S "$TRANSCRIBE_SRC" -B "$dir" \
      -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
      -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-29 \
      -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
      -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_OPENMP_FETCH=OFF \
      -DTRANSCRIBE_BUILD_SHARED=OFF -DTRANSCRIBE_BUILD_EXAMPLES=OFF \
      -DTRANSCRIBE_BUILD_TOOLS=OFF -DTRANSCRIBE_BUILD_TESTS=OFF \
      -DTRANSCRIBE_BUILD_REAL_MODEL_TESTS=OFF \
      -DTRANSCRIBE_ENABLE_VALIDATION_HOOKS=OFF >/dev/null
    cmake --build "$dir" --target transcribe -j"$JOBS"
  fi
  echo "$dir"
}

if [ "$MODE" = "desktop" ]; then
  TRANS_DIR="$(build_transcribe_desktop | tail -1)"
  JDK_HOME="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}"
  BUILD_DIR="$CACHE_DIR/wrapper-desktop"
  cmake -S "$MODULE_DIR/native" -B "$BUILD_DIR" \
    -DCMAKE_BUILD_TYPE=Release \
    -DTRANSCRIBE_LIB_DIR="$TRANS_DIR" \
    -DTRANSCRIBE_INCLUDE_DIR="$TRANSCRIBE_INCLUDE" \
    -DJAVA_INCLUDE_PATH="$JDK_HOME/include" \
    -DJAVA_INCLUDE_PATH2="$JDK_HOME/include/linux" >/dev/null
  cmake --build "$BUILD_DIR" -j"$JOBS"
  mkdir -p "$MODULE_DIR/build/native-desktop"
  cp "$BUILD_DIR/libcohere_jni.so" "$MODULE_DIR/build/native-desktop/libcohere_jni.so"
  echo "Built $MODULE_DIR/build/native-desktop/libcohere_jni.so"
elif [ "$MODE" = "android" ]; then
  TRANS_DIR="$(build_transcribe_android | tail -1)"
  SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
  NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
  BUILD_DIR="$CACHE_DIR/wrapper-android-$ABI"
  cmake -S "$MODULE_DIR/native" -B "$BUILD_DIR" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-29 \
    -DCMAKE_BUILD_TYPE=Release \
    -DTRANSCRIBE_LIB_DIR="$TRANS_DIR" \
    -DTRANSCRIBE_INCLUDE_DIR="$TRANSCRIBE_INCLUDE" >/dev/null
  cmake --build "$BUILD_DIR" -j"$JOBS"
  mkdir -p "$MODULE_DIR/build/generated/jniLibs/$ABI"
  cp "$BUILD_DIR/libcohere_jni.so" "$MODULE_DIR/build/generated/jniLibs/$ABI/libcohere_jni.so"
  echo "Built $MODULE_DIR/build/generated/jniLibs/$ABI/libcohere_jni.so"
else
  echo "Usage: $0 desktop | android [abi]" >&2
  exit 2
fi
