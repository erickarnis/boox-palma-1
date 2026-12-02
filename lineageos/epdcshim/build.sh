#!/bin/sh
# Build libbooxepdc.so and ebcctl for the Boox Palma with the Android NDK (arm64, API 30 = the vendor's
# Android 11), and stage the Magisk module tree. Nothing is installed. Adapted from boox-note5
# device/epdcshim/build.sh (Apache-2.0): [palma] NDK clang + NDK sysroot (libc/liblog/libdl) instead of
# Homebrew clang + pulled/stub libraries; only libdrm is stubbed (the NDK has no libdrm).
set -eu
cd "$(dirname "$0")"
NDK=${NDK:-$HOME/palma/tools/android-sdk/ndk/30.0.16248370}
API=30
TC=$NDK/toolchains/llvm/prebuilt/darwin-x86_64
CC=$TC/bin/clang
TARGET=--target=aarch64-linux-android$API
STRIP=$TC/bin/llvm-strip
OUT=build
[ -x "$CC" ] || { echo "NDK clang not found at $CC" >&2; exit 1; }
mkdir -p $OUT/stubs

# libdrm link stub: names only, soname libdrm.so (the device's /vendor/lib64/libdrm.so at runtime).
grep -v '^#' epdcshim/stubs/libdrm.txt | awk 'NF {print "void " $1 "(void) {}"}' > $OUT/stubs/libdrm.c
"$CC" $TARGET -shared -fPIC -nostdlib -fno-builtin -w -Wl,-soname,libdrm.so -o $OUT/stubs/libdrm.so $OUT/stubs/libdrm.c

# -mno-outline-atomics: otherwise clang may call __aarch64_* helpers (boox-note5 eink-interface.md).
"$CC" $TARGET -std=c11 -O2 -fPIC -shared -Wall -Wextra -Wno-unused-parameter \
  -mno-outline-atomics -fno-stack-protector \
  -Wl,--no-undefined -Wl,-soname,libbooxepdc.so -Wl,-z,relro -Wl,-z,now \
  -Wl,--version-script=epdcshim/exports.map -Wl,--build-id=sha1 \
  -o $OUT/libbooxepdc.so epdcshim/epdcshim.c $OUT/stubs/libdrm.so -llog -ldl
"$STRIP" --strip-unneeded $OUT/libbooxepdc.so

"$CC" $TARGET -std=c11 -O2 -fPIE -pie -Wall -Wextra -mno-outline-atomics -o $OUT/ebcctl ebcctl/ebcctl.c
"$STRIP" $OUT/ebcctl

# Magisk module tree (boox_epdc): system/vendor/lib64 overlays /vendor/lib64/libbooxepdc.so.
M=$OUT/module/boox_epdc
rm -rf $OUT/module; mkdir -p $M/system/vendor/lib64
cp module/module.prop module/post-fs-data.sh module/service.sh $M/
cp $OUT/libbooxepdc.so $M/system/vendor/lib64/
cp $OUT/ebcctl $M/
chmod 755 $M/post-fs-data.sh $M/service.sh $M/ebcctl
chmod 644 $M/system/vendor/lib64/libbooxepdc.so
(cd $M && rm -f ../../boox_epdc-palma.zip && zip -qr -X ../../boox_epdc-palma.zip .)
shasum -a 256 $OUT/libbooxepdc.so $OUT/ebcctl $OUT/boox_epdc-palma.zip | sed "s#$OUT/##" > $OUT/SHA256SUMS
echo "built $OUT/libbooxepdc.so, $OUT/ebcctl, $OUT/boox_epdc-palma.zip (NDK $(basename "$NDK"), API $API)"
