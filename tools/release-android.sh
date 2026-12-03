#!/bin/sh
# release-android.sh - the signed sideload APK, into dist/.
# Needs the release key (tools/android-keystore.sh, once) and the Android SDK.
set -e
cd "$(dirname "$0")/.."
: "${JAVA_HOME:=$(/usr/libexec/java_home -v 17 2>/dev/null || true)}"; export JAVA_HOME
(cd kmp && ./gradlew --no-daemon -q :androidApp:assembleRelease)
v=$(sed -n 's/^omnivox.version=//p' kmp/gradle.properties)
mkdir -p dist
cp "kmp/androidApp/build/outputs/apk/release/Omnivox-$v-release.apk" "dist/Omnivox-$v.apk"
echo "dist/Omnivox-$v.apk"
