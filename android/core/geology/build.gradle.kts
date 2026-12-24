import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Figures of the ground (stereonets, rose diagrams, statistics) worked out and drawn: plain Kotlin, no Android, tested on the JVM (ADR 0016, 0027).
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core:project"))
    testImplementation(kotlin("test-junit"))
}
