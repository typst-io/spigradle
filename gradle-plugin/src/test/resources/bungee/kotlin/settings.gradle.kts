dependencyResolutionManagement {
    repositories {
        // the catalogs published by the plugin build, see `spigradleTest` repository in build-logic
        maven(providers.gradleProperty("spigradle.test.repo").get())
        mavenCentral()
    }
    versionCatalogs {
        create("bungees") {
            from("io.typst:bungee-catalog:${providers.gradleProperty("spigradle.test.catalog.bungee").get()}")
        }
    }
}

rootProject.name = "SpigradleBungeeTest"
