/*
 * Copyright (c) 2026 Spigradle contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.typst.spigradle.intellij.wizard

import com.intellij.ide.wizard.GitNewProjectWizardStep
import com.intellij.ide.wizard.NewProjectWizardBaseData
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.observable.properties.GraphProperty
import com.intellij.openapi.observable.properties.ObservableProperty
import com.intellij.openapi.observable.util.equalsTo
import com.intellij.openapi.observable.util.not
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.Disposer
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.COLUMNS_LARGE
import com.intellij.ui.dsl.builder.COLUMNS_MEDIUM
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.layout.ValidationInfoBuilder
import io.typst.spigradle.intellij.SpigradleBundle.message
import io.typst.spigradle.intellij.versions.Fallbacks
import io.typst.spigradle.intellij.versions.MavenCoordinate
import io.typst.spigradle.intellij.versions.MinecraftVersionComparator
import io.typst.spigradle.intellij.versions.SpigradleVersionService
import io.typst.spigradle.intellij.versions.VersionParsers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.frameworkSupport.GradleDsl
import org.jetbrains.plugins.gradle.service.project.wizard.GradleNewProjectWizardStep
import javax.swing.JLabel

/**
 * The Spigradle settings page: platform and its version, Spigradle version, language, plugin description, typst-io
 * libraries, debug server and sample code, on top of the standard Gradle settings (JDK, distribution, coordinates).
 */
