#!/bin/sh
# image-name.sh - the published packaging image's name, tagged with the first
# 12 hex digits of the Dockerfile's SHA-256, so a downloaded image always
# matches the Dockerfile in this tree. OMNIVOX_IMAGE overrides the repository
# (for a fork: ghcr.io/YOU/omnivox-pkg).
f="$(dirname "$0")/Dockerfile"
sum=$( (shasum -a 256 "$f" 2>/dev/null || sha256sum "$f") | cut -c1-12)
echo "${OMNIVOX_IMAGE:-ghcr.io/greggwon/omnivox-pkg}:$sum"
