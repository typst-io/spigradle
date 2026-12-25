plugins {
    java
    id("net.fabricmc.fabric-loom") version "1.15.5"
    `maven-publish`
}

description = "A mod that lets an MCP server see and control the client."

version = property("mcp.version") as String

repositories {
    mavenCentral()
}

java {
    // Minecraft needs it
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

loom {
    accessWidenerPath = file("src/main/resources/minecraft-mcp.accesswidener")
}

// put into the jar
val bundled = configurations.create("bundled") {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    // the oldest supported version: `Compat` has what has moved since
    minecraft("com.mojang:minecraft:26.1.2")
    implementation("net.fabricmc:fabric-loader:0.20.1")
    bundled(project(":mcp-bridge"))
    compileOnly(project(":mcp-bridge"))
    testImplementation(project(":mcp-bridge"))
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks {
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
    }
}
