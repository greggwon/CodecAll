#!/bin/sh
# shared_libs.sh [HR] - the codecs as plain shared libraries for every
# platform at once, into build/shared-libs/, through `make linux` and
# `make windows` in a Debian container (run it as `make shared-libs`):
#
#   windows-x86_64/vocals.dll (+ vocals.lib)   Windows 10/11, 64-bit
#   linux-x86_64/libvocals.so                  Linux PCs
#   linux-aarch64/libvocals.so                 Raspberry Pi 4/5 (64-bit OS), ARM Linux
#
# HR=1 (the default here) adds the half-rate modes for DMR, YSF and NXDN
# (docs/PATENTS.md). The Linux libraries need glibc 2.27 or newer; the DLL
# only KERNEL32 and msvcrt. docs/INTEGRATION.md explains how to use them.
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
        make gcc libc6-dev $extra gcc-mingw-w64-x86-64 >/dev/null && break
    [ $try = 3 ] && exit 1
    echo "package download failed, trying again" >&2; sleep 5
done
out=build/shared-libs
rm -rf "$out"
make -s linux HR="$HR" CC="$CC_X86" LINUX_DIR=$out/linux-x86_64
make -s linux HR="$HR" CC="$CC_ARM" LINUX_DIR=$out/linux-aarch64
make -s windows HR="$HR" WINDOWS_DIR=$out/windows-x86_64
