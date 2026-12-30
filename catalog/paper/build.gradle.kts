import io.typst.spigradle.catalog.PaperDependencies
import io.typst.spigradle.catalog.PaperVersions
import io.typst.spigradle.catalog.PluginDependency
import io.typst.spigradle.catalog.Version

plugins {
    id("io.typst.spigradle.catalog") // build-logic/**/SpigradleCatalogPlugin.kt
    id("io.typst.spigradle.central.publish") // build-logic/central-publish
}

version = property("catalog.paper.version")!!
description = "Paper version catalog for Gradle"

spigradleCatalog {
    val spigradleVersion = Version(property("spigradle.version")!!.toString(), "spigradle")
    val paperweightVersion = Version("2.0.0-beta.19", "paperweight")
    val paperPlugins = listOf(
        PluginDependency(
            "${project.group}.spigradle.paper",
            spigradleVersion,
            "paper",
        ),
        PluginDependency(
            "${project.group}.spigradle.paper-base",
            spigradleVersion,
            "paperBase",
        ),
        PluginDependency(
            "io.papermc.paperweight.userdev",
            paperweightVersion,
            "paperweight-userdev"
        )
    )
    val paperPluginLibs = paperPlugins.map {
        it.toLibrary()
    }
    versions.set(PaperVersions.entries.map { it.version } + spigradleVersion + paperweightVersion)
    libraries.set(
        PaperDependencies.entries.map { it.dependency }
                + paperPluginLibs
    )
    plugins.set(paperPlugins)
}