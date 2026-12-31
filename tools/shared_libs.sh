#!/bin/sh
# shared_libs.sh [HR] - the codecs as plain shared libraries any language can
# load (C, C++, Python, C#...), not only Java, into build/shared-libs/:
#
#   windows-x86_64/vocals.dll  (+ vocals.lib)   Windows 10/11, 64-bit
#   linux-x86_64/libvocals.so                   Linux PCs
#   linux-aarch64/libvocals.so                  Raspberry Pi 4/5 (64-bit OS), ARM Linux
#
# Built in a Debian container; run through `make shared-libs`, or:
#   docker run --rm -v "$PWD":/src -w /src debian:bookworm sh tools/shared_libs.sh 1
#
# HR=1 (the default here) adds the AMBE+2-compatible half-rate modes that
# YSF, DMR and NXDN need (see docs/PATENTS.md). Exported functions: the
# public API in include/ (Windows: tools/vocals.def). The Linux libraries
# need glibc 2.27 or newer; the DLL only KERNEL32 and msvcrt.
# docs/INTEGRATION.md explains how to use them.
set -e
HR=${1:-1}
export DEBIAN_FRONTEND=noninteractive
host=$(dpkg --print-architecture)
if [ "$host" = arm64 ]; then
    CC_ARM=gcc; CC_X86=x86_64-linux-gnu-gcc; extra="gcc-x86-64-linux-gnu libc6-dev-amd64-cross"
else
    CC_X86=gcc; CC_ARM=aarch64-linux-gnu-gcc; extra="gcc-aarch64-linux-gnu libc6-dev-arm64-cross"
fi
for try in 1 2 3; do
    apt-get update -qq && apt-get install -y -qq --no-install-recommends -o Acquire::Retries=3 \
        gcc libc6-dev $extra gcc-mingw-w64-x86-64 >/dev/null && break
    [ $try = 3 ] && exit 1
    echo "package download failed, trying again" >&2; sleep 5
done
SRC="src/fft.c src/analysis.c src/synthesis.c src/wav.c src/ambe2hr.c src/ambe2hr_tables.c src/tonedet.c
     src/fec.c src/fec_tables.c src/dstar.c src/dstar_tables.c src/dstar_enc_tables.c src/imbe.c src/imbe_tables.c
     src/gsm610.c src/codec.c src/ysf.c"
FLAGS="-std=c99 -O2 -Iinclude -Isrc"
[ "$HR" = 1 ] && FLAGS="$FLAGS -DVOC_ENABLE_AMBE2_HR"
out=build/shared-libs
rm -rf "$out"; mkdir -p "$out/include" "$out/windows-x86_64" "$out/linux-x86_64" "$out/linux-aarch64"
x86_64-w64-mingw32-gcc $FLAGS -D_USE_MATH_DEFINES -shared -static-libgcc -s -o "$out/windows-x86_64/vocals.dll" \
    $SRC tools/vocals.def -Wl,--out-implib,"$out/windows-x86_64/vocals.lib" -lm
# Linux: only the public voc_* API is exported (tools/vocals.map).
for t in "linux-x86_64 $CC_X86" "linux-aarch64 $CC_ARM"; do
    set -- $t
    $2 $FLAGS -D_DEFAULT_SOURCE -fPIC -shared -s -Wl,--version-script=tools/vocals.map \
        -o "$out/$1/libvocals.so" $SRC -lm
done
cp include/voc_codec.h include/voc_ysf.h "$out/include/"
echo "built $(cd "$out" && ls */*.dll */*.so | tr '\n' ' ')"
