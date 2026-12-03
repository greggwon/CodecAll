#!/bin/sh
# package-linux.sh [x86_64|aarch64|all] - Omnivox AppImages into dist/, with
# Docker only (no Gradle on this machine). Run from the repository root.
# The x86_64 AppImage is built in a linux/amd64 container (emulated on
# Apple silicon); the jars are built natively in either case.
set -e
cd "$(dirname "$0")/.."
which=${1:-all}
here=$(uname -m | sed 's/arm64/aarch64/')
native=linux/$(echo "$here" | sed 's/x86_64/amd64/; s/aarch64/arm64/')
mkdir -p dist/.stage
sh tools/docker/build-image.sh "$native"
targets=
[ "$which" = all ] || [ "$which" = x86_64 ] && targets="$targets linux-x64"
[ "$which" = all ] || [ "$which" = aarch64 ] && targets="$targets linux-arm64"
sh tools/docker/run-jars.sh $targets
for a in x86_64 aarch64; do
    [ "$which" = all ] || [ "$which" = $a ] || continue
    plat=linux/$(echo $a | sed 's/x86_64/amd64/; s/aarch64/arm64/')
    sh tools/docker/build-image.sh "$plat"
    docker run --rm --platform "$plat" -v "$PWD":/src:ro -v "$PWD/dist/.stage":/out:ro -v "$PWD/dist":/dist \
        "omnivox-pkg:$(echo "$plat" | tr / -)" sh /src/tools/docker/package-linux-inner.sh
done
