plugins {
    `java-library`
}

description = "The HTTP server that the SDK talks to a game with; bundled in scenario-paper and scenario-fabric."

version = property("scenario.version") as String

java {
    // the games need it
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

dependencies {
    // the games have it
    compileOnly("com.google.code.gson:gson:2.11.0")
    testImplementation("com.google.code.gson:gson:2.11.0")
    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks {
    // see Javac
    val exportCompiler = "--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED"
    compileJava {
        options.compilerArgs.add(exportCompiler)
    }

    test {
        useJUnitPlatform()
        jvmArgs(exportCompiler)
    }
}
