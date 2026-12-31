import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
}

val omnivoxVersion = findProperty("omnivox.version") as String
val omnivoxBuild = findProperty("omnivox.build") as String

// Which desktop's Skia to bundle: this machine's by default; the Docker
// packagers (tools/package-windows.sh, tools/package-linux.sh) pass
// -Pomnivox.desktopTarget=windows-x64 / linux-x64 / linux-arm64.
val desktopTarget = findProperty("omnivox.desktopTarget") as String?

// -Pomnivox.appStore=true packages for the Mac App Store (sandboxed .pkg
// for TestFlight), signed with the "3rd Party Mac Developer" certificates
// and the provisioning profiles in desktopApp/macos (docs: kmp/DISTRIBUTION.md).
val appStore = (findProperty("omnivox.appStore") as String?)?.toBoolean() ?: false

dependencies {
    implementation(project(":shared"))
    implementation(
        when (desktopTarget) {
            null -> compose.desktop.currentOs
            "windows-x64" -> compose.desktop.windows_x64
            "linux-x64" -> compose.desktop.linux_x64
            "linux-arm64" -> compose.desktop.linux_arm64
            "macos-arm64" -> compose.desktop.macos_arm64
            "macos-x64" -> compose.desktop.macos_x64
            else -> error("unknown omnivox.desktopTarget $desktopTarget")
        }
    )
}

// This machine's codec library (the vocals C library through JNI), built by
// the repository's Makefile (make jni-host) before it's packed into the app,
// so a fresh clone builds a desktop app that works without a separate step.
// Other platforms' libraries come from make jni-all (Docker). When something
// needed is missing, the build stops and says what to install.
val hr = (findProperty("vocals.hr") as String?)?.toBoolean() ?: false
val hostOs = System.getProperty("os.name")
val repoRoot = rootDir.parentFile
fun onPath(cmd: String) = (System.getenv("PATH") ?: "").split(File.pathSeparator).any { File(it, cmd).canExecute() }
val buildHostNative by tasks.registering(Exec::class) {
    description = "Builds this machine's JNI codec library into build/native (make jni-host)."
    // Not when packaging for another platform (the Docker packagers): those
    // libraries are cross-built beforehand (tools/jni_cross.sh).
    onlyIf { !hostOs.startsWith("Windows") && desktopTarget == null }
    workingDir = repoRoot
    commandLine("make", "-s", "jni-host", "HR=${if (hr) 1 else 0}")
    doFirst {
        val missing = listOf("make", "cc").filter { !onPath(it) }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Omnivox's desktop app needs the codec library built from C, and ${missing.joinToString(" and ")} " +
                    "isn't installed. " + if (hostOs.startsWith("Mac")) {
                        "On a Mac, install Apple's command line tools: xcode-select --install"
                    } else {
                        "On Linux, install a C compiler and make, e.g. sudo apt install build-essential " +
                            "(Debian/Ubuntu) or sudo dnf install gcc make (Fedora)."
                    }
            )
        }
    }
}
val checkWindowsNative by tasks.registering {
    onlyIf { hostOs.startsWith("Windows") }
    doLast {
        if (!File(repoRoot, "build/native/windows-x86_64").isDirectory) {
            throw GradleException(
                "The Windows codec library isn't built (build/native/windows-x86_64). It's made with Docker: " +
                    "on a Mac or Linux machine run tools/package-windows.sh for the whole Windows app, or " +
                    "make jni-all HR=1 for just the libraries. Building the desktop app on Windows itself " +
                    "isn't supported yet; the Android build works on Windows."
            )
        }
    }
}

// The JNI libraries for every desktop platform (make jni-host / make jni-all),
// where org.wonderly.vocals.NativeLibrary looks for them.
tasks.processResources {
    dependsOn(buildHostNative, checkWindowsNative)
    from("../../build/native") {
        into("org/wonderly/vocals/native")
    }
}

// The macOS app also carries the codec library as a file in the bundle
// (Contents/app/resources), signed with the app: the App Store sandbox
// won't load a library unpacked at run time. java.library.path points there,
// and NativeLibrary tries that path first.
val macResources = layout.buildDirectory.dir("mac-resources")
val copyMacLibrary by tasks.registering(Copy::class) {
    dependsOn(buildHostNative)
    from("../../build/native/macos/libvocals_jni.dylib")
    into(macResources.map { it.dir("macos") })
}

