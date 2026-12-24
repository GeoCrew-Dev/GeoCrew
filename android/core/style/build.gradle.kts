import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// How layers are drawn (ADR 0006): the styles the map, the legend and the PDF share. Plain Kotlin, no Android, tested on the JVM (ADR 0016).
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.kotlinx.serialization.json)
    api(project(":core:project"))
    implementation(project(":core:files"))
    testImplementation(kotlin("test-junit"))
}
