// The app: Kotlin and Jetpack Compose over libmpv (a pinned prebuilt AAR, see
// THIRD-PARTY-NOTICES.md). The player is reached through `Mpv`, so its logic is tested with a fake.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "org.bobine.app"
    // 36, not 35: the libmpv AAR says it needs to be compiled against 36 at least. The app still
    // targets 35.
    compileSdk = 36
    defaultConfig {
        applicationId = "org.bobine.app"
        minSdk = 29
        targetSdk = 35
        versionName = "0.0.0-proto"
        versionCode = 1
        // Phones are arm64; x86_64 keeps an emulator possible. The AAR's 32-bit libraries would
        // only weigh on the APK.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // The emulator's tests (`app/src/androidTest`) play films `emulator.sh` generates with ffmpeg
    // into this folder; they reach the test APK as its assets, so no picker is needed.
    sourceSets.getByName("androidTest").assets.srcDir(layout.buildDirectory.dir("emulator-media"))
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    testOptions { unitTests { isIncludeAndroidResources = true } }
}

// Robolectric runs a real Android's classes from an `android-all` jar per SDK: the tests'
// (`@Config(sdk = [34])`) and the app's `targetSdk` (35), which it asks for too. Left alone it
// fetches them from Maven while the tests run, and a network hiccup fails the build. They are
// resolved here as Gradle dependencies (cached, checked), copied to a folder every test task waits
// for, and Robolectric is told to read that folder and fetch nothing. The versions are the ones
// Robolectric 4.14.1 names for these SDKs; one configuration per jar, or Gradle keeps only the
// newest of one module in two versions.
val robolectricJarVersions = listOf("14-robolectric-10818077-i7", "15-robolectric-12650502-i7")
val robolectricJarsDir: Provider<Directory> = layout.buildDirectory.dir("robolectric-jars")
val fetchRobolectricJars by tasks.registering(Sync::class) {
    robolectricJarVersions.forEach { version ->
        from(
            configurations.detachedConfiguration(
                dependencies.create("org.robolectric:android-all-instrumented:$version"),
            ),
        )
    }
    into(robolectricJarsDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(fetchRobolectricJars)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricJarsDir.get().asFile.absolutePath)
}

dependencies {
    // libmpv 0.41.0 with ffmpeg 8.1, libass and libplacebo, for Android (THIRD-PARTY-NOTICES.md).
    implementation("dev.jdtech.mpv:libmpv:1.0.0")
    val compose = platform("androidx.compose:compose-bom:2025.08.00")
    implementation(compose)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")

    androidTestImplementation(compose)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
