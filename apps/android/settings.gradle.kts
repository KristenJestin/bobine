// The Android app. `app` is the screens and the player; a `core` module (the Kotlin side of the
// Rust core) is meant to sit beside it later, included here the same way.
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
rootProject.name = "bobine-android"
include(":app")
