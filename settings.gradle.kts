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
        // apply the version catalog to use the new dependency shortcut
        create("spigots") {
            from("io.typst:spigot-catalog:1.1.1")
            // if you need to override the version:
            // version("spigot-api", "1.21.10-R0.1-SNAPSHOT")
            // to see the catalog declaration, double tab shift in IDE, search spigot-catalog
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
listOf("spigot", "bungee", "nukkit", "common").forEach { includeAs("$it-catalog", "catalog/$it") }
listOf("bridge", "core", "paper", "fabric", "standalone").forEach { includeAs("scenario-$it", "scenario/$it") }
