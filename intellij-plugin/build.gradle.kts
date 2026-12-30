import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    // the IDE is compiled with a newer Kotlin than the one embedded in Gradle, which gradle-plugin uses
    id("org.jetbrains.kotlin.jvm") version "2.4.0"
    id("org.jetbrains.changelog") version "2.5.0"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

description = "An IntelliJ IDEA plugin with a Spigradle project wizard and a bukkit-view preview."

version = property("intellij.plugin.version") as String

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

base {
    archivesName = "intellij-spigradle"
}

kotlin {
    jvmToolchain(21)
}

// The preview runner is launched inside the user's plugin project JVM (whatever JDK that project uses),
// so it is compiled separately with the oldest bytecode level and talks to Bukkit only through reflection.
val previewRunner: SourceSet = sourceSets.create("previewRunner")

tasks.named<JavaCompile>(previewRunner.compileJavaTaskName) {
    options.release = 8
    options.encoding = "UTF-8"
    // JDK 21+ warns that release 8 is deprecated; the warning is expected.
    options.compilerArgs.add("-Xlint:-options")
}

val previewRunnerJar = tasks.register<Jar>("previewRunnerJar") {
    archiveFileName = "spigradle-preview-runner.jar"
    destinationDirectory = layout.buildDirectory.dir("previewRunner")
    from(previewRunner.output)
}

tasks.composedJar {
    archiveBaseName = base.archivesName
}

tasks.processResources {
    from(previewRunnerJar) {
        into("preview")
    }
}

// Mocks final classes as a Java agent, as in the preview.
val mockitoAgent: Configuration = configurations.create("mockitoAgent") {
    isTransitive = false
}

// Read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin.html
dependencies {
    // the test framework of the IDE needs JUnit 4
    testImplementation(libs.junit4)
    testImplementation(previewRunner.output)
    // The preview resolves it in the user's build, see spigradle-preview.init.gradle.
    testRuntimeOnly(libs.mockito)
    mockitoAgent(libs.mockito)

    // IntelliJ Platform Gradle Plugin Dependencies Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-dependencies-extension.html
    intellijPlatform {
        intellijIdea("2026.2.5.1")
        testFramework(TestFrameworkType.Platform)
        testFramework(TestFrameworkType.Plugin.Java)

        bundledPlugins(
            "com.intellij.java",
            "com.intellij.gradle",
            "org.jetbrains.plugins.gradle",
            "org.jetbrains.kotlin",
        )
    }
}

intellijPlatform {
    // the directory of the installed plugin and the name of the zip; the module name is too generic for them
    projectName = "intellij-spigradle"

    pluginConfiguration {
        ideaVersion {
            sinceBuild = "262"
        }
    }
}

tasks.test {
    val agent: FileCollection = mockitoAgent
    inputs.files(agent).withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-javaagent:${agent.singleFile}") })

    // Optional visual check: -Pspigradle.snapshot.assets=<extracted assets/minecraft> -Pspigradle.snapshot.view=<runner output>
    listOf("spigradle.snapshot.assets", "spigradle.snapshot.view", "spigradle.snapshot.out").forEach { key ->
        providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
    }
}
