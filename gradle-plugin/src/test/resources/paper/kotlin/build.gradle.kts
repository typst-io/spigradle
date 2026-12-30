plugins {
    kotlin("jvm") version "2.2.0"
    alias(papers.plugins.paper)
}

repositories {
    mavenCentral()
    paperRepos {
        papermc()
    }
}

dependencies {
    compileOnly(papers.paper.api)
}

kotlin {
    // paper-api needs it
    jvmToolchain(21)
}

tasks {
    build.get().doLast {
        val pluginFile = File(sourceSets["main"].output.resourcesDir, "plugin.yml")
        if (pluginFile.isFile) {
            println(pluginFile.absolutePath)
            println(pluginFile.bufferedReader().readText())
        } else {
            throw GradleException("Error!")
        }
    }
}