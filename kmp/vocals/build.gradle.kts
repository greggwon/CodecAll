// The vocals JNI binding from java/src. The natives come separately: the
// Android app builds libvocals_jni.so with CMake, the desktop app carries
// build/native (make jni / make jni-all) in its jar.
plugins {
    `java-library`
}

sourceSets {
    main {
        java.srcDir("../../java/src")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(8)
    options.compilerArgs.add("-Xlint:-options")
}
