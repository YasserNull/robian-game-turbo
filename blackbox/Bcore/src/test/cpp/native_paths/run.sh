#!/bin/bash
# Builds native_paths for 64-bit and 32-bit ARM with the NDK and runs it under QEMU
# (Ubuntu: qemu-user-static). Needs ANDROID_HOME.
set -euo pipefail
cd "$(dirname "$0")"
cpp=../../../main/cpp
ndk=$(ls -d "$ANDROID_HOME"/ndk/* | tail -n 1)/toolchains/llvm/prebuilt/linux-x86_64/bin
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
check() {
    "$ndk/$1-clang++" -std=c++17 -O1 -static -Wno-varargs -DENGINE_TARGET_VIRTUAL=1 -I"$cpp" -I../../../../../.. \
        native_paths.cpp "$cpp/Utils/SandboxPaths.cpp" "$cpp/Dobby/$2/libdobby.a" \
        -Wl,--wrap=dlopen,--wrap=dlsym,--wrap=dlclose -o "$out/$2"
    mkdir "$out/$2.data"
    echo "$2: $("$3" "$out/$2" "$out/$2.data")"
}
check aarch64-linux-android23 arm64-v8a qemu-aarch64-static
check armv7a-linux-androideabi23 armeabi-v7a qemu-arm-static
