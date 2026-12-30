import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    `java-library`
    // the one that Gradle has, since the Gradle plugin runs with it
    kotlin("jvm") version embeddedKotlinVersion
    id("io.typst.spigradle.central.publish") // build-logic/central-publish
}

kotlin {
    compilerOptions {
        val kotlinVersion = KotlinVersion.fromVersion(property("kotlin.version")!!.toString())
        apiVersion = kotlinVersion
        languageVersion = kotlinVersion
    }
}

description = "What Spigradle does without Gradle: it installs the server and the client, and finds the main class of a plugin."
version = property("spigradle.version")!!

dependencies {
    implementation(libs.kotlin.stdlib)
    implementation(libs.asm)
    implementation(libs.gson)
    implementation(libs.snakeyamlEngine)
    implementation(libs.kotlinx.collections.immutable)
    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.kotlin.test.junit5)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

publishing {
    publications.named<MavenPublication>("spigradleCore") {
        from(components["java"])
    }
}
