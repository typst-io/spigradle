import net.fabricmc.loom.LoomGradleExtension

plugins {
    java
    id("net.fabricmc.fabric-loom") version "1.15.5"
    `maven-publish`
}

description = "A mod that lets scenarios play in the client."

version = property("scenario.version") as String

repositories {
    mavenCentral()
}

java {
    // Minecraft needs it
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

loom {
    accessWidenerPath = file("src/main/resources/scenario.accesswidener")
}

// put into the jar
val bundled = configurations.create("bundled") {
    isCanBeConsumed = false
    isTransitive = false
}

// measures how much of the client the SDK can access
val coverage = sourceSets.create("coverage")

dependencies {
    // the oldest supported version: `Compat` has what has moved since
    minecraft("com.mojang:minecraft:26.1.2")
    implementation("net.fabricmc:fabric-loader:0.20.1")
    bundled(project(":scenario-bridge"))
    compileOnly(project(":scenario-bridge"))
    testImplementation(project(":scenario-bridge"))
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    "coverageRuntimeOnly"(project(":scenario-core"))
}

tasks {
    register<JavaExec>("clientCoverage") {
        group = "verification"
        description = "Measures how much of the code of the client the functions of the SDK can access."
        // what `client.java` compiles with: without the access widener of the mod
        val minecraft = LoomGradleExtension.get(project).minecraftProvider
        val report = layout.buildDirectory.file("reports/client-coverage.tsv")
        // it reads the classes of the SDK, the mod and the libraries
        classpath(coverage.runtimeClasspath, sourceSets.main.get().output, sourceSets.main.get().compileClasspath)
        mainClass = "io.typst.scenario.coverage.ClientCoverage"
        javaLauncher = project.javaToolchains.launcherFor(java.toolchain)
        args(minecraft.minecraftClientJar.path, minecraft.minecraftExtractedServerJar!!.path, report.get().asFile.path)
    }

    processResources {
        val props = mapOf("version" to version.toString())
        inputs.properties(props)
        filesMatching("fabric.mod.json") { expand(props) }
    }

    jar {
        from(bundled.elements.map { files -> files.map { zipTree(it) } })
    }

    test {
        useJUnitPlatform()
        // see Javac of scenario-bridge
        jvmArgs("--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED")
        // the names that the skill teaches have to exist
        val names = file("../core/src/skill/names/26.1.md")
        inputs.file(names).withPathSensitivity(PathSensitivity.NONE)
        systemProperty("scenario.names", names.path)
    }
}

publishing {
    publications {
        create<MavenPublication>("scenarioFabric") {
            from(components["java"])
        }
    }
}
