#!/bin/sh
# Inside omnivox-pkg on linux/amd64 or linux/arm64: /out/jars-linux-{x64,arm64}
# -> /dist/Omnivox-V-{x86_64,aarch64}.AppImage (jlink + jpackage app-image +
# appimagetool), after a smoke test of the packaged runtime and codec.
. /src/tools/docker/common.sh
case $(uname -m) in
    x86_64) T=linux-x64; A=x86_64 ;;
    aarch64) T=linux-arm64; A=aarch64 ;;
esac
L=/tmp/linux-$A; rm -rf $L; mkdir -p $L
jlink --add-modules "$MODULES" --output $L/runtime --strip-debug --no-header-files --no-man-pages --compress=2
smoke $L/runtime /out/jars-$T
jpackage --type app-image --name Omnivox --dest $L/img --input /out/jars-$T --main-jar desktopApp.jar \
    --main-class $MAIN --runtime-image $L/runtime --java-options "$JAVA_OPTS" \
    --icon /src/kmp/branding/Omnivox.png --app-version "$VERSION" \
    --description "Ham radio digital voice: P25, YSF, NXDN, DMR, D-STAR and EchoLink" --vendor "Gregg Wonderly"

D=$L/Omnivox.AppDir
mv $L/img/Omnivox $D
cat >$D/AppRun <<'RUN'
#!/bin/sh
HERE=$(dirname "$(readlink -f "$0")")
exec "$HERE/bin/Omnivox" "$@"
RUN
chmod +x $D/AppRun
cp /src/kmp/branding/Omnivox.png $D/omnivox.png
cp /src/kmp/branding/Omnivox.png $D/.DirIcon
cat >$D/omnivox.desktop <<DESK
[Desktop Entry]
Type=Application
Name=Omnivox
Comment=Ham radio digital voice: P25, YSF, NXDN, DMR, D-STAR and EchoLink
Exec=Omnivox
Icon=omnivox
Categories=Network;HamRadio;
Terminal=false
X-AppImage-Version=$VERSION
DESK
desktop-file-validate $D/omnivox.desktop
mkdir -p /dist
out=/dist/Omnivox-$VERSION-$A.AppImage
rm -f "$out"
# A type 2 AppImage is the runtime followed by a squashfs of the AppDir
# (what appimagetool writes; appimagetool itself won't run under emulation).
mksquashfs $D /tmp/omnivox.squashfs -root-owned -noappend -comp zstd -quiet >/dev/null
cat /opt/runtime-$A /tmp/omnivox.squashfs >"$out"
chmod 755 "$out"
rm /tmp/omnivox.squashfs
# Check: the image unpacks and its runtime runs the codec.
cd /tmp && rm -rf squashfs-root
unsquashfs -q -offset "$(stat -c %s /opt/runtime-$A)" -d /tmp/squashfs-root "$out" >/dev/null
test -x /tmp/squashfs-root/AppRun && test -x /tmp/squashfs-root/bin/Omnivox
smoke /tmp/squashfs-root/lib/runtime /tmp/squashfs-root/lib/app
ls -la "$out"
