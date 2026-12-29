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

/**
 * Renders the files of a new Spigradle project. Kept independent from the wizard UI so it can be unit tested.
 */
object SpigradleProjectTemplate {

    /** Relative path to file content. */
    fun render(model: SpigradleProjectModel): Map<String, String> {
        val files = linkedMapOf<String, String>()
        files["settings.gradle.kts"] = settingsScript(model)
        files["build.gradle.kts"] = buildScript(model)
        files["gradle.properties"] = gradleProperties(model)
        files[".gitignore"] = GITIGNORE
        files[mainClassPath(model)] = mainClass(model)
        if (model.sampleCode && model.platform == Platform.PAPER) {
            if (TypstLibrary.COMMAND in model.libraries) {
                files[sourcePath(model, commandsClassName(model))] = commandsClass(model)
            }
            if (TypstLibrary.VIEW in model.libraries) {
                files[sourcePath(model, "MenuView")] = menuView(model)
            }
        }
        return files
    }

    fun mainClassPath(model: SpigradleProjectModel): String = sourcePath(model, model.mainClassSimpleName)

    private fun sourcePath(model: SpigradleProjectModel, simpleName: String): String {
        val packagePath = model.packageName.replace('.', '/')
        val dir = "src/main/${model.language.sourceDir}" + if (packagePath.isEmpty()) "" else "/$packagePath"
        return "$dir/$simpleName.${model.language.extension}"
    }

    // ---------------------------------------------------------------- Gradle scripts

    fun settingsScript(model: SpigradleProjectModel): String = buildString {
        appendLine("plugins {")
        appendLine("    id(\"org.gradle.toolchains.foojay-resolver-convention\") version \"${model.foojayVersion}\"")
        appendLine("}")
        appendLine()
        appendLine("rootProject.name = \"${kt(model.artifactId)}\"")
        appendLine()
        appendLine("dependencyResolutionManagement {")
        appendLine("    repositories {")
        appendLine("        mavenCentral()")
        appendLine("    }")
        appendLine("    versionCatalogs {")
        appendLine("        create(\"${model.platform.catalogName}\") {")
        appendLine("            from(\"io.typst:${model.platform.catalogArtifact}:${model.catalogVersion}\")")
        appendLine("            version(\"spigradle\", \"${model.spigradleVersion}\")")
        platformApiCatalogVersion(model)?.let {
            appendLine("            version(\"${model.platform.apiVersionKey}\", \"$it\")")
        }
        appendLine("        }")
        appendLine("        create(\"commons\") {")
        appendLine("            from(\"io.typst:common-catalog:${model.commonCatalogVersion}\")")
        for ((key, value) in commonCatalogOverrides(model)) {
            appendLine("            version(\"$key\", \"$value\")")
        }
        appendLine("        }")
        appendLine("    }")
        appendLine("}")
    }

    /** The platform API version written into the catalog, or null when the dependency is declared directly. */
    private fun platformApiCatalogVersion(model: SpigradleProjectModel): String? = when (model.platform) {
        Platform.PAPER -> model.paperApi?.takeIf { usesPaperCatalogAlias(model) }?.version
        Platform.BUNGEECORD, Platform.NUKKIT -> model.platformVersion
    }

    private fun usesPaperCatalogAlias(model: SpigradleProjectModel): Boolean =
        model.paperApi?.group == "io.papermc.paper" && model.paperApi.artifact == "paper-api"

    private fun commonCatalogOverrides(model: SpigradleProjectModel): List<Pair<String, String>> {
        val overrides = mutableListOf<Pair<String, String>>()
        if (model.platform == Platform.PAPER && model.debugServer) {
            overrides += "ideaExt" to model.ideaExtVersion
        }
        if (model.shadeKotlin) {
            overrides += "shadowJar" to model.shadowVersion
        }
        if (model.language == Language.KOTLIN) {
            for ((library, version) in model.libraries) {
                when (library) {
                    TypstLibrary.COMMAND -> overrides += "typst-command" to version
                    TypstLibrary.VIEW -> overrides += "typst-view" to version
                    TypstLibrary.INVENTORY -> overrides += "typst-inventory" to version
                    TypstLibrary.SERIALIZATION -> {
                        overrides += "typst-bukkitKotlinSerialization" to version
                        overrides += "kotlinxSerialization" to model.kotlinxSerializationVersion
                    }
                }
            }
        }
        return overrides
    }

