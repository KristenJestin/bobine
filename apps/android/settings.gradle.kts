// The Android app. `app` is the screens and the player; `core` is the Kotlin side of the Rust core
// (`crates/bobine-mobile`): its library built for the phone and the emulator, and its bindings,
// which the screens never see.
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
include(":core")
include(":app")
