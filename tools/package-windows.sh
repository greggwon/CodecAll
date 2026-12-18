#!/bin/sh
# package-windows.sh - Omnivox for Windows x64 into dist/: a portable zip
# (Omnivox.exe + bundled Java runtime) and a per-user NSIS installer, with
# Docker only, signed if ~/.config/omnivox/windows-signing.conf exists.
# Run from the repository root.
set -e
cd "$(dirname "$0")/.."
native=linux/$(uname -m | sed 's/x86_64/amd64/; s/aarch64/arm64/')
mkdir -p dist/.stage
sh tools/docker/build-image.sh "$native"
sh tools/docker/run-jars.sh windows-x64
# Code signing (optional; the Microsoft Store requires it for an installer
# submission, and it stops SmartScreen's warning): see "Windows code
# signing" in docs/STORES.md. Without the file the builds are unsigned.
conf="$HOME/.config/omnivox/windows-signing.conf"
sign=""
if [ -f "$conf" ]; then
    sign="-v $HOME/.config/omnivox:/sign:ro -e OMNIVOX_SIGN_TOKEN"
    echo "Signing with $conf"
fi
# shellcheck disable=SC2086
docker run --rm --platform "$native" -v "$PWD":/src:ro -v "$PWD/dist/.stage":/out:ro -v "$PWD/dist":/dist $sign \
    "omnivox-pkg:$(echo "$native" | tr / -)" sh /src/tools/docker/package-windows-inner.sh
