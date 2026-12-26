#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Run with Android NDK r28c, CMake, make, tar and zip on macOS or Linux.
# The APK includes the source archive alongside this script.
set -eu
src=$(cd "$(dirname "$0")" && pwd)
out=${1:?Usage: build.sh OUTPUT_DIR [espeak-ng-1.52.0.tgz]}
archive=${2:-"$src/espeak-ng-1.52.0.tgz"}
archive="$(cd "$(dirname "$archive")" && pwd)/$(basename "$archive")"
echo "bb4338102ff3b49a81423da8a1a158b420124b055b60fa76cfb4b18677130a23  $archive" | shasum -c -
mkdir -p "$out/assets" "$out/jniLibs"
out=$(cd "$out" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
mkdir espeak-ng
tar -xzf "$archive" --strip-components=1 -C espeak-ng
cp "$src/ipa.c" "$src/CMakeLists.txt" espeak-ng/
cmake -S espeak-ng -B host -DCMAKE_BUILD_TYPE=Release
cmake --build host -j 4 --target data ipa
cd host/espeak-ng-data
# Package the selected dictionaries and their voice definitions only.
zip -q -X "$tmp/data.zip" phondata phonindex phontab intonations \
    en_dict de_dict es_dict it_dict pt_dict ru_dict hi_dict fr_dict \
    lang/gmw/en lang/gmw/en-US lang/gmw/de lang/inc/hi lang/zle/ru \
    lang/roa/es lang/roa/it lang/roa/pt lang/roa/pt-BR lang/roa/fr
cp "$tmp/data.zip" "$out/assets/espeak-ng-1.52.0.zip"
cd "$tmp"
for abi in arm64-v8a armeabi-v7a; do
    cmake -S espeak-ng -B "$abi" -DCMAKE_BUILD_TYPE=MinSizeRel \
        -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-26 \
        -DCMAKE_EXE_LINKER_FLAGS="-s -Wl,-z,max-page-size=16384"
    cmake --build "$abi" -j 4 --target ipa
    mkdir -p "$out/jniLibs/$abi"
    # Android extracts executables from the APK's lib directory only with this name pattern.
    cp "$abi/ipa" "$out/jniLibs/$abi/libipa.so"
done
