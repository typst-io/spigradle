plugins {
    `java-library`
    `maven-publish`
    id("com.gradleup.shadow") version "9.6.1"
}

description = "The SDK that scenarios play Minecraft with, and the command that runs them."

version = property("scenario.version") as String

repositories {
    mavenCentral()
}

java {
    // the scenarios need it, like Minecraft 26.1
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

// generates the skill
val skill = sourceSets.create("skill")

dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation(project(":scenario-bridge"))
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val generateSkill = tasks.register<JavaExec>("generateSkill") {
    description = "Writes the skill for the AI tools, with the functions of the SDK."
    val template = file("src/skill/SKILL.md")
    val code = file("src/main/java/io/typst/scenario")
    // for the oldest supported version of Minecraft
    val names = file("src/skill/names/26.1.md")
    val output = layout.buildDirectory.file("skill/io/typst/scenario/SKILL.md")
    inputs.files(template, names).withPathSensitivity(PathSensitivity.NONE)
    inputs.dir(code).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(output)
    classpath = skill.runtimeClasspath
    mainClass = "io.typst.scenario.skill.SkillGenerator"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
    args(template.path, code.path, names.path, output.get().asFile.path)
}

// in the jar, for who installs it
sourceSets.main {
    output.dir(mapOf("builtBy" to generateSkill), layout.buildDirectory.dir("skill"))
}

tasks {
    // sdk.jar in the projects
    shadowJar {
        archiveClassifier = "all"
        manifest.attributes("Main-Class" to "io.typst.scenario.Main", "Implementation-Version" to version.toString())
    }

    assemble {
        dependsOn(shadowJar)
    }

    test {
        useJUnitPlatform()
        dependsOn(shadowJar)
        systemProperty("scenario-core.jar", shadowJar.get().archiveFile.get().asFile.path)
    }
}

publishing {
    publications {
        create<MavenPublication>("scenarioCore") {
            from(components["java"])
        }
    }
}
