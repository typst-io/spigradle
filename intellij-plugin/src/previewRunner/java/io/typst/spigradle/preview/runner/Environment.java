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

package io.typst.spigradle.preview.runner;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;

/** What the preview really has: the MockBukkit server, its player and plugin, and services of the JDK. */
final class Environment {
    final ClassLoader loader;
    private final Class<?> mockBukkit;
    private final Object server;
    private final Object player;
    private Object plugin;
    private ScheduledExecutorService executor;

    Environment(ClassLoader loader, Class<?> mockBukkit, Object server, Object player) {
        this.loader = loader;
        this.mockBukkit = mockBukkit;
        this.server = server;
        this.player = player;
    }

    /** The instance to use for a type, or null when it has to be made up. */
    Object known(Class<?> type) {
        String name = type.getName();
        if (name.startsWith("org.bukkit.") || name.startsWith("net.kyori.adventure.audience.")) return bukkit(type, name);
        if (name.equals("net.kyori.adventure.text.Component")) {
            try {
                return type.getMethod("text", String.class).invoke(null, "text");
            } catch (Exception e) {
                return null;
            }
        }
        if (!name.startsWith("java.")) return null;
        if (type == java.util.logging.Logger.class) return java.util.logging.Logger.getLogger("Preview");
        if (type == java.time.Clock.class) return java.time.Clock.systemDefaultZone();
        if (type == java.time.ZoneId.class) return java.time.ZoneId.systemDefault();
        if (type == Locale.class) return Locale.getDefault();
        if (type == Charset.class) return Charset.forName("UTF-8");
        if (type == ClassLoader.class) return loader;
        if (type == Class.class) return Object.class;
        if (type == Thread.class) return Thread.currentThread();
        if (type == File.class) return new File("").getAbsoluteFile();
        if (type == Path.class) return new File("").getAbsoluteFile().toPath();
        if (type == Executor.class) {
            return new Executor() {
                @Override
                public void execute(Runnable command) {
                    command.run();
                }
            };
        }
        if (Executor.class.isAssignableFrom(type) && type.isAssignableFrom(ScheduledExecutorService.class)) return executor();
        return null;
    }

    private Object bukkit(Class<?> type, String name) {
        if (server == null) return null;
        if (type.isInstance(player)) return player;
        if (type.isInstance(server)) return server;
        if (name.equals("org.bukkit.World")) return world();
        if (name.equals("org.bukkit.Location")) return Reflect.call(player, "getLocation");
        if (name.equals("org.bukkit.block.Block")) return Reflect.call(Reflect.call(player, "getLocation"), "getBlock");
        if (name.equals("org.bukkit.inventory.PlayerInventory")) return Reflect.call(player, "getInventory");
        if (name.equals("org.bukkit.inventory.Inventory")) {
            Method create = Reflect.find(server.getClass(), "createInventory", new Object[]{null, 27});
            try {
                return create == null ? null : create.invoke(server, null, 27);
            } catch (Exception e) {
                return null;
            }
        }
        if (name.startsWith("org.bukkit.plugin.") && type.isInstance(plugin())) return plugin();
        if (type.isInterface()) {
            // BukkitScheduler, PluginManager, ServicesManager, ItemFactory...
            for (Method m : server.getClass().getMethods()) {
                if (m.getReturnType() == type && m.getParameterTypes().length == 0) return Reflect.call(server, m.getName());
            }
        }
        return null;
    }

    private Object world() {
        Object worlds = Reflect.call(server, "getWorlds");
        if (worlds instanceof List && !((List<?>) worlds).isEmpty()) return ((List<?>) worlds).get(0);
        return Reflect.call(server, "addSimpleWorld", "world");
    }

    /** An enabled plugin; mocks of plugin classes hand the methods of JavaPlugin over to it. */
    Object plugin() {
        if (plugin == null && mockBukkit != null) {
            try {
                plugin = Reflect.callStatic(mockBukkit, "createMockPlugin");
            } catch (Throwable t) {
                return null;
            }
        }
        return plugin;
    }

    private ScheduledExecutorService executor() {
        if (executor == null) {
            executor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable task) {
                    Thread thread = new Thread(task, "Preview executor");
                    thread.setDaemon(true);
                    return thread;
                }
            });
        }
        return executor;
    }
}
