#!/usr/bin/env bash
#
# Rebuild the vendored Qualcomm Hexagon (HTP) prebuilts for the app.
#
# Produces exactly the two files the app ships:
#   android/app/hexagon/arm64-v8a/libggml-hexagon.so        (host-side HTP backend)
#   android/app/src/main/assets/hexagon/libggml-htp-v81.so  (v81 HTP skel, DSP-side)
#
# This cannot run on the Mac or in CI: the skel is built with Qualcomm's Hexagon
# SDK toolchain (hexagon-clang + QURT compute dirs + toolv21 prebuilt libs), which
# ships only inside Qualcomm's public container image. The container is
# linux/amd64, so on Apple Silicon it runs under QEMU — ~45 min on 2 cores.
#
#   ./android/app/hexagon/rebuild.sh
#
# Requires: docker (with docker desktop running), ~5 GB free disk.
#
# Note on cmake: the image's own cmake (3.31.6) SEGFAULTS under qemu-user
# (kwsys Process thread + epoll_pwait EINTR). The script downloads cmake 3.28.6
# into the build dir and puts it first on PATH — do not "simplify" that away.
#
# Only `ggml-hexagon` + `htp-v81` are targeted. The standalone `llama-cli` /
# `llama-bench` bench binaries (used by the Phase-0 A/B) need tools/, common/ and
# scripts/ overlaid from a complete llama.cpp checkout plus a stubbed-out web UI
# (`tools/server/ui_validate_assets` fails on the half-downloaded HF asset
# bundle); the app does not need them, so this recipe leaves LLAMA_BUILD_SERVER
# off and skips that whole class of problems.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
LLAMA_TREE="$REPO_ROOT/android/app/cpp/llama.cpp"
BUILD_DIR="${HEXAGON_BUILD_DIR:-$HOME/.cache/voicepad-hexagon-build}"
IMAGE="${HEXAGON_IMAGE:-ghcr.io/snapdragon-toolchain/arm64-android:v0.8}"

if [[ ! -d "$LLAMA_TREE/ggml/src/ggml-hexagon" ]]; then
    echo "error: $LLAMA_TREE does not look like a llama.cpp tree" >&2
    exit 1
fi

rm -rf "$BUILD_DIR/src"
mkdir -p "$BUILD_DIR/src"
echo "==> staging llama.cpp into $BUILD_DIR/src"
# A copy, never an in-place build: vendored-tree hygiene (git status stays clean).
rsync -a --exclude 'build*' --exclude '.git' "$LLAMA_TREE"/ "$BUILD_DIR/src"/

echo "==> docker run ($IMAGE)"
docker run --rm --platform linux/amd64 \
    -v "$BUILD_DIR:/workspace" \
    "$IMAGE" \
    bash -lc '
set -euo pipefail

CMAKE_VERSION=3.28.6
CMAKE_DIR=/workspace/tools/cmake-${CMAKE_VERSION}-linux-x86_64
if [ ! -x "${CMAKE_DIR}/bin/cmake" ]; then
    echo "==> fetching cmake ${CMAKE_VERSION}"
    mkdir -p /workspace/tools
    curl -fsSL "https://github.com/Kitware/CMake/releases/download/v${CMAKE_VERSION}/cmake-${CMAKE_VERSION}-linux-x86_64.tar.gz" \
        | tar -xz -C /workspace/tools
fi
export PATH="${CMAKE_DIR}/bin:${PATH}"
cmake --version | head -1

export HEXAGON_SDK_ROOT=/opt/hexagon/6.7.0.0
export HEXAGON_TOOLS_ROOT=/opt/hexagon/6.7.0.0/tools/HEXAGON_Tools/21.0.04
cd /workspace/src
rm -rf build-hexagon

# The flags that matter (README.md has the full provenance):
#   GGML_HEXAGON=ON      build the HTP backend + skel
#   GGML_OPENCL=OFF      no OpenCL
#   GGML_NATIVE=OFF      NEVER -march=native: one APK ships to SD865 *and* SM8850,
#                        armv8.7a instructions SIGILL on the older core. Baseline
#                        armv8-a is what the NDK toolchain defaults to.
#   HEXAGON_SDK_ROOT / HEXAGON_TOOLS_ROOT must be CMake cache vars, not just env
#                        (ggml-hexagon/CMakeLists.txt reads them as variables).
#   PREBUILT_LIB_DIR     the SDK'"'"'s hexagon_fun.cmake does string(FIND) on it and
#                        fails when it is empty at host configure time.
cmake -B build-hexagon -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-28 \
    -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_SHARED_LIBS=ON \
    -DGGML_HEXAGON=ON \
    -DGGML_OPENCL=OFF \
    -DGGML_NATIVE=OFF \
    -DGGML_OPENMP=OFF \
    -DGGML_BACKEND_DL=OFF \
    -DHEXAGON_SDK_ROOT="$HEXAGON_SDK_ROOT" \
    -DHEXAGON_TOOLS_ROOT="$HEXAGON_TOOLS_ROOT" \
    -DPREBUILT_LIB_DIR=toolv21_v81 \
    -DLLAMA_CURL=OFF \
    -DLLAMA_BUILD_TESTS=OFF \
    -DLLAMA_BUILD_EXAMPLES=OFF \
    -DLLAMA_BUILD_APP=OFF \
    -DLLAMA_BUILD_SERVER=OFF

echo "==> building ggml-hexagon + htp-v81"
cmake --build build-hexagon -j 3 --target ggml-hexagon htp-v81
'

echo "==> collecting artifacts"
HOST_LIB="$(find "$BUILD_DIR/src/build-hexagon" -name 'libggml-hexagon.so' -print -quit)"
SKEL_LIB="$(find "$BUILD_DIR/src/build-hexagon" -name 'libggml-htp-v81.so' -print -quit)"
[[ -n "$HOST_LIB" ]] || { echo "error: libggml-hexagon.so not found" >&2; exit 1; }
[[ -n "$SKEL_LIB" ]] || { echo "error: libggml-htp-v81.so not found" >&2; exit 1; }

mkdir -p "$REPO_ROOT/android/app/hexagon/arm64-v8a" "$REPO_ROOT/android/app/src/main/assets/hexagon"
cp "$HOST_LIB" "$REPO_ROOT/android/app/hexagon/arm64-v8a/libggml-hexagon.so"
cp "$SKEL_LIB" "$REPO_ROOT/android/app/src/main/assets/hexagon/libggml-htp-v81.so"
chmod 0755 "$REPO_ROOT/android/app/hexagon/arm64-v8a/libggml-hexagon.so" \
           "$REPO_ROOT/android/app/src/main/assets/hexagon/libggml-htp-v81.so"

echo
echo "==> done"
/usr/bin/shasum -a 256 \
    "$REPO_ROOT/android/app/hexagon/arm64-v8a/libggml-hexagon.so" \
    "$REPO_ROOT/android/app/src/main/assets/hexagon/libggml-htp-v81.so" 2>/dev/null \
  || sha256sum "$REPO_ROOT/android/app/hexagon/arm64-v8a/libggml-hexagon.so" \
              "$REPO_ROOT/android/app/src/main/assets/hexagon/libggml-htp-v81.so"
file "$REPO_ROOT/android/app/hexagon/arm64-v8a/libggml-hexagon.so" \
     "$REPO_ROOT/android/app/src/main/assets/hexagon/libggml-htp-v81.so" 2>/dev/null || true
echo
echo "Strip libggml-hexagon.so before committing it: llvm-strip --strip-unneeded (from the NDK)."
echo "Update the sha line in android/app/hexagon/README.md if your hashes differ."
