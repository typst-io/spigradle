plugins {
    java
    alias(spigots.plugins.spigot)
    `maven-publish`
}

description = "A plugin that lets an MCP server control and inspect the server."

version = property("mcp.version") as String

repositories {
    mavenCentral()
    spigotRepos.papermc()
}

// put into the jar
val bundled = configurations.create("bundled") {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    bundled(project(":mcp-bridge"))
    compileOnly(project(":mcp-bridge"))
    // the server has them
    compileOnly(spigots.paper.api)
    compileOnly("org.apache.logging.log4j:log4j-core:2.24.1")
    testImplementation(project(":mcp-bridge"))
    testImplementation(spigots.paper.api)
    testImplementation("org.apache.logging.log4j:log4j-core:2.24.1")
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

spigot {
    description.set("Lets an AI control and inspect this server with MCP. Never use it on a public server.")
    // without it, Bukkit loads the plugin as one made for 1.12
    apiVersion.set("1.18")
}

tasks {
    jar {
        from(bundled.elements.map { files -> files.map { zipTree(it) } })
        // Paper would remap the jar on the first start
        manifest.attributes("paperweight-mappings-namespace" to "mojang")
    }

    test {
        useJUnitPlatform()
    }
}

publishing {
    publications {
        create<MavenPublication>("paperMcp") {
            from(components["java"])
        }
    }
}