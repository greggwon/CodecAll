plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.kotlin.multiplatform.library")
}

// -Pvocals.hr=true adds the AMBE+2-compatible half-rate modes on iOS (as
// androidApp); read docs/PATENTS.md before distributing such a build.
val hr = (findProperty("vocals.hr") as String?)?.toBoolean() ?: false

// The iOS targets only where they can be built: a Mac with Xcode (its iPhone
// SDK). Elsewhere (Linux, Windows, a Mac without Xcode) the build is Android
// and desktop only. -Pomnivox.ios=false leaves them out on a Mac too.
val iosTargets = (findProperty("omnivox.ios") as String?)?.toBoolean() != false &&
    System.getProperty("os.name").startsWith("Mac") &&
    providers.exec {
        commandLine("xcrun", "--sdk", "iphoneos", "--show-sdk-path")
        isIgnoreExitValue = true
    }.result.get().exitValue == 0

kotlin {
    androidLibrary {
        namespace = "org.wonderly.omnivox.shared"
        compileSdk = 37
        minSdk = 24
    }
    jvm("desktop")
    // iOS: the vocals C library through cinterop, built for each target by
    // the repository's Makefile (buildVocals* below).
    if (iosTargets) listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        val libDir = layout.buildDirectory.dir("vocals/${target.name}").get().asFile
        val build = tasks.register<Exec>("buildVocals${target.name.replaceFirstChar { it.uppercase() }}") {
            val triple = if (target.name == "iosArm64") "arm64-apple-ios26.0" else "arm64-apple-ios26.0-simulator"
            val sdk = if (target.name == "iosArm64") "iphoneos" else "iphonesimulator"
            workingDir = rootDir.parentFile
            commandLine(
                "sh", "-c",
                "make -s lib HR=${if (hr) 1 else 0} LIBDIR='$libDir' CC=\"$(xcrun -sdk $sdk -f clang) -isysroot $(xcrun -sdk $sdk --show-sdk-path) -target $triple\""
            )
            outputs.file(File(libDir, "libvocals.a"))
            outputs.upToDateWhen { false } // make decides
        }
        target.compilations.getByName("main").cinterops.create("vocals") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/vocals.def"))
            includeDirs(rootDir.resolve("../include"))
            extraOpts("-libraryPath", libDir.absolutePath)
            tasks.named(interopProcessingTaskName) { dependsOn(build) }
        }
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.materialIconsExtended)
            implementation(compose.ui)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        // Android and desktop are both JVMs: the codec (JNI), UDP and HTTP
        // code in src/jvmCommon serves both.
        androidMain {
            kotlin.srcDir("src/jvmCommon/kotlin")
            dependencies {
                api(project(":vocals"))
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
            }
        }
        val desktopMain by getting {
            kotlin.srcDir("src/jvmCommon/kotlin")
            dependencies {
                api(project(":vocals"))
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
                // Passwords: macOS Keychain, Windows Credential Manager, Linux Secret Service.
                implementation("com.github.javakeyring:java-keyring:1.0.4")
            }
        }
    }
}

// embedAndSignAppleFrameworkForXcode is Xcode's build step: it takes the
// architecture, SDK and output folder from the settings Xcode passes it, so
// run from Terminal it can only fail. Say what to run instead.
gradle.taskGraph.whenReady {
    if (allTasks.any { it.name == "embedAndSignAppleFrameworkForXcode" } && System.getenv("SDK_NAME") == null) {
        throw GradleException(
            "embedAndSignAppleFrameworkForXcode only runs inside an Xcode build (Xcode passes it the " +
                "architecture and SDK). From Terminal: tools/release-ios.sh builds the iOS app (Kotlin " +
                "included) and --upload sends it to TestFlight; ./gradlew :shared:compileKotlinIosArm64 " +
                "just checks that the Kotlin compiles."
        )
    }
}