    fun buildScript(model: SpigradleProjectModel): String = buildString {
        val kotlin = model.language == Language.KOTLIN
        val catalog = model.platform.catalogName

        appendLine("plugins {")
        if (kotlin) {
            appendLine("    kotlin(\"jvm\") version \"${model.kotlinVersion}\"")
            if (TypstLibrary.SERIALIZATION in model.libraries) {
                appendLine("    kotlin(\"plugin.serialization\") version \"${model.kotlinVersion}\"")
            }
        } else {
            appendLine("    java")
        }
        appendLine("    alias($catalog.plugins.${model.platform.pluginAlias})")
        if (model.platform == Platform.PAPER && model.debugServer) {
            appendLine("    alias(commons.plugins.ideaExt) // lets Spigradle generate the Run/Debug configurations")
        }
        if (model.shadeKotlin) {
            appendLine("    alias(commons.plugins.shadowJar)")
        }
        appendLine("}")
        appendLine()
        appendLine("group = \"${kt(model.groupId)}\"")
        appendLine("version = \"${kt(model.version)}\"")
        appendLine()

        appendLine("repositories {")
        appendLine("    mavenCentral()")
        when (model.platform) {
            Platform.PAPER -> {
                appendLine("    spigotRepos {")
                appendLine("        papermc()")
                appendLine("    }")
            }

            // bungeecord-protocol depends on Mojang's brigadier, which is only published there.
            Platform.BUNGEECORD -> appendLine("    maven(\"https://libraries.minecraft.net\") // com.mojang:brigadier")
            Platform.NUKKIT -> {
                appendLine("    nukkitRepos {")
                appendLine("        nukkitX()")
                appendLine("    }")
            }
        }
        for (repository in model.extraRepositories) {
            appendLine("    maven(\"${kt(repository)}\")")
        }
        appendLine("}")
        appendLine()

        appendLine("dependencies {")
        when (model.platform) {
            Platform.PAPER -> {
                val api = model.paperApi
                if (api == null || usesPaperCatalogAlias(model)) {
                    appendLine("    compileOnly($catalog.paper.api)")
                } else {
                    appendLine("    compileOnly(\"${api.notation}\")")
                }
                if (kotlin) {
                    appendLine("    // Paper downloads plugin.yml 'libraries' at startup, so the Kotlin runtime is not shaded.")
                    appendLine("    compileOnlySpigot(\"org.jetbrains.kotlin:kotlin-stdlib:${model.kotlinVersion}\")")
                }
                for ((library, version) in model.libraries.toSortedMap()) {
                    if (kotlin) {
                        for (alias in kotlinLibraryAliases(library)) {
                            appendLine("    compileOnlySpigot($alias)")
                        }
                    } else if (!library.kotlinOnly) {
                        for (artifact in library.artifacts(model.language)) {
                            appendLine("    compileOnlySpigot(\"io.typst:$artifact:$version\")")
                        }
                    }
                }
            }

            Platform.BUNGEECORD -> appendLine("    compileOnly($catalog.bungeecord.api)")
            Platform.NUKKIT -> appendLine("    compileOnly($catalog.nukkit)")
        }
        if (model.hasTests) {
            appendLine()
            appendLine("    testImplementation(platform(commons.junit.bom))")
            if (kotlin) {
                appendLine("    testImplementation(kotlin(\"test\"))")
            } else {
                appendLine("    testImplementation(commons.junit.jupiter)")
            }
            appendLine("    testRuntimeOnly(commons.junit.platform.launcher)")
        }
        appendLine("}")
        appendLine()

        if (kotlin) {
            appendLine("kotlin {")
            appendLine("    jvmToolchain(${model.javaVersion})")
            appendLine("}")
        } else {
            appendLine("java {")
            appendLine("    toolchain.languageVersion = JavaLanguageVersion.of(${model.javaVersion})")
            appendLine("}")
            appendLine()
            appendLine("tasks.withType<JavaCompile>().configureEach {")
            appendLine("    options.encoding = \"UTF-8\"")
            appendLine("}")
        }
        appendLine()
        if (model.hasTests) {
            appendLine("tasks.test {")
            appendLine("    useJUnitPlatform()")
            appendLine("}")
            appendLine()
        }

        append(descriptionBlock(model))

        if (model.platform == Platform.PAPER && model.debugServer) {
            appendLine()
            appendLine("debugSpigot { // configures the debug${toCamel(model.artifactId)} task and Run/Debug configurations")
            appendLine("    version = \"${kt(model.platformVersion)}\"")
            appendLine("    eula = ${model.acceptEula} // https://aka.ms/MinecraftEULA")
            appendLine("}")
        }

        if (model.shadeKotlin) {
            appendLine()
            appendLine("// ${model.platform.displayName} cannot download libraries, so the Kotlin runtime is shaded and relocated.")
            appendLine("tasks.shadowJar {")
            appendLine("    archiveClassifier = \"\"")
            appendLine("    relocate(\"kotlin\", \"${model.packageName.ifEmpty { model.artifactId }}.libs.kotlin\")")
            appendLine("}")
            appendLine()
            appendLine("tasks.jar {")
            appendLine("    archiveClassifier = \"plain\"")
            appendLine("}")
        }
    }

