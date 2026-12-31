#!/bin/sh
# build-image.sh PLATFORM - the omnivox-pkg:linux-ARCH image the Windows and
# Linux packagers run in. Downloads the published copy from GitHub's container
# registry when there is one for this exact Dockerfile (its tag is a hash of
# the Dockerfile; tools/docker/publish-image.sh pushes it), otherwise builds
# it here (several minutes the first time; Docker caches it after that).
set -e
dir=$(dirname "$0")
local="omnivox-pkg:$(echo "$1" | tr / -)"
remote="$("$dir/image-name.sh")"
if docker image inspect "$local" >/dev/null 2>&1 \
    && [ "$(docker image inspect -f '{{index .Config.Labels "omnivox.dockerfile"}}' "$local")" = "${remote##*:}" ]; then
    exit 0
fi
if docker pull -q --platform "$1" "$remote" >/dev/null 2>&1; then
    docker tag "$remote" "$local"
else
    docker build -q --platform "$1" --label "omnivox.dockerfile=${remote##*:}" -t "$local" "$dir" >/dev/null
fi
