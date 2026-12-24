import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// The LAN workspace's server (ADR 0021): the same geocrew-server, built for each ABI as a static program the app runs
// from its native library folder, where Android lets apps run programs. Go comes from GEOCREW_GO or the PATH; without
// it the app is built without the LAN server, and says so when asked for it.
val lanServerOut = layout.buildDirectory.dir("lanserver/jniLibs")
val goCommand = providers.environmentVariable("GEOCREW_GO").getOrElse("go")
val serverDir = rootProject.file("../server")
val hasGo = runCatching {
    providers.exec { commandLine(goCommand, "version"); isIgnoreExitValue = true }.result.get().exitValue == 0
}.getOrDefault(false)
// Only arm64: an x86_64 build stops at its first file look-up, as Android's system call filter for apps refuses the old
// lstat the SQLite library makes there (seen on the emulator, 2026-11-29); arm64 has no such call.
val lanServerBuilds = mapOf("arm64-v8a" to "arm64").map { (abi, arch) ->
    tasks.register<Exec>("buildLanServer-$abi") {
        onlyIf { hasGo }
        inputs.dir(serverDir.resolve("cmd"))
        inputs.dir(serverDir.resolve("internal"))
        inputs.file(serverDir.resolve("go.mod"))
        inputs.file(serverDir.resolve("go.sum"))
        val out = lanServerOut.map { it.file("$abi/libgeocrew_server.so") }
        outputs.file(out)
        workingDir = serverDir
        environment("GOOS", "linux")
        environment("GOARCH", arch)
        environment("CGO_ENABLED", "0")
        commandLine(goCommand, "build", "-trimpath", "-ldflags=-s -w -X main.version=lan", "-o", out.get().asFile.path, "./cmd/geocrew-server")
    }
}

// The user manual (manual/zh, manual/en) goes into the app, to be read with no signal: a chapter by its number, zh/02.md, as
// names in Chinese do not get through every tool that packs an app.
val manualOut = layout.buildDirectory.dir("manualAssets")
val copyManual = tasks.register<Sync>("copyManual") {
    from(rootProject.file("../manual")) {
        include("zh/**", "en/**")
        rename("""(\d\d)-.*\.md""", "$1.md")
    }
    into(manualOut.map { it.dir("manual") })
}

// The version, from -Pgeocrew.version (the release workflow gives the tag's), and its versionCode as
// protocol/docs/releases.md (section 4) has it, so that a newer version always installs over an older one. Without it,
// a development build of the version main is heading for (android/version.properties), 0.1.0-dev: versionCode 1, and
// no update check.
val nextVersion = rootProject.file("version.properties").readLines().firstNotNullOfOrNull { Regex("""version=(.+)""").matchEntire(it.trim())?.groupValues?.get(1) }
val appVersion = providers.gradleProperty("geocrew.version").getOrElse("${nextVersion ?: "0.0.0"}-dev")
val appVersionCode = versionCodeOf(appVersion)

fun versionCodeOf(version: String): Int? {
    val m = Regex("""(\d+)\.(\d+)\.(\d+)(-nightly\.(\d+))?""").matchEntire(version) ?: return null
    val (major, minor, patch) = (1..3).map { m.groupValues[it].toInt() }
    if (major > 20 || minor > 99 || patch > 99) return null
    // A release 9999; a nightly build the number after nightly., 12 for -nightly.12 (releases.md 4.1).
    val n = if (m.groupValues[4].isEmpty()) 9999 else m.groupValues[5].toIntOrNull()?.takeIf { it in 1..9998 } ?: return null
    return ((major * 100 + minor) * 100 + patch) * 10000 + n
}

// Where the app looks for its updates (protocol/docs/releases.md section 3): -Pgeocrew.updateFeed for a mirror's.
// -Pgeocrew.store=true for a build a store or F-Droid updates: it never looks.
val updateFeed = providers.gradleProperty("geocrew.updateFeed").getOrElse("https://api.github.com/repos/GeoCrew-Dev/GeoCrew/releases?per_page=100")
val forStore = providers.gradleProperty("geocrew.store").map { it.toBoolean() }.getOrElse(false)

// The emulator's x86_64 libraries go into a release only with -Pgeocrew.emulator=true, to try a release there.
val forEmulator = providers.gradleProperty("geocrew.emulator").map { it.toBoolean() }.getOrElse(false)

// The release key, from the environment (the release workflow's secrets, docs/android-release.md); without it a
// release build is unsigned.
val releaseKeystore = providers.environmentVariable("GEOCREW_KEYSTORE").orNull

android {
    namespace = "org.geocrew.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.geocrew.android"
        minSdk = 31 // ADR 0002
        targetSdk = 36
        versionCode = appVersionCode ?: 1
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "UPDATE_FEED", "\"$updateFeed\"")
        buildConfigField("boolean", "CHECK_UPDATES", (!forStore).toString())
    }
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.environmentVariable("GEOCREW_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("GEOCREW_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("GEOCREW_KEY_PASSWORD").get()
            }
        }
    }
    // 64-bit only (ADR 0002). A release is for phones: x86_64 is for the emulator, and would make every download a third
    // bigger.
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            ndk { abiFilters += listOf("arm64-v8a") + (if (forEmulator) listOf("x86_64") else emptyList()) }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets["main"].jniLibs.srcDir(lanServerOut)
    sourceSets["main"].assets.srcDir(manualOut)
    // The LAN server is run as a program from the native library folder, so it has to be there as a file (ADR 0021).
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // A Go program, stripped already: the build's strip is for C libraries.
            keepDebugSymbols += "**/libgeocrew_server.so"
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// GeoCrew-Native's AAR (GDAL, PROJ, GEOS), put there by scripts/fetch-native.sh (ADR 0016).
val nativeAar = rootProject.file("native/geocrew-native.aar")

tasks.named("preBuild") {
    dependsOn(lanServerBuilds)
    dependsOn(copyManual)
    doFirst { check(nativeAar.exists()) { "${nativeAar.path} is missing: run android/scripts/fetch-native.sh" } }
}

dependencies {
    implementation(files(nativeAar))
    implementation(project(":storage"))
    implementation(project(":core:files"))
    implementation(project(":core:layers"))
    implementation(project(":core:style"))
    implementation(project(":core:sync"))
    implementation(project(":core:ai"))
    testImplementation(kotlin("test-junit"))
    implementation(libs.maplibre)
    implementation(libs.okhttp)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.activity.compose)
    debugImplementation(libs.compose.ui.tooling)
    // Walks through the app on an emulator (ADR 0016).
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    constraints {
        androidTestImplementation("androidx.test.espresso:espresso-core:${libs.versions.espresso.get()}") {
            because("Compose's tests ask for an older one, which stops on Android 16")
        }
    }
}