    private fun kotlinLibraryAliases(library: TypstLibrary): List<String> = when (library) {
        TypstLibrary.COMMAND -> listOf("commons.typst.command.bukkit", "commons.typst.command.kotlin")
        TypstLibrary.VIEW -> listOf("commons.typst.view.bukkitKotlin")
        TypstLibrary.INVENTORY -> listOf("commons.typst.inventory.bukkitKotlin")
        TypstLibrary.SERIALIZATION -> listOf("commons.typst.bukkitKotlinSerialization", "commons.kotlinx.serialization.json")
    }

    private fun descriptionBlock(model: SpigradleProjectModel): String = buildString {
        val extension = when (model.platform) {
            Platform.PAPER -> "spigot"
            Platform.BUNGEECORD -> "bungee"
            Platform.NUKKIT -> "nukkit"
        }
        appendLine("$extension { // generates ${model.platform.descriptionFile}; 'main' is detected automatically")
        when (model.platform) {
            Platform.PAPER -> if (model.apiVersion.isNotBlank()) appendLine("    apiVersion = \"${kt(model.apiVersion)}\"")
            Platform.NUKKIT -> if (model.apiVersion.isNotBlank()) appendLine("    api = listOf(\"${kt(model.apiVersion)}\")")
            Platform.BUNGEECORD -> Unit
        }
        if (model.description.isNotBlank()) appendLine("    description = \"${kt(model.description)}\"")
        if (model.authors.isNotEmpty()) {
            if (model.platform == Platform.BUNGEECORD) {
                appendLine("    author = \"${kt(model.authors.joinToString(", "))}\"")
            } else {
                appendLine("    authors = ${stringList(model.authors)}")
            }
        }
        if (model.website.isNotBlank() && model.platform != Platform.BUNGEECORD) {
            appendLine("    website = \"${kt(model.website)}\"")
        }
        if (model.depend.isNotEmpty()) appendLine("    depend = ${stringList(model.depend)}")
        if (model.softDepend.isNotEmpty()) appendLine("    softDepend = ${stringList(model.softDepend)}")
        if (model.sampleCode && model.platform == Platform.PAPER && TypstLibrary.COMMAND in model.libraries) {
            appendLine("    commands {")
            appendLine("        create(\"${model.commandName}\") {")
            appendLine("            description = \"${kt(model.projectName)} commands\"")
            appendLine("            usage = \"/${model.commandName} hello <name>\"")
            appendLine("        }")
            appendLine("    }")
        }
        appendLine("}")
    }

