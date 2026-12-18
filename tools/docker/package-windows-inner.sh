#!/bin/sh
# Inside omnivox-pkg: /out/jars-windows-x64 -> /dist Omnivox-V-windows-x64.zip and -setup.exe
. /src/tools/docker/common.sh
W=/tmp/win; rm -rf $W; mkdir -p $W/Omnivox/app
cp /out/jars-windows-x64/*.jar $W/Omnivox/app/
cp /src/kmp/branding/Omnivox.ico $W/Omnivox/Omnivox.ico

echo "jlink Windows runtime: $MODULES"
jlink --module-path /opt/winjdk/jmods --add-modules "$MODULES" --output $W/Omnivox/runtime \
    --strip-java-debug-attributes --no-header-files --no-man-pages --compress=2

# Omnivox.exe: GUI launcher running runtime\bin\javaw.exe with app\*.jar.
cp_entries=$(cd $W/Omnivox && for j in app/*.jar; do printf '    <cp>%s</cp>\n' "$(echo "$j" | sed 's#/#\\#g')"; done)
cat >$W/omnivox-l4j.xml <<XML
<launch4jConfig>
  <dontWrapJar>true</dontWrapJar>
  <headerType>gui</headerType>
  <outfile>$W/Omnivox/Omnivox.exe</outfile>
  <errTitle>Omnivox</errTitle>
  <chdir>.</chdir>
  <priority>normal</priority>
  <stayAlive>false</stayAlive>
  <restartOnCrash>false</restartOnCrash>
  <icon>$W/Omnivox/Omnivox.ico</icon>
  <classPath>
    <mainClass>$MAIN</mainClass>
$cp_entries
  </classPath>
  <jre>
    <path>runtime</path>
    <requiresJdk>false</requiresJdk>
    <requires64Bit>true</requires64Bit>
    <opt>$JAVA_OPTS</opt>
  </jre>
  <versionInfo>
    <fileVersion>$VERSION.$BUILD</fileVersion>
    <txtFileVersion>$VERSION ($BUILD)</txtFileVersion>
    <fileDescription>Omnivox</fileDescription>
    <copyright>(c) 2026 Gregg Wonderly</copyright>
    <productVersion>$VERSION.$BUILD</productVersion>
    <txtProductVersion>$VERSION</txtProductVersion>
    <productName>Omnivox</productName>
    <companyName>Gregg Wonderly</companyName>
    <internalName>Omnivox</internalName>
    <originalFilename>Omnivox.exe</originalFilename>
  </versionInfo>
</launch4jConfig>
XML
java -jar /opt/launch4j/launch4j.jar $W/omnivox-l4j.xml

test -f $W/Omnivox/runtime/bin/javaw.exe
mods=" $(sed -n 's/^MODULES="\(.*\)"$/\1/p' $W/Omnivox/runtime/release) "
for m in $(echo "$MODULES" | tr , ' '); do
    case "$mods" in *" $m "*) ;; *) echo "runtime lacks $m"; exit 1 ;; esac
done
unzip -p $W/Omnivox/app/desktopApp.jar org/wonderly/vocals/native/windows-x86_64/vocals_jni.dll | strings | grep -q hr72 \
    || { echo "vocals_jni.dll has no half-rate"; exit 1; }

# Authenticode signing, when /sign/windows-signing.conf is mounted: it sets
# JSIGN_ARGS (key store, alias, password or token, timestamp server).
signer=""
if [ -f /sign/windows-signing.conf ]; then
    signer=/tmp/sign.sh
    cat >$signer <<'SIGN'
#!/bin/sh
set -e
. /sign/windows-signing.conf
# shellcheck disable=SC2086
exec java -jar /opt/jsign.jar $JSIGN_ARGS --name Omnivox "$@"
SIGN
    chmod +x $signer
    echo "Signing Omnivox.exe and the runtime's programs and libraries"
    find $W/Omnivox -type f \( -name '*.exe' -o -name '*.dll' \) -exec $signer {} +
fi

mkdir -p /dist
zip="/dist/Omnivox-$VERSION-windows-x64.zip"
rm -f "$zip"; (cd $W && zip -qr -9 "$zip" Omnivox)

cat >$W/omnivox.nsi <<NSI
Unicode true
!include "MUI2.nsh"
Name "Omnivox"
OutFile "/dist/Omnivox-$VERSION-windows-x64-setup.exe"
InstallDir "\$LOCALAPPDATA\\Programs\\Omnivox"
InstallDirRegKey HKCU "Software\\Omnivox" "InstallDir"
RequestExecutionLevel user
SetCompressor /SOLID lzma
$( [ -n "$signer" ] && printf '!finalize %s\n!uninstfinalize %s\n' "'$signer \"%1\"' = 0" "'$signer \"%1\"' = 0" )
VIProductVersion "$VERSION.$BUILD"
VIAddVersionKey "ProductName" "Omnivox"
VIAddVersionKey "ProductVersion" "$VERSION"
VIAddVersionKey "FileVersion" "$VERSION.$BUILD"
VIAddVersionKey "FileDescription" "Omnivox installer"
VIAddVersionKey "CompanyName" "Gregg Wonderly"
VIAddVersionKey "LegalCopyright" "(c) 2026 Gregg Wonderly"
!define MUI_ICON "$W/Omnivox/Omnivox.ico"
!define MUI_UNICON "$W/Omnivox/Omnivox.ico"
!define MUI_FINISHPAGE_RUN "\$INSTDIR\\Omnivox.exe"
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

Section "Omnivox"
  SetOutPath "\$INSTDIR"
  ; An upgrade replaces the jars and runtime wholesale.
  RMDir /r "\$INSTDIR\\app"
  RMDir /r "\$INSTDIR\\runtime"
  File /r "$W/Omnivox/*"
  WriteUninstaller "\$INSTDIR\\Uninstall.exe"
  WriteRegStr HKCU "Software\\Omnivox" "InstallDir" "\$INSTDIR"
  CreateDirectory "\$SMPROGRAMS\\Omnivox"
  CreateShortcut "\$SMPROGRAMS\\Omnivox\\Omnivox.lnk" "\$INSTDIR\\Omnivox.exe" "" "\$INSTDIR\\Omnivox.ico"
  CreateShortcut "\$DESKTOP\\Omnivox.lnk" "\$INSTDIR\\Omnivox.exe" "" "\$INSTDIR\\Omnivox.ico"
  !define UNINST "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\Omnivox"
  WriteRegStr HKCU "\${UNINST}" "DisplayName" "Omnivox"
  WriteRegStr HKCU "\${UNINST}" "DisplayVersion" "$VERSION"
  WriteRegStr HKCU "\${UNINST}" "Publisher" "Gregg Wonderly"
  WriteRegStr HKCU "\${UNINST}" "DisplayIcon" "\$INSTDIR\\Omnivox.ico"
  WriteRegStr HKCU "\${UNINST}" "InstallLocation" "\$INSTDIR"
  WriteRegStr HKCU "\${UNINST}" "UninstallString" '"\$INSTDIR\\Uninstall.exe"'
  WriteRegDWORD HKCU "\${UNINST}" "NoModify" 1
  WriteRegDWORD HKCU "\${UNINST}" "NoRepair" 1
SectionEnd

Section "Uninstall"
  Delete "\$DESKTOP\\Omnivox.lnk"
  RMDir /r "\$SMPROGRAMS\\Omnivox"
  ; Only what the installer put there, in case the folder holds other files.
  RMDir /r "\$INSTDIR\\app"
  RMDir /r "\$INSTDIR\\runtime"
  Delete "\$INSTDIR\\Omnivox.exe"
  Delete "\$INSTDIR\\Omnivox.ico"
  Delete "\$INSTDIR\\Uninstall.exe"
  RMDir "\$INSTDIR"
  DeleteRegKey HKCU "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\Omnivox"
  DeleteRegKey HKCU "Software\\Omnivox"
SectionEnd
NSI
makensis -V2 $W/omnivox.nsi
ls -la /dist/Omnivox-$VERSION-windows-x64*
