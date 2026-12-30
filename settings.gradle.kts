pluginManagement {
    includeBuild("build-logic")

    repositories {
        mavenLocal()
        gradlePluginPortal()
        mavenCentral()
        // Loom, for scenario-fabric
        maven("https://maven.fabricmc.net/")
    }
}

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        gradlePluginPortal()
        maven("https://hub.spigotmc.org/nexus/content/groups/public/")
    }
    versionCatalogs {
        // scenario-paper is built with a released Spigradle: replace it with paper-catalog once that's released
        create("spigots") {
            from("io.typst:spigot-catalog:1.1.1")
        }
        create("commons") {
            from("io.typst:common-catalog:1.1.0")
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "spigradle"

include("gradle-plugin", "intellij-plugin")
includeBuild("build-logic")

// The folders have short names, but the projects need their full ones: Gradle silently drops one of two projects with the
// same group and name, and Maven has only the name.
fun includeAs(name: String, folder: String) {
    include(name)
    project(":$name").projectDir = file(folder)
}
includeAs("spigradle-core", "core")
listOf("paper", "bungee", "nukkit", "common").forEach { includeAs("$it-catalog", "catalog/$it") }
listOf("bridge", "core", "paper", "fabric", "standalone").forEach { includeAs("scenario-$it", "scenario/$it") }
