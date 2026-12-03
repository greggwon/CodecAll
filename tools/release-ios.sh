#!/bin/sh
# release-ios.sh - archives Omnivox for iPhone/iPad and, with --upload,
# sends it to App Store Connect for TestFlight (Xcode's signed-in account,
# automatic signing). Without --upload it stops after the archive and an
# exported .ipa in dist/.
set -e
cd "$(dirname "$0")/.."
upload=no; [ "$1" = --upload ] && upload=yes
work="${TMPDIR:-/tmp}/omnivox-ios"; rm -rf "$work"; mkdir -p "$work" dist
cat >"$work/export.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>method</key><string>app-store-connect</string>
  <key>teamID</key><string>9S2QFHB63Q</string>
  <key>signingStyle</key><string>automatic</string>
  <key>destination</key><string>$( [ $upload = yes ] && echo upload || echo export )</string>
  <key>manageAppVersionAndBuildNumber</key><false/>
</dict></plist>
PLIST
xcodebuild -project Omnivox/Omnivox.xcodeproj -scheme Omnivox -configuration Release \
    -destination 'generic/platform=iOS' -archivePath "$work/Omnivox.xcarchive" -allowProvisioningUpdates archive -quiet
xcodebuild -exportArchive -archivePath "$work/Omnivox.xcarchive" -exportOptionsPlist "$work/export.plist" \
    -exportPath "$work/export" -allowProvisioningUpdates -quiet
if [ $upload = yes ]; then
    echo "Uploaded; it appears in App Store Connect > TestFlight after processing."
else
    cp "$work/export/"*.ipa dist/ && ls dist/*.ipa
fi