compose.desktop {
    application {
        mainClass = "org.wonderly.omnivox.desktop.MainKt"
        jvmArgs += listOf("--enable-native-access=ALL-UNNAMED", "-Djava.library.path=\$APPDIR/resources")
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Pkg, TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb, TargetFormat.AppImage)
            packageName = "Omnivox"
            packageVersion = omnivoxVersion
            description = "Ham radio digital voice: P25, YSF, NXDN, DMR, D-STAR and EchoLink"
            vendor = "Gregg Wonderly"
            copyright = "© 2026 Gregg Wonderly"
            // What the bundled Java runtime needs (./gradlew suggestRuntimeModules).
            modules("java.desktop", "java.prefs", "java.naming", "java.net.http", "java.instrument", "jdk.crypto.ec", "jdk.security.auth", "jdk.unsupported", "jdk.accessibility")
            appResourcesRootDir.set(macResources)

            macOS {
                bundleID = "org.wonderly.Omnivox"
                iconFile.set(project.file("../branding/Omnivox.icns"))
                appCategory = "public.app-category.utilities"
                packageBuildVersion = omnivoxBuild
                dmgPackageBuildVersion = omnivoxBuild
                minimumSystemVersion = "12.0"
                infoPlist {
                    extraKeysRawXml = """
                        <key>NSMicrophoneUsageDescription</key>
                        <string>Omnivox sends your voice to the connected network while you hold Push to Talk.</string>
                        <key>ITSAppUsesNonExemptEncryption</key>
                        <false/>
                    """.trimIndent()
                }
                if (appStore) {
                    this.appStore = true
                    signing {
                        sign.set(true)
                        identity.set("GREGG WONDERLY (9S2QFHB63Q)")
                    }
                    provisioningProfile.set(project.file("macos/Omnivox_Mac_App_Store.provisionprofile"))
                    runtimeProvisioningProfile.set(project.file("macos/Omnivox_Mac_App_Store.provisionprofile"))
                    entitlementsFile.set(project.file("macos/entitlements.plist"))
                    runtimeEntitlementsFile.set(project.file("macos/runtime-entitlements.plist"))
                }
            }
            windows {
                iconFile.set(project.file("../branding/Omnivox.ico"))
                menuGroup = "Omnivox"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                // Fixed forever, so newer installers upgrade older ones.
                upgradeUuid = "6f0a8a6e-3c1b-4f7e-9d0e-0b6f1d2a7c55"
            }
            linux {
                iconFile.set(project.file("../branding/Omnivox.png"))
                packageName = "omnivox"
                appCategory = "HamRadio"
                menuGroup = "HamRadio;AudioVideo;Network"
            }
        }
    }
}

afterEvaluate {
    tasks.matching { it.name.startsWith("prepareAppResources") }.configureEach { dependsOn(copyMacLibrary) }
}

tasks.register<JavaExec>("snapshot") {
    description = "Renders the app offscreen to a PNG: -Psize=WxH (dp) -Pout=file.png"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.wonderly.omnivox.desktop.SnapshotKt")
    val size = (findProperty("size") as String? ?: "1000x720").split("x")
    args(size[0], size[1], findProperty("out") as String? ?: "build/snapshot.png")
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Djava.awt.headless=true")
}

tasks.register<JavaExec>("screenshots") {
    description = "Listens to a busy reflector, then renders the web page's screenshots: -Pout=dir -Pminutes=N [-Ptg=91 for a BrandMeister talkgroup]"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.wonderly.omnivox.desktop.ScreenShotsKt")
    args(listOfNotNull(findProperty("out") as String? ?: "build/screenshots", findProperty("minutes") as String? ?: "6", findProperty("tg") as String?))
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Djava.awt.headless=true")
}

// The app's jar and its runtime classpath, for packaging outside jpackage
// (tools/package-windows.sh, tools/package-linux.sh run this in Docker).
tasks.register<Sync>("collectAppJars") {
    description = "Copies desktopApp.jar and its runtime classpath into build/app-jars"
    from(tasks.jar)
    // Some jar names repeat with different contents (androidx and JetBrains
    // both ship runtime-saveable-desktop-1.13.0.jar): keep each, named with
    // its group in front.
    val artifacts = configurations.runtimeClasspath.get().incoming.artifacts.resolvedArtifacts
    val clashes = artifacts.map { all ->
        all.groupBy { it.file.name }.filterValues { it.size > 1 }.values.flatten().associate {
            it.file to ((it.id.componentIdentifier as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)?.group ?: "local")
        }
    }
    from(configurations.runtimeClasspath) {
        eachFile { clashes.get()[file]?.let { name = "$it-$name" } }
    }
    into(layout.buildDirectory.dir("app-jars"))
}