    private fun gradleProperties(model: SpigradleProjectModel): String = buildString {
        appendLine("org.gradle.caching=true")
        if (model.language == Language.KOTLIN) {
            appendLine("kotlin.code.style=official")
        }
    }

    // ---------------------------------------------------------------- sources

    private fun mainClass(model: SpigradleProjectModel): String =
        if (model.language == Language.KOTLIN) kotlinMain(model) else javaMain(model)

    private fun packageLine(model: SpigradleProjectModel, kotlin: Boolean): String =
        if (model.packageName.isEmpty()) "" else "package ${model.packageName}${if (kotlin) "" else ";"}\n\n"

    private fun javaMain(model: SpigradleProjectModel): String = buildString {
        val name = model.mainClassSimpleName
        val view = model.platform == Platform.PAPER && TypstLibrary.VIEW in model.libraries
        val command = model.sampleCode && model.platform == Platform.PAPER && TypstLibrary.COMMAND in model.libraries
        append(packageLine(model, kotlin = false))
        val imports = sortedSetOf<String>()
        when (model.platform) {
            Platform.PAPER -> imports += "org.bukkit.plugin.java.JavaPlugin"
            Platform.BUNGEECORD -> imports += "net.md_5.bungee.api.plugin.Plugin"
            Platform.NUKKIT -> imports += "cn.nukkit.plugin.PluginBase"
        }
        if (view) imports += "io.typst.view.bukkit.BukkitView"
        if (command) {
            imports += "io.typst.command.bukkit.BukkitCommands"
            imports += "org.bukkit.command.CommandSender"
            if (TypstLibrary.VIEW in model.libraries) imports += "org.bukkit.entity.Player"
        }
        imports.forEach { appendLine("import $it;") }
        appendLine()
        val superClass = when (model.platform) {
            Platform.PAPER -> "JavaPlugin"
            Platform.BUNGEECORD -> "Plugin"
            Platform.NUKKIT -> "PluginBase"
        }
        appendLine("public final class $name extends $superClass {")
        appendLine("    @Override")
        appendLine("    public void onEnable() {")
        if (view) appendLine("        BukkitView.register(this);")
        if (command) {
            appendLine("        BukkitCommands.register(\"${model.commandName}\", ${commandsClassName(model)}.NODE, this::execute, this);")
        }
        appendLine("        getLogger().info(\"${kt(model.projectName)} enabled\");")
        appendLine("    }")
        appendLine()
        appendLine("    @Override")
        appendLine("    public void onDisable() {")
        appendLine("    }")
        if (command) {
            val commands = commandsClassName(model)
            appendLine()
            appendLine("    private void execute(CommandSender sender, $commands command) {")
            appendLine("        if (command instanceof $commands.Hello) {")
            appendLine("            sender.sendMessage(\"Hello, \" + (($commands.Hello) command).getName() + \"!\");")
            if (TypstLibrary.VIEW in model.libraries) {
                appendLine("        } else if (command instanceof $commands.Menu && sender instanceof Player) {")
                appendLine("            MenuView.open((Player) sender, this);")
            }
            appendLine("        }")
            appendLine("    }")
        }
        appendLine("}")
    }

