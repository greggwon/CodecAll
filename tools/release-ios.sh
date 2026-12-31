#!/bin/sh
# release-ios.sh - archives Omnivox for iPhone/iPad and, with --upload,
# sends it to App Store Connect for TestFlight (Xcode's signed-in account,
# automatic signing). Without --upload it stops after the archive and an
# exported .ipa in dist-store/.
#
# The version and build number come from kmp/gradle.properties
# (omnivox.version, omnivox.build) and are passed to xcodebuild, so the
# archive never depends on whether Xcode has saved its project edits yet.
# --bump raises omnivox.build first (and copies it into the Xcode project).
#
#   tools/release-ios.sh [--bump] [--upload]
set -e
cd "$(dirname "$0")/.."
upload=no; bump=no
for a; do
    case "$a" in
        --upload) upload=yes ;;
        --bump) bump=yes ;;
        *) echo "usage: $0 [--bump] [--upload]" >&2; exit 2 ;;
    esac
done
props=kmp/gradle.properties
if [ $bump = yes ]; then
    next=$(( $(sed -n 's/^omnivox.build=//p' $props) + 1 ))
    sed -i '' "s/^omnivox.build=.*/omnivox.build=$next/" $props
fi
version=$(sed -n 's/^omnivox.version=//p' $props)
build=$(sed -n 's/^omnivox.build=//p' $props)
[ -n "$version" ] && [ -n "$build" ] || { echo "omnivox.version/omnivox.build missing from $props" >&2; exit 1; }
# Keep the project file in step, for builds made from inside Xcode.
sed -i '' -e "s/CURRENT_PROJECT_VERSION = [^;]*;/CURRENT_PROJECT_VERSION = $build;/" \
          -e "s/MARKETING_VERSION = [^;]*;/MARKETING_VERSION = $version;/" Omnivox/Omnivox.xcodeproj/project.pbxproj
echo "Omnivox $version ($build)"
# The signing team: Omnivox/Signing.xcconfig, or yours in Omnivox/Local.xcconfig.
team=$(xcodebuild -project Omnivox/Omnivox.xcodeproj -target Omnivox -configuration Release -showBuildSettings 2>/dev/null |
    sed -n 's/^ *DEVELOPMENT_TEAM = //p' | head -1)
[ -n "$team" ] || { echo "No DEVELOPMENT_TEAM: put yours in Omnivox/Local.xcconfig (see Omnivox/Signing.xcconfig)" >&2; exit 1; }
work="${TMPDIR:-/tmp}/omnivox-ios"; rm -rf "$work"; mkdir -p "$work" dist-store
cat >"$work/export.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>method</key><string>app-store-connect</string>
  <key>teamID</key><string>$team</string>
  <key>signingStyle</key><string>automatic</string>
  <key>destination</key><string>$( [ $upload = yes ] && echo upload || echo export )</string>
  <key>manageAppVersionAndBuildNumber</key><false/>
</dict></plist>
PLIST
xcodebuild -project Omnivox/Omnivox.xcodeproj -scheme Omnivox -configuration Release \
    -destination 'generic/platform=iOS' -archivePath "$work/Omnivox.xcarchive" -allowProvisioningUpdates \
    MARKETING_VERSION="$version" CURRENT_PROJECT_VERSION="$build" archive -quiet
xcodebuild -exportArchive -archivePath "$work/Omnivox.xcarchive" -exportOptionsPlist "$work/export.plist" \
    -exportPath "$work/export" -allowProvisioningUpdates -quiet
if [ $upload = yes ]; then
    echo "Uploaded; it appears in App Store Connect > TestFlight after processing."
else
    cp "$work/export/"*.ipa dist-store/ && ls dist-store/*.ipa
fi
