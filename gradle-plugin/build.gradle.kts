import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    `kotlin-dsl`
    `java-gradle-plugin`
    id("spigradle-docs")
    id("spigradle-publish")
}
kotlin {
    compilerOptions {
        val kotlinVersion = KotlinVersion.fromVersion(property("kotlin.version")!!.toString())
        apiVersion = kotlinVersion
        languageVersion = kotlinVersion
    }
}

description = "An intelligent Gradle plugin for developing Minecraft resources."
version = property("spigradle.version")!!

// the jars that `setupScenario` and `runClient` write into the project
val scenarioJars = configurations.create("scenarioJars") {
    isCanBeConsumed = false
    isTransitive = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
    }
}
val scenarioVersion = property("scenario.version").toString()
// they need a newer one than Spigradle
val scenarioJava = extensions.getByType<JavaToolchainService>().launcherFor {
    languageVersion = JavaLanguageVersion.of(25)
}

dependencies {
    scenarioJars("io.typst:scenario-core:$scenarioVersion") {
        attributes {
            // with its dependencies in it
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.SHADOWED))
        }
    }
    scenarioJars("io.typst:scenario-paper:$scenarioVersion")
    scenarioJars("io.typst:scenario-fabric:$scenarioVersion")
    compileOnly(libs.spigot.api) // make dokka resolve the spigot-api class
    implementation(libs.kotlin.stdlib)
    implementation(libs.asm)
    implementation(libs.gson)
    implementation(libs.snakeyamlEngine)
    implementation(libs.ideaExt.plugin)
    implementation(libs.commons.lang3)
    implementation(libs.commons.text)
    implementation(libs.kotlinx.collections.immutable)
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testImplementation(libs.kotlin.test.junit5)
    testImplementation(gradleTestKit())
    testImplementation("io.typst:catalog")
}

configurations {
    testImplementation {
        extendsFrom(implementation.get())
    }
}

tasks {
    processResources {
        into("scenario") {
            from(scenarioJars)
            // without the version: scenario/scenario-fabric.jar
            rename { it.replace(Regex("-\\d.*(?=\\.jar$)"), "") }
        }
    }

    test {
        useJUnitPlatform()
        // Each fork starts its own TestKit daemons; more forks than ~1/3 of the cores slows down by contention
        maxParallelForks = (Runtime.getRuntime().availableProcessors() / 3).coerceAtLeast(1)
        testLogging {
            events("passed", "skipped", "failed")
        }
        // the test projects resolve the catalogs from this repository, published by `SpigradleCatalogPublishPlugin`
        val testRepo = isolated.rootProject.projectDirectory.dir("build/spigradle-test-repo")
        dependsOn(listOf("spigot", "bungee", "nukkit", "common").map {
            ":$it-catalog:publishAllPublicationsToSpigradleTestRepository"
        })
        systemProperty("spigradle.test.repo", testRepo.asFile.toURI().toString())
        jvmArgumentProviders.add(CommandLineArgumentProvider {
            listOf("-Dspigradle.test.scenario.java=${scenarioJava.get().metadata.installationPath}")
        })
    }

    val writeVersionFile by registering {
        val versionText = version.toString()
        val output = isolated.rootProject.projectDirectory.file("version.txt")
        inputs.property("version", versionText)
        outputs.file(output)
        doLast {
            output.asFile.writeText(versionText)
        }
    }

    assemble {
        dependsOn(writeVersionFile)
    }

    dokka {
        moduleName = "spigradle"
    }
}
