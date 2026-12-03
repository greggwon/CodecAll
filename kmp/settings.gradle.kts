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
include(":vocals", ":shared", ":androidApp", ":desktopApp")
