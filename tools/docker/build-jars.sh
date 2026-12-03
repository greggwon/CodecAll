#!/bin/sh
# build-jars.sh TARGET... - inside the omnivox-pkg container: copies the
# read-only repository at /src to /work (no build output), then collects the
# desktop app's jars for each target (windows-x64, linux-x64, linux-arm64)
# into /out/jars-TARGET.
set -e
mkdir -p /work/build
rsync -a --delete --exclude build/ --exclude .gradle/ --exclude .cxx/ --exclude .kotlin/ --exclude local.properties /src/kmp/ /work/kmp/
rsync -a --delete /src/java/ /work/java/
rsync -a --delete /src/build/native/ /work/build/native/
cd /work/kmp
# Only the desktop modules: no Android app (needs the NDK) in here.
sed -i 's/include(":vocals", ":shared", ":androidApp", ":desktopApp")/include(":vocals", ":shared", ":desktopApp")/' settings.gradle.kts
for t in "$@"; do
    ./gradlew --no-daemon -q --console=plain -Pomnivox.desktopTarget="$t" :desktopApp:collectAppJars
    rm -rf "/out/jars-$t"; mkdir -p "/out/jars-$t"
    cp desktopApp/build/app-jars/*.jar "/out/jars-$t/"
    echo "jars for $t: $(ls "/out/jars-$t" | wc -l)"
done
