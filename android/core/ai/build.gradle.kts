import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The AI assistant's model client and planner (ADR 0011): plain Kotlin, no Android, tested on the JVM (ADR 0016).
// One OpenAI-compatible client for the phone's own key and, later, the server's proxy.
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
    api(project(":core:action"))
    api(libs.kotlinx.serialization.json)
    testImplementation(kotlin("test-junit"))
}
