import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("plugin.compose")
}

// -Pvocals.hr=true adds the AMBE+2-compatible half-rate modes (DMR, YSF,
// NXDN); read docs/PATENTS.md before distributing such a build.
val hr = (findProperty("vocals.hr") as String?)?.toBoolean() ?: false

// Release signing for sideloading: a properties file outside the repository
// (storeFile, storePassword, keyAlias, keyPassword), by default
// ~/.config/omnivox/android-signing.properties (tools/android-keystore.sh
// makes one), or -Pomnivox.signing=/path/to/file.
val signingFile = file((findProperty("omnivox.signing") as String?)
    ?: (System.getProperty("user.home") + "/.config/omnivox/android-signing.properties"))
val releaseKey = Properties().apply { if (signingFile.isFile) signingFile.inputStream().use { load(it) } }

android {
    namespace = "org.wonderly.omnivox.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.wonderly.omnivox"
        minSdk = 24
        targetSdk = 36
        versionCode = (findProperty("omnivox.build") as String).toInt()
        versionName = findProperty("omnivox.version") as String
        externalNativeBuild {
            cmake {
                arguments += listOf("-DVOCALS_HR=" + (if (hr) "ON" else "OFF"))
            }
        }
    }

    signingConfigs {
        if (releaseKey.isNotEmpty()) {
            create("release") {
                storeFile = file(releaseKey.getProperty("storeFile"))
                storePassword = releaseKey.getProperty("storePassword")
                keyAlias = releaseKey.getProperty("keyAlias")
                keyPassword = releaseKey.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("androidx.activity:activity-compose:1.10.1")
    // Android Auto and media controls (CarService)
    implementation("androidx.media3:media3-session:1.11.1")
}

// apk name: Omnivox-1.0.0-release.apk
base.archivesName = "Omnivox-" + (findProperty("omnivox.version") as String)
