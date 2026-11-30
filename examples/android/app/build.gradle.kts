plugins {
    id("com.android.application")
}

android {
    namespace = "org.wonderly.vocals.example"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.wonderly.vocals.example"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        externalNativeBuild {
            cmake {
                // -DVOCALS_HR=ON adds the AMBE+2-compatible half-rate modes;
                // read docs/PATENTS.md before distributing such a build.
                arguments += listOf("-DVOCALS_HR=OFF")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // The Java binding is shared with the desktop (java/src).
    sourceSets {
        getByName("main") {
            java.srcDir("../../../java/src")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