    private fun kotlinMain(model: SpigradleProjectModel): String = buildString {
        val name = model.mainClassSimpleName
        val view = model.platform == Platform.PAPER && TypstLibrary.VIEW in model.libraries
        val command = model.sampleCode && model.platform == Platform.PAPER && TypstLibrary.COMMAND in model.libraries
        append(packageLine(model, kotlin = true))
        val imports = sortedSetOf<String>()
        when (model.platform) {
            Platform.PAPER -> imports += "org.bukkit.plugin.java.JavaPlugin"
            Platform.BUNGEECORD -> imports += "net.md_5.bungee.api.plugin.Plugin"
            Platform.NUKKIT -> imports += "cn.nukkit.plugin.PluginBase"
        }
        if (view) imports += "io.typst.view.bukkit.BukkitView"
        if (command) {
            imports += "io.typst.command.bukkit.BukkitCommands"
            imports += "org.bukkit.command.CommandSender"
            imports += "java.util.function.BiConsumer"
            if (TypstLibrary.VIEW in model.libraries) imports += "org.bukkit.entity.Player"
        }
        imports.forEach { appendLine("import $it") }
        appendLine()
        val superClass = when (model.platform) {
            Platform.PAPER -> "JavaPlugin()"
            Platform.BUNGEECORD -> "Plugin()"
            Platform.NUKKIT -> "PluginBase()"
        }
        appendLine("class $name : $superClass {")
        appendLine("    override fun onEnable() {")
        if (view) appendLine("        BukkitView.register(this)")
        if (command) {
            appendLine("        BukkitCommands.register(\"${model.commandName}\", ${commandsClassName(model)}.node, BiConsumer(::execute), this)")
        }
        appendLine("        logger.info(\"${kt(model.projectName)} enabled\")")
        appendLine("    }")
        appendLine()
        appendLine("    override fun onDisable() {")
        appendLine("    }")
        if (command) {
            val commands = commandsClassName(model)
            appendLine()
            appendLine("    private fun execute(sender: CommandSender, command: $commands) {")
            appendLine("        when (command) {")
            appendLine("            is $commands.Hello -> sender.sendMessage(\"Hello, \${command.name}!\")")
            if (TypstLibrary.VIEW in model.libraries) {
                appendLine("            $commands.Menu -> (sender as? Player)?.let { MenuView.open(it, this) }")
            }
            appendLine("        }")
            appendLine("    }")
        }
        appendLine("}")
    }

    private fun commandsClassName(model: SpigradleProjectModel): String = "${model.mainClassSimpleName}Command"

    private fun commandsClass(model: SpigradleProjectModel): String =
        if (model.language == Language.KOTLIN) kotlinCommands(model) else javaCommands(model)

    private fun javaCommands(model: SpigradleProjectModel): String = buildString {
        val name = commandsClassName(model)
        val menu = TypstLibrary.VIEW in model.libraries
        append(packageLine(model, kotlin = false))
        appendLine("import io.typst.command.Command;")
        appendLine("import io.typst.command.StandardArguments;")
        appendLine()
        appendLine("import static io.typst.command.Command.pair;")
        appendLine()
        appendLine("/** /${model.commandName} hello <name>${if (menu) " | /${model.commandName} menu" else ""} */")
        appendLine("public interface $name {")
        appendLine("    Command<$name> NODE = Command.mapping(")
        append("            pair(\"hello\", Command.argument(Hello::new, StandardArguments.strArg.withName(\"name\")))")
        if (menu) {
            appendLine(",")
            appendLine("            pair(\"menu\", Command.present(new Menu()))")
        } else {
            appendLine()
        }
        appendLine("    );")
        appendLine()
        appendLine("    final class Hello implements $name {")
        appendLine("        private final String name;")
        appendLine()
        appendLine("        public Hello(String name) {")
        appendLine("            this.name = name;")
        appendLine("        }")
        appendLine()
        appendLine("        public String getName() {")
        appendLine("            return name;")
        appendLine("        }")
        appendLine("    }")
        if (menu) {
            appendLine()
            appendLine("    final class Menu implements $name {")
            appendLine("    }")
        }
        appendLine("}")
    }

