import io.typst.spigradle.docs.CheckDocVersionsTask
import io.typst.spigradle.docs.DocVersionsTask
import io.typst.spigradle.docs.UpdateDocVersionsTask

plugins {
    java
    id("org.jetbrains.dokka")
}

dependencies {
    dokkaHtmlPlugin("org.jetbrains.dokka:versioning-plugin:2.1.0")
}

dokka {
    moduleName = project.name

    dokkaSourceSets.named("main") {
        jdkVersion = 17

        sourceLink {
            localDirectory.set(layout.projectDirectory)
            remoteUrl("https://github.com/typst-io/spigradle/tree/master")
            remoteLineSuffix.set("#L")
        }

        externalDocumentationLinks {
            register("groovy-docs") {
                url("https://docs.groovy-lang.org/latest/html/gapi/")
                packageListUrl("https://docs.groovy-lang.org/latest/html/gapi/package-list")
            }
            register("gradle-docs") {
                url("https://docs.gradle.org/current/javadoc/")
                packageListUrl("https://docs.gradle.org/current/javadoc/element-list")
            }
            register("jackson-dataformat-yaml-docs") {
                url("https://javadoc.io/doc/com.fasterxml.jackson.dataformat/jackson-dataformat-yaml/latest/")
                packageListUrl("https://javadoc.io/doc/com.fasterxml.jackson.dataformat/jackson-dataformat-yaml/latest/package-list")
            }
            register("spigot-docs") {
                url("https://hub.spigotmc.org/javadocs/spigot/")
                packageListUrl("https://hub.spigotmc.org/javadocs/spigot/element-list")
            }
        }
    }
}

val ideaExt = extensions.getByType<VersionCatalogsExtension>().named("libs").findVersion("ideaExt").get()
tasks.withType<DocVersionsTask>().configureEach {
    val rootDirectory = isolated.rootProject.projectDirectory
    docs.from(rootDirectory.file("README.md"), rootDirectory.dir("docs").asFileTree.matching { include("*.md") })
    propertiesFile = rootDirectory.file("gradle.properties")
    gradleVersion = gradle.gradleVersion
    ideaExtVersion = ideaExt.requiredVersion
    rootDir = rootDirectory
}

val updateDocVersions = tasks.register<UpdateDocVersionsTask>("updateDocVersions")
val checkDocVersions = tasks.register<CheckDocVersionsTask>("checkDocVersions") {
    mustRunAfter(updateDocVersions)
}

tasks.check {
    dependsOn(checkDocVersions)
}
