pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "Omnivox"
// vocals: the Java JNI binding (java/src), shared by Android and desktop.
// shared: the protocols, sessions and Compose UI for every platform.
include(":vocals", ":shared", ":desktopApp")

// androidApp: only with an Android SDK (ANDROID_HOME, ANDROID_SDK_ROOT or
// sdk.dir in local.properties), so the desktop app builds without one.
val androidSdk = run {
    val local = java.util.Properties()
    val localFile = file("local.properties")
    if (localFile.isFile) localFile.inputStream().use { local.load(it) }
    listOfNotNull(System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT"), local.getProperty("sdk.dir"))
        .firstOrNull { File(it).isDirectory }
}
if (androidSdk != null) {
    include(":androidApp")
} else {
    val why = "No Android SDK found, so the Android app is left out of this build. To build it, install " +
        "Android Studio (it installs the SDK) or Google's command-line tools, accept the SDK licenses once " +
        "(sdkmanager --licenses), and either set ANDROID_HOME to the SDK folder or put " +
        "sdk.dir=/path/to/Android/sdk in kmp/local.properties."
    if (gradle.startParameter.taskNames.any { it.contains("androidApp") }) throw GradleException(why)
    println("Note: $why")
}
