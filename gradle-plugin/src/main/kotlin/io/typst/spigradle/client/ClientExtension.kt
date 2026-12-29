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

package io.typst.spigradle.client

import io.typst.spigradle.core.client.ClientInstaller
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property

/**
 * Configuration of the Minecraft client that the `runClient` task starts.
 *
 * The client runs Fabric. If Spigradle contains the mod `scenario-fabric`, it joins the debug server when it's running.
 *
 * **Example:**
 * ```groovy
 * debugSpigot {
 *     version.set("26.1.2")
 *     eula.set(true)
 *     client {
 *         hidden.set(true)
 *     }
 * }
 * ```
 *
 * @see ClientRunTask
 */
abstract class ClientExtension {
    /**
     * The Minecraft version of the client, 26.1 or higher.
     *
     * **Default:** `debugSpigot.version`
     */
    abstract val version: Property<String>

    /**
     * Whether to run the client without showing its window and without sound.
     *
     * The game renders as usual, so an AI can still take screenshots.
     * It can be overridden with `runClient --hidden` or `runClient --no-hidden`.
     *
     * **Default:** `false`
     */
    abstract val hidden: Property<Boolean>

    /**
     * JVM arguments to pass to the client.
     *
     * They come after the default arguments, so they override them:
     * - `-Xmx2G`
     * - `-XX:TieredStopAtLevel=1`, which makes the client start faster but limits its peak frame rate.
     *   Add `-XX:TieredStopAtLevel=4` to play with a high frame rate.
     *
     * To play without signing in, add `-Ddevauth.enabled=false`; the server has to set `online-mode=false`.
     */
    abstract val jvmArgs: ListProperty<String>

    /**
     * The Java installation to run the client with.
     *
     * **Default:** `debugSpigot.javaHome`, or a toolchain of Java 25, which the client needs, if that's older
     */
    abstract val javaHome: DirectoryProperty

    /**
     * The version of [Fabric Loader](https://fabricmc.net/develop/).
     */
    abstract val fabricLoaderVersion: Property<String>

    init {
        hidden.convention(false)
        fabricLoaderVersion.convention(ClientInstaller.DEFAULT_FABRIC_LOADER_VERSION)
    }
}
