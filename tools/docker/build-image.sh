#!/bin/sh
# build-image.sh PLATFORM - the omnivox-pkg:linux-ARCH image (cached by Docker).
set -e
docker build -q --platform "$1" -t "omnivox-pkg:$(echo "$1" | tr / -)" "$(dirname "$0")" >/dev/null