    private fun kotlinCommands(model: SpigradleProjectModel): String = buildString {
        val name = commandsClassName(model)
        val menu = TypstLibrary.VIEW in model.libraries
        append(packageLine(model, kotlin = true))
        appendLine("import io.typst.command.Command")
        appendLine("import io.typst.command.StandardArguments")
        appendLine("import io.typst.command.kotlin.command")
        appendLine("import io.typst.command.kotlin.commandMap")
        appendLine()
        appendLine("/** /${model.commandName} hello <name>${if (menu) " | /${model.commandName} menu" else ""} */")
        appendLine("sealed interface $name {")
        appendLine("    data class Hello(val name: String) : $name")
        if (menu) appendLine("    data object Menu : $name")
        appendLine()
        appendLine("    companion object {")
        appendLine("        val node: Command<$name> = commandMap(")
        appendLine("            \"hello\" to command({ name: String -> Hello(name) }, StandardArguments.strArg.withName(\"name\")),")
        if (menu) appendLine("            \"menu\" to Command.present<$name>(Menu),")
        appendLine("        )")
        appendLine("    }")
        appendLine("}")
    }

    private fun menuView(model: SpigradleProjectModel): String =
        if (model.language == Language.KOTLIN) kotlinMenuView(model) else javaMenuView(model)

    private fun javaMenuView(model: SpigradleProjectModel): String = buildString {
        append(packageLine(model, kotlin = false))
        appendLine(
            """
            import io.typst.inventory.bukkit.BukkitItemStackOps;
            import io.typst.view.ChestView;
            import io.typst.view.ViewAction;
            import io.typst.view.ViewContents;
            import io.typst.view.ViewControl;
            import io.typst.view.bukkit.BukkitView;
            import net.kyori.adventure.text.Component;
            import net.kyori.adventure.text.format.TextDecoration;
            import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
            import org.bukkit.Material;
            import org.bukkit.entity.Player;
            import org.bukkit.inventory.ItemStack;
            import org.bukkit.plugin.Plugin;

            import java.util.Arrays;
            import java.util.HashMap;
            import java.util.Map;
            import java.util.stream.Collectors;

            public final class MenuView {
                private MenuView() {
                }

                /**
                 * A function returning a ChestView: the Spigradle IDE plugin shows a gutter icon next to it
                 * that renders the GUI in the "Bukkit View" tool window, where the buttons can also be clicked.
                 */
                public static ChestView<ItemStack, Player> create() {
                    return ChestView.<ItemStack, Player>builder(BukkitItemStackOps.INSTANCE)
                            .title("§8Menu")
                            .row(3)
                            .contents(contents(0))
                            .build();
                }

                public static void open(Player player, Plugin plugin) {
                    BukkitView.openView(create(), player, plugin);
                }

                private static ViewContents<ItemStack, Player> contents(int clicks) {
                    Map<Integer, ViewControl<ItemStack, Player>> controls = new HashMap<>();
                    ItemStack background = item(Material.GRAY_STAINED_GLASS_PANE, " ");
                    for (int slot = 0; slot < 27; slot++) {
                        controls.put(slot, ViewControl.just(background));
                    }
                    controls.put(11, ViewControl.consumer(
                            item(Material.DIAMOND, "§bSay hello", "§7Sends you a message"),
                            e -> e.getPlayer().sendMessage("Hello, " + e.getPlayer().getName() + "!")));
                    controls.put(13, ViewControl.of(
                            item(Material.CLOCK, "§eClicked " + clicks + " times", "§7Click to count"),
                            e -> new ViewAction.Update<>(contents(clicks + 1))));
                    controls.put(15, ViewControl.of(
                            item(Material.BARRIER, "§cClose"),
                            e -> new ViewAction.Close<>(false)));
                    return ViewContents.ofControls(controls);
                }

                private static ItemStack item(Material material, String name, String... lore) {
                    ItemStack item = new ItemStack(material);
                    item.editMeta(meta -> {
                        meta.displayName(text(name));
                        meta.lore(Arrays.stream(lore).map(MenuView::text).collect(Collectors.toList()));
                    });
                    return item;
                }

                /** `§` color codes to a component that is not italic, as item names are by default. */
                private static Component text(String legacy) {
                    return LegacyComponentSerializer.legacySection().deserialize(legacy).decoration(TextDecoration.ITALIC, false);
                }
            }
            """.trimIndent()
        )
    }

