import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
}

// The JNI libraries for every desktop platform (make jni / make jni-all),
// where org.wonderly.vocals.NativeLibrary looks for them.
tasks.processResources {
    from("../../build/native") {
        into("org/wonderly/vocals/native")
    }
}

compose.desktop {
    application {
        mainClass = "org.wonderly.omnivox.desktop.MainKt"
        jvmArgs += "--enable-native-access=ALL-UNNAMED"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Omnivox"
            packageVersion = "1.0.0"
        }
    }
}

tasks.register<JavaExec>("snapshot") {
    description = "Renders the app offscreen to a PNG: -Psize=WxH (dp) -Pout=file.png"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.wonderly.omnivox.desktop.SnapshotKt")
    val size = (findProperty("size") as String? ?: "1000x720").split("x")
    args(size[0], size[1], findProperty("out") as String? ?: "build/snapshot.png")
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Djava.awt.headless=true")
}
