import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    // the one that spigradle-core has
    kotlin("jvm") version embeddedKotlinVersion
    id("com.gradleup.shadow") version "9.6.1"
}

description = "The command that downloads and starts the games, and runs scenarios in them."

version = property("scenario.version") as String

kotlin {
    compilerOptions {
        val kotlinVersion = KotlinVersion.fromVersion(property("kotlin.version")!!.toString())
        apiVersion = kotlinVersion
        languageVersion = kotlinVersion
    }
}

fun createBundle(name: String): Configuration = configurations.create(name) {
    isCanBeConsumed = false
    isTransitive = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
    }
}

// they need a newer Java than this module, which has to start with an older one to tell what is wrong
val sdk = createBundle("sdk")
val gameJars = createBundle("gameJars")

// starts the server, on its class path
val boot = sourceSets.create("boot")

dependencies {
    implementation(project(":spigradle-core"))
    implementation(libs.kotlin.stdlib)
    sdk(project(":scenario-core"))
    gameJars(project(":scenario-paper"))
    gameJars(project(":scenario-fabric"))
    // the guide
    testRuntimeOnly(files(sdk))
    testImplementation(libs.asm)
    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.kotlin.test.junit5)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks {
    named<JavaCompile>(boot.compileJavaTaskName) {
        // only runs with a Java that can make the cache, see ServerCache
        javaCompiler = project.javaToolchains.compilerFor { languageVersion = JavaLanguageVersion.of(25) }
    }

    val bootJar = register<Jar>("bootJar") {
        archiveBaseName = "scenario-boot"
        from(boot.output)
        // the same bytes each time: the cache is made anew if they change
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }

    processResources {
        into("scenario") {
            from(gameJars)
            from(bootJar)
            // without the version: scenario/scenario-fabric.jar
            rename { it.replace(Regex("-\\d.*(?=\\.jar$)"), "") }
        }
    }

    shadowJar {
        archiveFileName = "scenario.jar"
        from(sdk.elements.map { files -> files.map { zipTree(it) } })
        exclude("META-INF/maven/**", "META-INF/versions/9/module-info.class", "module-info.class")
        manifest.attributes(
            "Main-Class" to "io.typst.scenario.Launcher",
            "Implementation-Version" to version.toString(),
        )
    }

    assemble {
        dependsOn(shadowJar)
    }

    test {
        useJUnitPlatform()
        // the command refuses to run with the one that it's compiled for
        javaLauncher = project.javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
    }
}
