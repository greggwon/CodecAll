#!/bin/sh
# release-mac-appstore.sh - the sandboxed Mac App Store .pkg (TestFlight for
# Mac), into dist-store/. Builds in a copy of the tree so a running Omnivox
# (kmp/desktopApp/build) is left alone. Needs, once (kmp/DISTRIBUTION.md):
#   - "3rd Party Mac Developer Application/Installer: GREGG WONDERLY (9S2QFHB63Q)"
#     certificates in the login keychain (developer.apple.com types
#     "Mac App Distribution" and "Mac Installer Distribution");
#   - kmp/desktopApp/macos/Omnivox_Mac_App_Store.provisionprofile.
# Upload the .pkg with the Transporter app, or:
#   xcrun altool --upload-app -t macos -f dist-store/Omnivox-<v>.pkg --apiKey KEY --apiIssuer ISSUER
set -e
cd "$(dirname "$0")/.."
root=$(pwd)
[ -f kmp/desktopApp/macos/Omnivox_Mac_App_Store.provisionprofile ] || {
    echo "missing kmp/desktopApp/macos/Omnivox_Mac_App_Store.provisionprofile"; exit 1; }
: "${JAVA_HOME:=$(/usr/libexec/java_home -v 17)}"; export JAVA_HOME
work="${TMPDIR:-/tmp}/omnivox-mac"; mkdir -p "$work/build"
rsync -a --delete --exclude build --exclude .gradle --exclude .cxx --exclude .kotlin kmp "$work/"
rsync -a --delete java include src Makefile "$work/"
rsync -a build/native "$work/build/"
(cd "$work/kmp" && ./gradlew --no-daemon -q -Pomnivox.appStore=true :desktopApp:packagePkg)
v=$(sed -n 's/^omnivox.version=//p' kmp/gradle.properties)
mkdir -p dist-store
cp "$work/kmp/desktopApp/build/compose/binaries/main/pkg/Omnivox-$v.pkg" "dist-store/Omnivox-$v.pkg"
pkgutil --check-signature "dist-store/Omnivox-$v.pkg" | head -4
echo "dist-store/Omnivox-$v.pkg"
