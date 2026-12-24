import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Reports of the field work (notebooks, labels, lists) laid out and written as Word and PDF: plain Kotlin, no Android, tested on the JVM (ADR 0016, 0027).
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
    api(project(":core:geology"))
    testImplementation(kotlin("test-junit"))
}