    private fun kotlinMenuView(model: SpigradleProjectModel): String = buildString {
        append(packageLine(model, kotlin = true))
        appendLine(
            """
            import io.typst.view.ViewAction
            import io.typst.view.ViewContents
            import io.typst.view.ViewControl
            import io.typst.view.bukkit.BukkitView
            import io.typst.view.bukkit.kotlin.BukkitChestView
            import io.typst.view.bukkit.kotlin.BukkitViewContents
            import io.typst.view.bukkit.kotlin.BukkitViewControl
            import io.typst.view.bukkit.kotlin.chestViewBuilder
            import net.kyori.adventure.text.Component
            import net.kyori.adventure.text.format.TextDecoration
            import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
            import org.bukkit.Material
            import org.bukkit.entity.Player
            import org.bukkit.inventory.ItemStack
            import org.bukkit.plugin.Plugin

            object MenuView {
                /**
                 * A function returning a ChestView: the Spigradle IDE plugin shows a gutter icon next to it
                 * that renders the GUI in the "Bukkit View" tool window, where the buttons can also be clicked.
                 */
                fun create(): BukkitChestView = chestViewBuilder()
                    .title("§8Menu")
                    .row(3)
                    .contents(contents(0))
                    .build()

                fun open(player: Player, plugin: Plugin) {
                    BukkitView.openView(create(), player, plugin)
                }

                private fun contents(clicks: Int): BukkitViewContents {
                    val background = item(Material.GRAY_STAINED_GLASS_PANE, " ")
                    val controls = mutableMapOf<Int, BukkitViewControl>()
                    for (slot in 0 until 27) {
                        controls[slot] = ViewControl.just<ItemStack, Player>(background)
                    }
                    controls[11] = ViewControl.consumer<ItemStack, Player>(item(Material.DIAMOND, "§bSay hello", "§7Sends you a message")) {
                        it.player.sendMessage("Hello, ${'$'}{it.player.name}!")
                    }
                    controls[13] = ViewControl.of<ItemStack, Player>(item(Material.CLOCK, "§eClicked ${'$'}clicks times", "§7Click to count")) {
                        ViewAction.Update<ItemStack, Player>(contents(clicks + 1))
                    }
                    controls[15] = ViewControl.of<ItemStack, Player>(item(Material.BARRIER, "§cClose")) {
                        ViewAction.Close<ItemStack, Player>(false)
                    }
                    return ViewContents.ofControls(controls)
                }

                private fun item(material: Material, name: String, vararg lore: String): ItemStack =
                    ItemStack(material).apply {
                        editMeta { meta ->
                            meta.displayName(text(name))
                            meta.lore(lore.map(::text))
                        }
                    }

                /** `§` color codes to a component that is not italic, as item names are by default. */
                private fun text(legacy: String): Component =
                    LegacyComponentSerializer.legacySection().deserialize(legacy).decoration(TextDecoration.ITALIC, false)
            }
            """.trimIndent()
        )
    }

    // ---------------------------------------------------------------- helpers

    /** Escapes a value for a Kotlin string literal. */
    fun kt(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("$", "\\$")
        .replace("\n", "\\n")

    private fun stringList(values: List<String>): String =
        values.joinToString(", ", prefix = "listOf(", postfix = ")") { "\"${kt(it)}\"" }

    /** `my-plugin` -> `MyPlugin`, the way Spigradle names the debug task. */
    fun toCamel(value: String): String =
        value.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
            .joinToString("") { part -> part.replaceFirstChar { it.uppercaseChar() } }

    private val GITIGNORE = """
        .gradle/
        build/
        !gradle/wrapper/gradle-wrapper.jar
        out/
        .kotlin/

        ### IntelliJ IDEA ###
        .idea/
        *.iws
        *.iml
        *.ipr

        ### OS ###
        .DS_Store
        Thumbs.db
    """.trimIndent() + "\n"
}
