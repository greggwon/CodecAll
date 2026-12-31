#!/bin/sh
# release-play.sh - the signed App Bundle (.aab) for Google Play, into dist-store/ (dist/ holds only the web site downloads).
#
# Signed with your own key, the same as the sideload APK (tools/android-keystore.sh);
# for Play that key is the *upload key*: enrol in Play App Signing when you
# create the app, and Google re-signs what it delivers.
#
# Checks that every 64-bit native library is aligned for 16 KB memory pages,
# which Play requires of apps with native code that target Android 15 or later.
#
# Raise omnivox.build in kmp/gradle.properties first: Play refuses a
# versionCode it has already seen.
set -e
cd "$(dirname "$0")/.."
props="$HOME/.config/omnivox/android-signing.properties"
if [ ! -f "$props" ]; then
    echo "No signing key: run tools/android-keystore.sh once to make yours ($props)." >&2
    exit 1
fi
if [ -z "$JAVA_HOME" ]; then JAVA_HOME=$(/usr/libexec/java_home -v 17); export JAVA_HOME; fi
(cd kmp && ./gradlew --no-daemon -q :androidApp:bundleRelease)
v=$(sed -n 's/^omnivox.version=//p' kmp/gradle.properties)
b=$(sed -n 's/^omnivox.build=//p' kmp/gradle.properties)
aab=$(ls kmp/androidApp/build/outputs/bundle/release/*.aab | head -1)

# 16 KB pages: every LOAD segment of every 64-bit .so must be aligned to 2**14
# or more (32-bit devices use 4 KB pages, and Play only asks it of 64-bit code).
sdk=$(sed -n 's/^sdk.dir=//p' kmp/local.properties)
readelf=$(ls "$sdk"/ndk/*/toolchains/llvm/prebuilt/*/bin/llvm-readelf | tail -1)
tmp=$(mktemp -d)
unzip -q -o "$aab" 'base/lib/*' -d "$tmp"
bad=0
for so in "$tmp"/base/lib/arm64-v8a/*.so "$tmp"/base/lib/x86_64/*.so; do
    ok=1
    for a in $("$readelf" -lW "$so" | awk '$1 == "LOAD" { print $NF }'); do
        [ "$(printf '%d' "$a")" -ge 16384 ] || ok=0
    done
    if [ "$ok" = 1 ]; then
        echo "16 KB ok: ${so#$tmp/base/lib/}"
    else
        echo "NOT 16 KB aligned: ${so#$tmp/base/lib/}"
        bad=1
    fi
done
rm -rf "$tmp"
[ "$bad" = 0 ] || { echo "Native libraries need 16 KB alignment for Play" >&2; exit 1; }

mkdir -p dist-store
cp "$aab" "dist-store/Omnivox-$v-$b.aab"
echo "dist-store/Omnivox-$v-$b.aab"
