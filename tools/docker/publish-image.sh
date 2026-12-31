#!/bin/sh
# publish-image.sh - builds the packaging image for linux/amd64 and linux/arm64
# and pushes it to GitHub's container registry, so other people's
# tools/package-windows.sh and package-linux.sh download it instead of
# building it. Run it again whenever tools/docker/Dockerfile changes.
#
# Once, first:
#   1. github.com -> Settings -> Developer settings -> Personal access tokens
#      (classic) -> a token with the write:packages scope.
#   2. echo TOKEN | docker login ghcr.io -u greggwon --password-stdin
#   3. After the first push: github.com -> your profile -> Packages ->
#      omnivox-pkg -> Package settings -> Change visibility -> Public.
set -e
cd "$(dirname "$0")"
image=$(sh ./image-name.sh)
docker buildx inspect omnivox-multi >/dev/null 2>&1 \
    || docker buildx create --name omnivox-multi --driver docker-container >/dev/null
docker buildx build --builder omnivox-multi --platform linux/amd64,linux/arm64 \
    --label "omnivox.dockerfile=${image##*:}" \
    --label "org.opencontainers.image.source=https://github.com/greggwon/CodecAll" \
    --label "org.opencontainers.image.description=Packaging tools for Omnivox's Windows and Linux builds" \
    -t "$image" -t "${image%:*}:latest" --push .
echo "pushed $image"
