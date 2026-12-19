#!/bin/sh
# release-android.sh - the signed sideload APK, into dist/, signed with the
# key of whoever runs it (make yours once with tools/android-keystore.sh).
# Needs a JDK 17 or newer and the Android SDK; not Xcode.
set -e
cd "$(dirname "$0")/.."
props="$HOME/.config/omnivox/android-signing.properties"
if [ ! -f "$props" ]; then
    echo "No signing key: run tools/android-keystore.sh once to make yours ($props)." >&2
    exit 1
fi
: "${JAVA_HOME:=$(/usr/libexec/java_home -v 17 2>/dev/null || true)}"; export JAVA_HOME
(cd kmp && ./gradlew --no-daemon -q :androidApp:assembleRelease)
v=$(sed -n 's/^omnivox.version=//p' kmp/gradle.properties)
mkdir -p dist
cp "kmp/androidApp/build/outputs/apk/release/Omnivox-$v-release.apk" "dist/Omnivox-$v.apk"
echo "dist/Omnivox-$v.apk"
