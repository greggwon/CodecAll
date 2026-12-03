plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.kotlin.multiplatform.library")
}

// -Pvocals.hr=true adds the AMBE+2-compatible half-rate modes on iOS (as
// androidApp); read docs/PATENTS.md before distributing such a build.
val hr = (findProperty("vocals.hr") as String?)?.toBoolean() ?: false

kotlin {
    androidLibrary {
        namespace = "org.wonderly.omnivox.shared"
        compileSdk = 35
        minSdk = 24
    }
    jvm("desktop")
    // iOS: the vocals C library through cinterop, built for each target by
    // the repository's Makefile (buildVocals* below).
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        val libDir = layout.buildDirectory.dir("vocals/${target.name}").get().asFile
        val build = tasks.register<Exec>("buildVocals${target.name.replaceFirstChar { it.uppercase() }}") {
            val triple = if (target.name == "iosArm64") "arm64-apple-ios16.0" else "arm64-apple-ios16.0-simulator"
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
