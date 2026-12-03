# Sourced by the package-*-inner.sh scripts (inside the omnivox-pkg image).
set -e
props=/src/kmp/gradle.properties
VERSION=$(sed -n 's/^omnivox.version=//p' "$props")
BUILD=$(sed -n 's/^omnivox.build=//p' "$props")
# The runtime modules, from desktopApp/build.gradle.kts's modules(...) line.
MODULES=$(grep -E '^\s*modules\(' /src/kmp/desktopApp/build.gradle.kts | grep -o '"[^"]*"' | tr -d '"' | paste -sd, -)
MAIN=org.wonderly.omnivox.desktop.MainKt
JAVA_OPTS="--enable-native-access=ALL-UNNAMED"

# smoke RUNTIME JARDIR: the packaged runtime loads the codec library from vocals.jar.
smoke() {
    mkdir -p /tmp/smoke
    printf 'public class Smoke { public static void main(String[] a) { System.out.println("modes " + org.wonderly.vocals.Vocals.NATIVE.modes()); } }\n' >/tmp/smoke/Smoke.java
    javac --release 17 -cp "$2/vocals.jar" -d /tmp/smoke /tmp/smoke/Smoke.java
    "$1/bin/java" --enable-native-access=ALL-UNNAMED -cp "$2/vocals.jar:$2/desktopApp.jar:/tmp/smoke" Smoke
}
