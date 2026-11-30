#!/bin/sh
# jni_cross.sh - builds the vocals JNI library for Linux (x86_64, aarch64)
# and Windows (x86_64 DLL) in a Debian container, into build/native/PLATFORM/
# as NativeLibrary.java expects. Run through `make jni-all`, or by hand:
#
#   docker run --rm -v "$PWD":/src -w /src debian:bookworm sh tools/jni_cross.sh [HR]
#
# HR=1 adds the AMBE+2-compatible half-rate modes (see docs/PATENTS.md).
# The .so files need glibc 2.27 or newer (the symbol versions they use;
# java/README.md); the Windows jni_md.h is ours (java/jni/include/win32).
set -e
HR=${1:-0}
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
host=$(dpkg --print-architecture)
if [ "$host" = arm64 ]; then
    CC_ARM=gcc; CC_X86=x86_64-linux-gnu-gcc; extra="gcc-x86-64-linux-gnu libc6-dev-amd64-cross"
else
    CC_X86=gcc; CC_ARM=aarch64-linux-gnu-gcc; extra="gcc-aarch64-linux-gnu libc6-dev-arm64-cross"
fi
apt-get install -y -qq --no-install-recommends gcc libc6-dev $extra gcc-mingw-w64-x86-64 openjdk-17-jdk-headless >/dev/null
JDK=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")

SRC="java/jni/vocals_jni.c src/fft.c src/analysis.c src/synthesis.c src/wav.c src/ambe2hr.c src/ambe2hr_tables.c
     src/tonedet.c src/fec.c src/fec_tables.c src/dstar.c src/dstar_tables.c src/dstar_enc_tables.c src/imbe.c
     src/imbe_tables.c src/gsm610.c src/codec.c"
FLAGS="-std=c99 -O2 -Iinclude -Isrc -I$JDK/include"
[ "$HR" = 1 ] && FLAGS="$FLAGS -DVOC_ENABLE_AMBE2_HR"

build() {   # platform compiler file flags...
    platform=$1 cc=$2 file=$3; shift 3
    mkdir -p "build/native/$platform"
    $cc $FLAGS "$@" -o "build/native/$platform/$file" $SRC -lm
    echo "built build/native/$platform/$file"
}
build linux-x86_64 "$CC_X86" libvocals_jni.so -fPIC -shared -D_DEFAULT_SOURCE -I"$JDK/include/linux" -s
build linux-aarch64 "$CC_ARM" libvocals_jni.so -fPIC -shared -D_DEFAULT_SOURCE -I"$JDK/include/linux" -s
build windows-x86_64 x86_64-w64-mingw32-gcc vocals_jni.dll -shared -D_USE_MATH_DEFINES -Ijava/jni/include/win32 \
    -static-libgcc -Wl,--kill-at -s
