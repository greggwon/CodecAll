plugins {
    id("com.android.application")
    kotlin("plugin.compose")
}

// -Pvocals.hr=true adds the AMBE+2-compatible half-rate modes (DMR, YSF,
// NXDN); read docs/PATENTS.md before distributing such a build.
val hr = (findProperty("vocals.hr") as String?)?.toBoolean() ?: false

android {
    namespace = "org.wonderly.omnivox.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.wonderly.omnivox"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        externalNativeBuild {
            cmake {
                arguments += listOf("-DVOCALS_HR=" + (if (hr) "ON" else "OFF"))
            }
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
}
