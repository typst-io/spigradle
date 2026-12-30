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

package io.typst.scenario.standalone

import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TestedPluginTest {
    @TempDir
    lateinit var dir: File

    private fun jar(path: String, vararg entries: Pair<String, ByteArray>): File = dir.resolve(path).apply {
        parentFile.mkdirs()
        ZipOutputStream(outputStream()).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
            }
        }
    }

    private fun description(name: String) = "plugin.yml" to "name: $name\nmain: a.B\n".toByteArray()

    private fun pluginClass(name: String, parent: String, access: Int = Opcodes.ACC_PUBLIC): Pair<String, ByteArray> {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V21, access, name, null, parent, null)
        writer.visitEnd()
        return "$name.class" to writer.toByteArray()
    }

    private fun find(vararg plugins: String) = TestedPlugin.find(dir, Arguments("Shop.java", plugins.toList()))

    @Test
    fun `plugin is found where Gradle or Maven builds it`() {
        assertEquals(emptyList(), find())

        val maven = jar("target/shop-1.0.jar", description("Shop"))
        jar("target/original-shop-1.0.jar", description("Shop"))
        jar("target/shop-1.0-sources.jar", description("Shop"))
        assertEquals(listOf(TestedPlugin("Shop", maven)), find())
        maven.delete()

        val gradle = jar("build/libs/bank.jar", "paper-plugin.yml" to "name: Bank\n".toByteArray())
        jar("build/libs/bank-api.jar", pluginClass("a/Api", "java/lang/Object"))
        assertEquals(listOf(TestedPlugin("Bank", gradle)), find())
    }

    @Test
    fun `nothing is chosen among several plugins`() {
        jar("build/libs/shop-1.0.jar", description("Shop"))
        val new = jar("build/libs/shop-1.1.jar", description("Shop"))

        val message = assertFailsWith<SetupException> { find() }.message.orEmpty()
        assertContains(message, "build/libs/shop-1.0.jar, build/libs/shop-1.1.jar")
        assertContains(message, "java -jar scenario.jar --plugin build/libs/shop-1.0.jar Shop.java")
        assertEquals(listOf(TestedPlugin("Shop", new)), find("build/libs/shop-1.1.jar"))
    }

    @Test
    fun `main class is detected in a jar without plugin_yml`() {
        val source = jar(
            "build/libs/shop.jar",
            pluginClass("demo/Base", "org/bukkit/plugin/java/JavaPlugin", Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT),
            pluginClass("demo/ShopPlugin", "demo/Base"),
            "broken.class" to byteArrayOf(1, 2, 3),
        )
        val plugin = find().single()
        assertEquals(TestedPlugin("ShopPlugin", source, "demo.ShopPlugin"), plugin)

        val target = dir.resolve("copy.jar")
        plugin.writeTo(target, "26.1.2")
        ZipFile(target).use { zip ->
            assertEquals(
                "name: ShopPlugin\nversion: '0'\nmain: demo.ShopPlugin\napi-version: '26.1'\n",
                zip.getInputStream(zip.getEntry("plugin.yml")).readBytes().decodeToString()
            )
            assertEquals(4, zip.size())
        }
    }

    @Test
    fun `named jar has to be a plugin`() {
        jar("lib.jar", pluginClass("a/Library", "java/lang/Object"))
        fun failure(path: String) = assertFailsWith<SetupException> { find(path) }.message.orEmpty()
        assertContains(failure("lib.jar"), "lib.jar isn't a plugin")
        assertContains(failure("missing.jar"), "isn't built yet")
    }
}
