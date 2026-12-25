#!/usr/bin/env bash
set -euo pipefail

: "${ANDROID_NDK:?ANDROID_NDK must point to the Android NDK}"
: "${THEORA_ANDROID_PREFIX:?THEORA_ANDROID_PREFIX must point to the output prefix}"

API="${ANDROID_API_LEVEL:-29}"
HOST_TAG=linux-x86_64
TOOLCHAIN="$ANDROID_NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin"
export PATH="$TOOLCHAIN:$PATH"
export CC="$TOOLCHAIN/aarch64-linux-android${API}-clang"
export AR="$TOOLCHAIN/llvm-ar"
export RANLIB="$TOOLCHAIN/llvm-ranlib"
export STRIP="$TOOLCHAIN/llvm-strip"
export CFLAGS="-O3 -fPIC -fno-strict-aliasing"
export CPPFLAGS="-I$THEORA_ANDROID_PREFIX/include"
export LDFLAGS="-L$THEORA_ANDROID_PREFIX/lib"
export PKG_CONFIG_PATH="$THEORA_ANDROID_PREFIX/lib/pkgconfig"
WORK="$RUNNER_TEMP/zypher-theora-src"
mkdir -p "$WORK" "$THEORA_ANDROID_PREFIX"
cd "$WORK"

curl --fail --location --retry 5 --retry-all-errors --retry-delay 3 --connect-timeout 30 --max-time 300 --output libogg.tar.xz https://downloads.xiph.org/releases/ogg/libogg-1.3.6.tar.xz
echo '5c8253428e181840cd20d41f3ca16557a9cc04bad4a3d04cce84808677fa1061  libogg.tar.xz' | sha256sum -c -
tar -xf libogg.tar.xz
cd libogg-1.3.6
./configure --host=aarch64-linux-android --prefix="$THEORA_ANDROID_PREFIX" --disable-shared --enable-static
make -j2
make install
cd "$WORK"

curl --fail --location --retry 5 --retry-all-errors --retry-delay 3 --connect-timeout 30 --max-time 300 --output libtheora.tar.gz https://downloads.xiph.org/releases/theora/libtheora-1.2.0.tar.gz
echo '279327339903b544c28a92aeada7d0dcfd0397b59c2f368cc698ac56f515906e  libtheora.tar.gz' | sha256sum -c -
tar -xf libtheora.tar.gz
cd libtheora-1.2.0
./configure --host=aarch64-linux-android --prefix="$THEORA_ANDROID_PREFIX" --with-ogg="$THEORA_ANDROID_PREFIX" --disable-shared --enable-static --disable-encode --disable-examples --disable-doc --disable-spec --disable-valgrind-testing --disable-gcc-sanitizers --disable-asm --disable-asflag-probe --disable-telemetry --disable-mem-constraint --disable-oggtest --disable-vorbistest
make -j2
make install

test -s "$THEORA_ANDROID_PREFIX/lib/libtheoradec.a"
test -s "$THEORA_ANDROID_PREFIX/lib/libogg.a"
test -s "$THEORA_ANDROID_PREFIX/include/theora/theoradec.h"
echo "Built Xiph libtheoradec + libogg for arm64-v8a / Android API $API"
