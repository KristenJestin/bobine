// The app: Kotlin and Jetpack Compose over libmpv (a pinned prebuilt AAR, see
// THIRD-PARTY-NOTICES.md) and the `core` module's `BobineCore`, never the generated bindings. The
// player and the core are reached through `Mpv` and `BobineCore`, so the logic is tested with fakes.
// Its version is the repository's (`tools/version.sh`, docs/releases.md, "The Android app"), given
// by CI as -Pbobine.version and -Pbobine.versionCode (`version-code.sh`); a build by hand says none.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersion: String = providers.gradleProperty("bobine.version").getOrElse("0.0.0-local")
val appVersionCode: Int = providers.gradleProperty("bobine.versionCode").map(String::toInt).getOrElse(1)

android {
    namespace = "org.bobine.app"
    // 36, not 35: the libmpv AAR says it needs to be compiled against 36 at least. The app still
    // targets 35.
    compileSdk = 36
    defaultConfig {
        applicationId = "org.bobine.app"
        minSdk = 29
        targetSdk = 35
        versionName = appVersion
        versionCode = appVersionCode
        // Phones are arm64; x86_64 keeps an emulator possible. The AAR's 32-bit libraries would
        // only weigh on the APK.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // The emulator's tests (`app/src/androidTest`) play films `emulator.sh` generates with ffmpeg
    // into this folder; they reach the test APK as its assets, so no picker is needed.
    sourceSets.getByName("androidTest").assets.srcDir(layout.buildDirectory.dir("emulator-media"))
    // The debug key, kept in the repository so every debug APK (CI's `bobine-android.apk` among
    // them) is signed alike and installs over the last one, downloads kept. Debug only and public
    // by nature: it proves nothing, and the release key never comes near it (docs/releases.md).
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("debug") }
        release {
            isMinifyEnabled = false
            // Unsigned: the build holds no key. CI's `android-sign` job, in its own environment,
            // signs the APK a beta or a release carries (docs/releases.md).
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    testOptions { unitTests { isIncludeAndroidResources = true } }
}

// Robolectric runs a real Android's classes from an `android-all` jar per SDK: the tests'
// (`@Config(sdk = [34])`, and 30 for the installer's session before Android 12) and the app's
// `targetSdk` (35), which it asks for too. Left alone it
// fetches them from Maven while the tests run, and a network hiccup fails the build. They are
// resolved here as Gradle dependencies (cached, checked), copied to a folder every test task waits
// for, and Robolectric is told to read that folder and fetch nothing. The versions are the ones
// Robolectric 4.14.1 names for these SDKs; one configuration per jar, or Gradle keeps only the
// newest of one module in two versions.
val robolectricJarVersions = listOf("11-robolectric-6757853-i7", "14-robolectric-10818077-i7", "15-robolectric-12650502-i7")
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

// every_bundled_library_is_in_the_notices: each library the APK carries (the runtime classpath of
// the debug APK CI keeps and of the release one) is named in THIRD-PARTY-NOTICES.md as
// `group:name`, so none ships without its licence. A BOM only sets versions and carries nothing.
val notices = rootProject.layout.projectDirectory.file("../../THIRD-PARTY-NOTICES.md")
tasks.register("every_bundled_library_is_in_the_notices") {
    // Looked up here, when the task is configured: the Android plugin makes these configurations
    // only after this script has run.
    val bundledLibraries = listOf("debugRuntimeClasspath", "releaseRuntimeClasspath").map { name ->
        configurations.named(name).map { classpath ->
            classpath.incoming.resolutionResult.allComponents
                .filterNot { component ->
                    component.variants.any { variant ->
                        variant.attributes.keySet().any {
                            it.name == "org.gradle.category" &&
                                variant.attributes.getAttribute(it).toString() == "platform"
                        }
                    }
                }
                .mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                .map { "${it.group}:${it.module}" }
        }
    }
    inputs.file(notices)
    doLast {
        val text = notices.asFile.readText()
        val bundled = bundledLibraries.flatMap { it.get() }.toSortedSet()
        val missing = bundled.filterNot { "`$it`" in text }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "THIRD-PARTY-NOTICES.md does not name ${missing.size} of the APK's libraries:\n" +
                    missing.joinToString("\n"),
            )
        }
        logger.lifecycle("every_bundled_library_is_in_the_notices: ${bundled.size} libraries, all named")
    }
}

// The licences the Settings page shows (#241): THIRD-PARTY-NOTICES.md, among the APK's assets.
abstract class NoticesAsset : DefaultTask() {
    @get:InputFile
    abstract val licences: RegularFileProperty

    @get:OutputDirectory
    abstract val folder: DirectoryProperty

    @TaskAction
    fun copy() {
        val into = folder.get().asFile
        into.mkdirs()
        licences.get().asFile.copyTo(into.resolve("THIRD-PARTY-NOTICES.md"), overwrite = true)
    }
}
val noticesAsset = tasks.register<NoticesAsset>("noticesAsset") { licences.set(notices) }
androidComponents {
    onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(noticesAsset, NoticesAsset::folder) }
}

dependencies {
    implementation(project(":core"))
    // libmpv 0.41.0 with ffmpeg 8.1, libass and libplacebo, for Android (THIRD-PARTY-NOTICES.md).
    implementation("dev.jdtech.mpv:libmpv:1.0.0")
    // Compose 1.11 (#265): its test rule (`junit4.v2`) resumes effects on the main thread, as the app
    // does. 1.12 would ask compileSdk 37 and AGP 9.2.
    val compose = platform("androidx.compose:compose-bom:2026.06.01")
    implementation(compose)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // The downloads and the sync of the offline plays, run with the app closed (#149).
    implementation("androidx.work:work-runtime-ktx:2.10.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.work:work-testing:2.10.1")

    androidTestImplementation(compose)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
