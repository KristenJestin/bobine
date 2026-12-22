// The Kotlin side of the Rust core (#147): the library `crates/bobine-mobile` built with `cargo ndk`
// for the phone (arm64-v8a) and the emulator (x86_64) at the app's minSdk, aligned on 16 KB, its
// symbols kept apart; the Kotlin bindings UniFFI generates from it; and the wrapper the screens use
// (`BobineCore`), never the bindings themselves. Shaped after Flottille's `apps/android/core`.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

val repository: File = rootProject.projectDir.resolve("../..").canonicalFile
val cargoTarget: File = System.getenv("CARGO_TARGET_DIR")?.let(::File) ?: repository.resolve("target")
val ndkHome: String = System.getenv("ANDROID_NDK_HOME") ?: System.getenv("ANDROID_NDK_LATEST_HOME") ?: ""
/** Each ABI the app ships (the app's `abiFilters`), and Rust's target for it. */
val abis = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")
val library = "libbobine_mobile.so"
val jniLibs: File = layout.buildDirectory.dir("rust/jniLibs").get().asFile
val symbols: File = layout.buildDirectory.dir("rust/symbols").get().asFile
val bindingsOut: File = layout.buildDirectory.dir("generated/uniffi").get().asFile

android {
    namespace = "org.bobine.core"
    compileSdk = 36
    defaultConfig {
        minSdk = 29
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    sourceSets["main"].java.srcDir(bindingsOut)
    sourceSets["main"].jniLibs.srcDir(jniLibs)
    packaging {
        // Stripped here already (`rustLibraries`): AGP leaves them as they are.
        jniLibs.keepDebugSymbols += "**/$library"
    }
}

/** Runs `command` in the repository, its output shown; fails the build when it fails. */
fun run(command: List<String>, environment: Map<String, String> = emptyMap()) {
    val process = ProcessBuilder(command).directory(repository).inheritIO()
    process.environment().putAll(environment)
    val code = process.start().waitFor()
    check(code == 0) { "${command.joinToString(" ")} failed ($code)" }
}

// The library for each ABI at the app's minSdk (29), every LOAD segment aligned on 16 KB (the pages
// of Android 15), whatever the NDK's default.
val rustAndroid by tasks.registering {
    doLast {
        val flags = "-C link-arg=-Wl,-z,max-page-size=16384"
        run(
            listOf("cargo", "ndk", "--platform", "29") +
                abis.keys.flatMap { listOf("-t", it) } +
                listOf("build", "--release", "--locked", "-p", "bobine-mobile", "--lib"),
            mapOf("ANDROID_NDK_HOME" to ndkHome) +
                abis.values.associate {
                    "CARGO_TARGET_${it.uppercase().replace('-', '_')}_RUSTFLAGS" to flags
                },
        )
    }
}

// The symbols kept apart (`build/rust/symbols/<abi>`, for a crash's stack), the libraries shipped
// stripped of them (`build/rust/jniLibs/<abi>`).
val rustLibraries by tasks.registering {
    dependsOn(rustAndroid)
    outputs.dirs(jniLibs, symbols)
    doLast {
        val strip = "$ndkHome/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
        abis.forEach { (abi, triple) ->
            val built = cargoTarget.resolve("$triple/release/$library")
            val kept = symbols.resolve(abi).apply { mkdirs() }.resolve(library)
            built.copyTo(kept, overwrite = true)
            val shipped = jniLibs.resolve(abi).apply { mkdirs() }.resolve(library)
            run(listOf(strip, "--strip-all", "-o", shipped.path, built.path))
        }
    }
}

// The library for this machine: what the bindings are generated from.
val rustHost by tasks.registering {
    doLast { run(listOf("cargo", "build", "--locked", "-p", "bobine-mobile", "--lib")) }
}

val bindings by tasks.registering {
    dependsOn(rustHost)
    outputs.dir(bindingsOut)
    doLast {
        run(
            listOf(
                "cargo", "run", "--locked", "-p", "bobine-mobile", "--features", "bindgen",
                "--bin", "uniffi-bindgen", "--", "generate", "--language", "kotlin", "--no-format",
                "--out-dir", bindingsOut.path, cargoTarget.resolve("debug/$library").path,
            ),
        )
    }
}

tasks.named("preBuild") { dependsOn(bindings) }
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }
    .configureEach { dependsOn(rustLibraries) }

dependencies {
    // The bindings reach the library through JNA; on the phone, its Android archive.
    implementation("net.java.dev.jna:jna:5.17.0@aar")
}
