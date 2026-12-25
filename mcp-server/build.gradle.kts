plugins {
    java
    application
    `maven-publish`
    id("com.gradleup.shadow") version "9.6.1"
}

description = "The MCP server that an AI tool controls a Minecraft server and a client with."

version = property("mcp.version") as String

repositories {
    mavenCentral()
}

dependencies {
    implementation("io.modelcontextprotocol.sdk:mcp:2.2.1")
    // stdout belongs to MCP
    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")
    testImplementation(project(":mcp-bridge"))
    testImplementation("com.google.code.gson:gson:2.11.0")
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass = "io.typst.minecraftmcp.server.Main"
}

tasks {
    assemble {
        dependsOn(shadowJar)
    }

    jar {
        manifest.attributes("Implementation-Version" to version.toString())
    }

    test {
        useJUnitPlatform()
        dependsOn(shadowJar)
        systemProperty("mcp-server.jar", shadowJar.get().archiveFile.get().asFile.path)
    }
}

publishing {
    publications {
        create<MavenPublication>("mcpServer") {
            from(components["java"])
        }
    }
}