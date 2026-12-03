#!/bin/sh
# android-keystore.sh - makes the key that signs Omnivox's sideload APKs, in
# ~/.config/omnivox (outside the repository), and the properties file the
# Android build reads. Back up both files: an installed APK can only be
# updated by one signed with the same key.
set -e
dir="$HOME/.config/omnivox"
store="$dir/omnivox-release.jks"
props="$dir/android-signing.properties"
if [ -e "$store" ]; then echo "$store already exists; not replacing it."; exit 1; fi
mkdir -p "$dir"; chmod 700 "$dir"
pass=$(LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 32)
keytool -genkeypair -keystore "$store" -storetype PKCS12 -alias omnivox -keyalg RSA -keysize 4096 \
    -validity 10000 -storepass "$pass" -keypass "$pass" -dname "CN=Omnivox, O=Gregg Wonderly" >/dev/null
umask 077
printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=omnivox\nkeyPassword=%s\n' "$store" "$pass" "$pass" >"$props"
chmod 600 "$store" "$props"
echo "made $store and $props (back both up)"
