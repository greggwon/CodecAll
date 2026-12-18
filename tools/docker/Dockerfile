# Omnivox desktop packaging for Windows and Linux (tools/package-windows.sh,
# tools/package-linux.sh). Multi-arch: the host's arch runs Gradle natively;
# linux/amd64 is used only for the x86_64 jpackage/AppImage step.
FROM eclipse-temurin:17-jdk-jammy

ARG DEBIAN_FRONTEND=noninteractive
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends \
        curl unzip zip rsync python3 file binutils nsis binutils-mingw-w64-i686 \
        fakeroot desktop-file-utils squashfs-tools \
    && rm -rf /var/lib/apt/lists/*

# The Windows JDK of exactly this JDK's version: jlink here + its jmods
# makes the Windows runtime.
RUN v=$(printf %s "$JAVA_VERSION" | sed 's/+/%2B/') \
    && curl -fsSL -o /tmp/winjdk.zip "https://api.adoptium.net/v3/binary/version/$v/windows/x64/jdk/hotspot/normal/eclipse" \
    && mkdir -p /opt/winjdk && unzip -q /tmp/winjdk.zip -d /tmp/winjdk \
    && mv /tmp/winjdk/*/* /opt/winjdk/ && rm -rf /tmp/winjdk /tmp/winjdk.zip \
    && ls /opt/winjdk/jmods/java.base.jmod

# The Linux x64 / aarch64 jmods too, so either arch can jlink for both.
RUN for a in x64 aarch64; do \
        v=$(printf %s "$JAVA_VERSION" | sed 's/+/%2B/'); \
        curl -fsSL -o /tmp/jdk.tgz "https://api.adoptium.net/v3/binary/version/$v/linux/$a/jdk/hotspot/normal/eclipse" \
        && mkdir -p /opt/linuxjdk-$a && tar -xzf /tmp/jdk.tgz -C /opt/linuxjdk-$a --strip-components=1 && rm /tmp/jdk.tgz; \
    done

# Launch4j (a Java program) makes Omnivox.exe; its bundled windres/ld (32-bit PE header) are
# x86 Linux binaries, so use the system's MinGW ones on any arch.
RUN curl -fsSL -o /tmp/l4j.tgz "https://sourceforge.net/projects/launch4j/files/launch4j-3/3.50/launch4j-3.50-linux-x64.tgz/download" \
    && tar -xzf /tmp/l4j.tgz -C /opt && rm /tmp/l4j.tgz \
    && ln -sf /usr/bin/i686-w64-mingw32-windres /opt/launch4j/bin/windres \
    && ln -sf /usr/bin/i686-w64-mingw32-ld /opt/launch4j/bin/ld

# Jsign (a Java program) Authenticode-signs the Windows files when a signing
# setup is given (tools/package-windows.sh): a certificate file, Azure
# Artifact Signing or another key store.
RUN curl -fsSL -o /opt/jsign.jar "https://github.com/ebourg/jsign/releases/download/7.2/jsign-7.2.jar"

# The AppImage type 2 runtimes (and appimagetool, unused under emulation), both arches.
RUN for a in x86_64 aarch64; do \
        curl -fsSL -o /opt/appimagetool-$a.AppImage "https://github.com/AppImage/appimagetool/releases/download/continuous/appimagetool-$a.AppImage" \
        && chmod +x /opt/appimagetool-$a.AppImage \
        && curl -fsSL -o /opt/runtime-$a "https://github.com/AppImage/type2-runtime/releases/download/continuous/runtime-$a"; \
    done

ENV GRADLE_USER_HOME=/gradle
WORKDIR /work
