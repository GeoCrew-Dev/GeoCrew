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

android {
    namespace = "org.geocrew.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.geocrew.android"
        minSdk = 31 // ADR 0002
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-dev"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") } // 64-bit only (ADR 0002)
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    sourceSets["main"].jniLibs.srcDir(lanServerOut)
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
    doFirst { check(nativeAar.exists()) { "${nativeAar.path} is missing: run android/scripts/fetch-native.sh" } }
}

dependencies {
    implementation(files(nativeAar))
    implementation(project(":storage"))
    implementation(project(":core:files"))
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
}
