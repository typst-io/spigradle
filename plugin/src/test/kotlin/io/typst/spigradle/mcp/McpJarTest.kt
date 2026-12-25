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

package io.typst.spigradle.mcp

import org.gradle.api.GradleException
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.RandomAccessFile
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpJarTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `jar is written only if it differs`() {
        val target = dir.resolve("mcp/fabric-mcp.jar")
        val bytes = "new".toByteArray()
        assertTrue(McpJar.FABRIC_MCP.writeTo(target, bytes))
        assertFalse(McpJar.FABRIC_MCP.writeTo(target, bytes))
        target.writeText("old")
        assertTrue(McpJar.FABRIC_MCP.writeTo(target, bytes))
        assertEquals("new", target.readText())
        assertEquals(listOf("fabric-mcp.jar"), dir.resolve("mcp").list()?.toList())
    }

    @Test
    fun `this build contains every jar and their version`() {
        for (jar in McpJar.values()) {
            val target = dir.resolve("$jar.jar")
            assertTrue(jar.writeTo(target))
            JarFile(target).close()
        }
        assertTrue(Regex("\\d+\\.\\d+\\.\\d+.*").matches(McpJar.VERSION), McpJar.VERSION)
    }

    // the other systems let a running program keep the old file
    @EnabledOnOs(OS.WINDOWS)
    @Test
    fun `jar of a running client isn't touched`() {
        val target = dir.resolve("fabric-mcp.jar").apply { writeText("old") }
        RandomAccessFile(target, "r").use {
            val message = assertFailsWith<GradleException> {
                McpJar.FABRIC_MCP.writeTo(target, "new".toByteArray())
            }.message.orEmpty()
            assertContains(message, "If the client is running, stop it first")
        }
        assertEquals("old", target.readText())
        assertEquals(listOf("fabric-mcp.jar"), dir.list()?.toList())
    }
}