class SpigradleStep(gitStep: GitNewProjectWizardStep) :
    GradleNewProjectWizardStep<GitNewProjectWizardStep>(gitStep),
    NewProjectWizardBaseData by gitStep {

    private val versions = SpigradleVersionService.getInstance()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val uiContext = Dispatchers.EDT + ModalityState.any().asContextElement()

    val platformProperty: GraphProperty<Platform> = propertyGraph.property(Platform.PAPER)
    val languageProperty: GraphProperty<Language> = propertyGraph.property(Language.JAVA)
    private val platformVersionProperty = propertyGraph.property("")
    private val spigradleVersionProperty = propertyGraph.property("")
    private val showPreReleasesProperty = propertyGraph.property(false)
    private val javaVersionProperty = propertyGraph.property(21)
    private val versionStatusProperty = propertyGraph.property("")
    private val loadingProperty = propertyGraph.property(false)

    private val mainClassProperty = propertyGraph.lazyProperty { suggestMainClass() }
    private val descriptionProperty = propertyGraph.property("")
    private val authorsProperty = propertyGraph.property(System.getProperty("user.name").orEmpty())
    private val websiteProperty = propertyGraph.property("")
    private val dependProperty = propertyGraph.property("")
    private val softDependProperty = propertyGraph.property("")
    private val apiVersionProperty = propertyGraph.lazyProperty { suggestApiVersion() }

    private val libraryProperties = TypstLibrary.entries.associateWith { propertyGraph.property(false) }
    private val libraryAvailableProperties = TypstLibrary.entries.associateWith { propertyGraph.property(true) }

    private val debugServerProperty = propertyGraph.property(true)
    private val eulaProperty = propertyGraph.property(false)
    private val sampleCodeProperty = propertyGraph.property(true)

    private val platformVersionsModel = CollectionComboBoxModel<String>()
    private val spigradleVersionsModel = CollectionComboBoxModel<String>()
    private var allPlatformVersions: List<String> = emptyList()
    private var platformLoad: Job? = null
    private var detailLoad: Job? = null

    private val isPaper: ObservableProperty<Boolean> = platformProperty.equalsTo(Platform.PAPER)
    private val isNukkit: ObservableProperty<Boolean> = platformProperty.equalsTo(Platform.NUKKIT)

    init {
        gradleDsl = GradleDsl.KOTLIN
        Disposer.register(context.disposable) { scope.cancel() }

        propertyGraph.dependsOn(mainClassProperty, groupIdProperty, true) { suggestMainClass() }
        propertyGraph.dependsOn(mainClassProperty, artifactIdProperty, true) { suggestMainClass() }
        propertyGraph.dependsOn(apiVersionProperty, platformVersionProperty, true) { suggestApiVersion() }
        propertyGraph.dependsOn(apiVersionProperty, platformProperty, true) { suggestApiVersion() }

        platformProperty.afterChange { loadPlatformVersions() }
        platformVersionProperty.afterChange { loadVersionDetails() }
        showPreReleasesProperty.afterChange { applyPlatformVersions() }
        languageProperty.afterChange { updateLibraryAvailability() }
        javaVersionProperty.afterChange { updateLibraryAvailability() }

        loadSpigradleVersions()
        loadPlatformVersions()
        prefetch()
    }

    // ---------------------------------------------------------------- UI

    override fun setupSettingsUI(builder: Panel) {
        with(builder) {
            row(message("wizard.platform")) {
                segmentedButton(Platform.entries) { text = it.displayName }.bind(platformProperty)
            }
            row(message("wizard.platform.version")) {
                comboBox(platformVersionsModel)
                    .columns(COLUMNS_MEDIUM)
                    .applyToComponent { addItemListener { platformVersionProperty.set(selectedItem as? String ?: "") } }
                    .validationOnApply { validateNotBlank(it.selectedItem as? String, message("wizard.platform.version.empty")) }
                checkBox(message("wizard.platform.prereleases"))
                    .bindSelected(showPreReleasesProperty)
                    .visibleIf(isPaper)
                cell(JLabel(AnimatedIcon.Default.INSTANCE)).visibleIf(loadingProperty)
                link(message("wizard.refresh")) { refresh() }
            }
            row("") {
                comment("").applyToComponent { versionStatusProperty.afterChange { text = it } }
            }
            row(message("wizard.spigradle.version")) {
                comboBox(spigradleVersionsModel)
                    .columns(COLUMNS_MEDIUM)
                    .applyToComponent { addItemListener { spigradleVersionProperty.set(selectedItem as? String ?: "") } }
                    .validationOnApply { validateNotBlank(it.selectedItem as? String, message("wizard.spigradle.version.empty")) }
            }
            row(message("wizard.language")) {
                segmentedButton(Language.entries) { text = it.displayName }.bind(languageProperty)
            }
        }

        setupJavaSdkUI(builder)

        // The New Project dialog takes this page's preferred height as its minimum height, so the page is kept
        // short: optional plugin.yml fields start collapsed and requirements are tooltips, not comment lines.
        with(builder) {
            row(message("wizard.main.class")) {
                textField()
                    .bindText(mainClassProperty)
                    .columns(COLUMNS_LARGE)
                    .validationOnInput { validateMainClass(it.text) }
                    .validationOnApply { validateMainClass(it.text) }
            }

            TypstLibrary.entries.chunked(2).forEachIndexed { index, libraries ->
                row(if (index == 0) message("wizard.libraries") else "") {
                    for (library in libraries) {
                        checkBox(library.displayName)
                            .bindSelected(libraryProperties.getValue(library))
                            .enabledIf(libraryAvailableProperties.getValue(library))
                            .widthGroup(LIBRARY_COLUMN)
                            .applyToComponent { toolTipText = libraryComment(library) }
                    }
                    if (index == 0) contextHelp(message("wizard.libraries.help"))
                }.visibleIf(isPaper)
            }

            row(message("wizard.debug")) {
                checkBox(message("wizard.debug.enable"))
                    .bindSelected(debugServerProperty)
                    .applyToComponent { toolTipText = message("wizard.debug.enable.comment") }
                checkBox(message("wizard.debug.eula"))
                    .bindSelected(eulaProperty)
                    .enabledIf(debugServerProperty)
                browserLink(message("wizard.debug.eula.link"), "https://aka.ms/MinecraftEULA")
            }.visibleIf(isPaper)

            row {
                checkBox(message("wizard.sample.code")).bindSelected(sampleCodeProperty)
                contextHelp(message("wizard.sample.code.comment"))
            }

            collapsibleGroup(message("wizard.description.group")) {
                row(message("wizard.description")) {
                    textField().bindText(descriptionProperty).align(AlignX.FILL)
                }
                row(message("wizard.authors")) {
                    textField().bindText(authorsProperty).align(AlignX.FILL).comment(message("wizard.list.comment"))
                }
                row(message("wizard.website")) {
                    textField().bindText(websiteProperty).align(AlignX.FILL)
                }.visibleIf(platformProperty.equalsTo(Platform.BUNGEECORD).not())
                row(message("wizard.depend")) {
                    textField().bindText(dependProperty).align(AlignX.FILL).comment(message("wizard.list.comment"))
                }
                row(message("wizard.softdepend")) {
                    textField().bindText(softDependProperty).align(AlignX.FILL)
                }
                row(message("wizard.api.version")) {
                    textField().bindText(apiVersionProperty).columns(COLUMNS_MEDIUM)
                        .comment(message("wizard.api.version.comment"))
                }.visibleIf(isPaper)
                row(message("wizard.nukkit.api")) {
                    textField().bindText(apiVersionProperty).columns(COLUMNS_MEDIUM)
                }.visibleIf(isNukkit)
            }
        }
    }

    override fun setupAdvancedSettingsUI(builder: Panel) {
        setupGradleDistributionUI(builder)
        setupGroupIdUI(builder)
        setupArtifactIdUI(builder)
        setupVersionUI(builder)
    }

    private fun libraryComment(library: TypstLibrary): String = when {
        library.kotlinOnly -> message("wizard.library.kotlin.only", library.minJava)
        else -> message("wizard.library.min.java", library.minJava)
    }

    private fun ValidationInfoBuilder.validateNotBlank(value: String?, error: String): ValidationInfo? =
        if (value.isNullOrBlank()) error(error) else null

    private fun ValidationInfoBuilder.validateMainClass(value: String): ValidationInfo? {
        val parts = value.split('.')
        val valid = value.isNotBlank() && parts.all { part ->
            part.isNotEmpty() && Character.isJavaIdentifierStart(part[0]) && part.all(Character::isJavaIdentifierPart)
        }
        return if (valid) null else error(message("wizard.main.class.invalid"))
    }

    // ---------------------------------------------------------------- Gradle version

    override fun validateGradleVersion(gradleVersion: GradleVersion): Boolean = gradleVersion.baseVersion >= MIN_GRADLE

    override fun validateGradleVersion(
        builder: ValidationInfoBuilder,
        gradleVersion: GradleVersion,
        withDialog: Boolean,
    ): ValidationInfo? = if (gradleVersion.baseVersion < MIN_GRADLE) {
        builder.error(message("wizard.gradle.too.old", MIN_GRADLE.version))
    } else null

    // ---------------------------------------------------------------- loading

    /** Asks the repositories again, and keeps what is selected if it's still there. */
    private fun refresh() {
        versions.invalidate()
        loadPlatformVersions(platformVersionsModel.selected)
        loadSpigradleVersions()
    }

    private fun loadSpigradleVersions() {
        scope.launch {
            val list = versions.spigradleVersions()
            withContext(uiContext) {
                val selected = spigradleVersionsModel.selected?.takeIf { it in list } ?: versions.defaultSpigradleVersion(list)
                replaceItems(spigradleVersionsModel, list, selected)
                spigradleVersionProperty.set(spigradleVersionsModel.selected.orEmpty())
            }
        }
    }

    private fun loadPlatformVersions(preferred: String? = null) {
        platformLoad?.cancel()
        val platform = platformProperty.get()
        // The previous platform's versions mean nothing for this one.
        allPlatformVersions = emptyList()
        replaceItems(platformVersionsModel, emptyList(), null)
        platformVersionProperty.set("")
        loadingProperty.set(true)
        platformLoad = scope.launch {
            val list = versions.platformVersions(platform)
            withContext(uiContext) {
                if (platformProperty.get() != platform) return@withContext
                allPlatformVersions = list
                applyPlatformVersions(preferred)
                loadingProperty.set(false)
            }
        }
    }

    private fun applyPlatformVersions(preferred: String? = platformVersionsModel.selected) {
        val platform = platformProperty.get()
        val visible = if (platform == Platform.PAPER && !showPreReleasesProperty.get()) {
            allPlatformVersions.filterNot(VersionParsers::isMinecraftPreRelease)
        } else allPlatformVersions
        val selected = preferred?.takeIf { it in visible } ?: versions.defaultPlatformVersion(platform, visible)
        replaceItems(platformVersionsModel, visible, selected)
        platformVersionProperty.set(selected.orEmpty())
    }

    /** Java requirement and resolved dependency of the picked version, shown under the version box. */
    private fun loadVersionDetails() {
        detailLoad?.cancel()
        val platform = platformProperty.get()
        val version = platformVersionProperty.get()
        if (version.isBlank()) {
            versionStatusProperty.set("")
            return
        }
        detailLoad = scope.launch {
            val status = when (platform) {
                Platform.PAPER -> {
                    val java = versions.paperJavaVersion(version)
                    val api = versions.paperApi(version)
                    withContext(uiContext) { javaVersionProperty.set(java) }
                    message("wizard.version.status.paper", java, api.notation)
                }

                Platform.BUNGEECORD -> {
                    withContext(uiContext) { javaVersionProperty.set(BUNGEE_JAVA) }
                    message("wizard.version.status.other", BUNGEE_JAVA, "net.md-5:bungeecord-api:$version")
                }

                Platform.NUKKIT -> {
                    withContext(uiContext) { javaVersionProperty.set(NUKKIT_JAVA) }
                    message("wizard.version.status.other", NUKKIT_JAVA, "cn.nukkit:nukkit:$version")
                }
            }
            withContext(uiContext) {
                if (platformVersionProperty.get() == version) versionStatusProperty.set(status)
            }
        }
    }

    /** Warms the caches so creating the project does not wait for the network. */
    private fun prefetch() {
        scope.launch {
            listOf(
                async { versions.commonCatalogVersion() },
                async { Platform.entries.forEach { versions.catalogVersion(it) } },
                async { versions.kotlinVersion() },
                async { versions.kotlinxSerializationVersion() },
                async { versions.gradlePluginVersion(IDEA_EXT_ID, Fallbacks.IDEA_EXT) },
                async { versions.gradlePluginVersion(FOOJAY_ID, Fallbacks.FOOJAY) },
                async { versions.gradlePluginVersion(SHADOW_ID, Fallbacks.SHADOW) },
                async { TypstLibrary.entries.forEach { versions.latestFromCentral("io.typst", it.probeArtifact) } },
            ).awaitAll()
        }
    }

    private fun updateLibraryAvailability() {
        val java = javaVersionProperty.get()
        val kotlin = languageProperty.get() == Language.KOTLIN
        for (library in TypstLibrary.entries) {
            val available = java >= library.minJava && (!library.kotlinOnly || kotlin)
            libraryAvailableProperties.getValue(library).set(available)
            if (!available) libraryProperties.getValue(library).set(false)
        }
    }

    private fun <T> replaceItems(model: CollectionComboBoxModel<T>, items: List<T>, selected: T?) {
        model.replaceAll(items)
        model.selectedItem = selected
        model.update()
    }

    // ---------------------------------------------------------------- suggestions

    private fun suggestMainClass(): String {
        val group = groupId.trim().trim('.')
        val segment = artifactId.lowercase().replace(Regex("[^a-z0-9_]"), "").let {
            if (it.isEmpty() || !it[0].isLetter()) "plugin$it" else it
        }
        val simpleName = SpigradleProjectTemplate.toCamel(artifactId).let {
            if (it.isEmpty() || !it[0].isLetter()) "Plugin$it" else it
        }
        val packageName = listOf(group, segment).filter { it.isNotEmpty() }.joinToString(".")
        return if (packageName.isEmpty()) simpleName else "$packageName.$simpleName"
    }

    private fun suggestApiVersion(): String = suggestApiVersion(platformProperty.get(), platformVersionProperty.get())

    // ---------------------------------------------------------------- model

    /** Collects the answers, resolving any version that is still loading. */
    fun createModel(): SpigradleProjectModel = awaitBlocking { resolveModel() }

    private suspend fun resolveModel(): SpigradleProjectModel {
        val platform = platformProperty.get()
        val pickedVersion = platformVersionProperty.get()
        // Create can be pressed before the version list has loaded: take the default the list would have selected.
        val platformVersion = pickedVersion.ifBlank {
            versions.defaultPlatformVersion(platform, versions.platformVersions(platform)).orEmpty()
        }
        val apiVersion = if (pickedVersion.isBlank()) suggestApiVersion(platform, platformVersion) else apiVersionProperty.get().trim()
        val language = languageProperty.get()
        val selectedLibraries = TypstLibrary.entries.filter { platform == Platform.PAPER && libraryProperties.getValue(it).get() }
        val paperApi: MavenCoordinate? = if (platform == Platform.PAPER) versions.paperApi(platformVersion) else null
        val javaVersion = when (platform) {
            Platform.PAPER -> versions.paperJavaVersion(platformVersion)
            Platform.BUNGEECORD -> BUNGEE_JAVA
            Platform.NUKKIT -> NUKKIT_JAVA
        }
        val libraries = selectedLibraries.associateWith { library ->
            versions.latestFromCentral("io.typst", library.probeArtifact) ?: Fallbacks.typstLibraries.getValue(library.versionKey)
        }
        val extraRepositories = buildList {
            if (platform == Platform.BUNGEECORD && platformVersion.endsWith("-SNAPSHOT")) {
                add(SpigradleVersionService.BUNGEE_SNAPSHOT_REPOSITORY)
            }
        }
        return SpigradleProjectModel(
            projectName = name,
            groupId = groupId,
            artifactId = artifactId,
            version = version,
            platform = platform,
            platformVersion = platformVersion,
            paperApi = paperApi,
            javaVersion = javaVersion,
            spigradleVersion = spigradleVersionProperty.get().ifBlank {
                versions.defaultSpigradleVersion(versions.spigradleVersions()) ?: Fallbacks.SPIGRADLE
            },
            catalogVersion = versions.catalogVersion(platform),
            commonCatalogVersion = versions.commonCatalogVersion(),
            language = language,
            kotlinVersion = versions.kotlinVersion(),
            mainClass = mainClassProperty.get().trim(),
            description = descriptionProperty.get().trim(),
            authors = splitList(authorsProperty.get()),
            website = websiteProperty.get().trim(),
            depend = splitList(dependProperty.get()),
            softDepend = splitList(softDependProperty.get()),
            apiVersion = apiVersion,
            libraries = libraries,
            kotlinxSerializationVersion = versions.kotlinxSerializationVersion(),
            debugServer = platform == Platform.PAPER && debugServerProperty.get(),
            acceptEula = eulaProperty.get(),
            sampleCode = sampleCodeProperty.get(),
            ideaExtVersion = versions.gradlePluginVersion(IDEA_EXT_ID, Fallbacks.IDEA_EXT),
            foojayVersion = versions.gradlePluginVersion(FOOJAY_ID, Fallbacks.FOOJAY),
            shadowVersion = versions.gradlePluginVersion(SHADOW_ID, Fallbacks.SHADOW),
            extraRepositories = extraRepositories,
        )
    }

    private fun splitList(value: String): List<String> =
        value.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }

    private fun <T> awaitBlocking(action: suspend CoroutineScope.() -> T): T =
        if (ApplicationManager.getApplication().isDispatchThread) {
            runWithModalProgressBlocking(ModalTaskOwner.guess(), message("wizard.resolving.versions")) { action() }
        } else {
            runBlockingMaybeCancellable(action)
        }

    companion object {
        private val MIN_GRADLE: GradleVersion = GradleVersion.version("9.0")
        private const val LIBRARY_COLUMN = "spigradle.libraries"
        private const val BUNGEE_JAVA = 17
        private const val NUKKIT_JAVA = 17
        const val IDEA_EXT_ID = "org.jetbrains.gradle.plugin.idea-ext"
        const val FOOJAY_ID = "org.gradle.toolchains.foojay-resolver-convention"
        const val SHADOW_ID = "com.gradleup.shadow"

        internal fun suggestApiVersion(platform: Platform, version: String): String {
            // Paper can't read the api-version of a pre-release, e.g. 26.4-rc-2.
            val release = version.substringBefore('-')
            return when (platform) {
                Platform.PAPER -> when {
                    release.isBlank() -> ""
                    // Since 26.1 the api-version is the full game version.
                    MinecraftVersionComparator.compare(release, "26") >= 0 -> release
                    else -> release.split('.').take(2).joinToString(".")
                }

                Platform.NUKKIT -> if (version.startsWith("2.")) "2.0.0" else "1.0.0"
                Platform.BUNGEECORD -> ""
            }
        }
    }
}
