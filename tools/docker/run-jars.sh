#!/bin/sh
# run-jars.sh TARGET... - the desktop app's jars per target into dist/.stage,
# Gradle in a native container on a copy of the tree (the repository is
# mounted read-only; build output stays in Docker volumes).
set -e
native=linux/$(uname -m | sed 's/x86_64/amd64/; s/aarch64/arm64/')
# The codec JNI libraries for Linux and Windows, with the half-rate modes
# unless kmp/gradle.properties says vocals.hr=false.
hr=1; grep -q '^vocals.hr=false' kmp/gradle.properties && hr=0
docker run --rm -v "$PWD":/src -w /src debian:bookworm sh tools/jni_cross.sh $hr | grep built
docker run --rm --platform "$native" -v "$PWD":/src:ro -v "$PWD/dist/.stage":/out \
    -v omnivox-gradle:/gradle -v omnivox-work:/work \
    "omnivox-pkg:$(echo "$native" | tr / -)" sh /src/tools/docker/build-jars.sh "$@"
