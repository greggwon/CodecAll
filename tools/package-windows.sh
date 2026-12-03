#!/bin/sh
# package-windows.sh - Omnivox for Windows x64 into dist/: a portable zip
# (Omnivox.exe + bundled Java runtime) and a per-user NSIS installer, with
# Docker only. Run from the repository root.
set -e
cd "$(dirname "$0")/.."
native=linux/$(uname -m | sed 's/x86_64/amd64/; s/aarch64/arm64/')
mkdir -p dist/.stage
sh tools/docker/build-image.sh "$native"
sh tools/docker/run-jars.sh windows-x64
docker run --rm --platform "$native" -v "$PWD":/src:ro -v "$PWD/dist/.stage":/out:ro -v "$PWD/dist":/dist \
    "omnivox-pkg:$(echo "$native" | tr / -)" sh /src/tools/docker/package-windows-inner.sh
