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

package io.typst.scenario.paper;

import io.typst.scenario.bridge.CodeCompiler;
import io.typst.scenario.bridge.RpcException;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * Compiles code that uses the Bukkit API and the plugins, and that can {@code wait}.
 */
final class SnippetCompiler implements AutoCloseable {
    private static final CodeCompiler.Api API = new CodeCompiler.Api(
            "org.bukkit",
            // the implementation of the API, and the block data before 1.13, which has the names of the current one
            List.of("org.bukkit.craftbukkit.", "org.bukkit.material."),
            // the names that java.util has too
            Map.of("Vector", "org.bukkit.util.Vector", "Comparator", "java.util.Comparator")
    );

    private final ServerClasses classes;
    private final CodeCompiler compiler;
    // by the plugins that are preferred: each has another classpath
    private final Map<String, CodeCompiler> preferring = new HashMap<>();
    private boolean isClosed;

    SnippetCompiler(ServerClasses classes) {
        this.classes = classes;
        compiler = createCompiler(classes);
    }

    private static CodeCompiler createCompiler(ServerClasses classes) {
        return new CodeCompiler(new CodeCompiler.Classes() {
            @Override
            public ClassLoader parent() {
                return classes.server();
            }

            @Override
            public List<File> classpath() {
                return classes.classpath();
            }

            @Override
            public List<File> replaceable() {
                return classes.pluginFiles();
            }

            @Override
            public Class<?> findElsewhere(String name) throws ClassNotFoundException {
                return classes.findInPlugins(name);
            }
        }, API, (source, parser) -> source.contains("wait") ? WaitRewriter.rewrite(source, parser, "call") : source);
    }

    private CodeCompiler preferring(String plugin) throws RpcException {
        // not in the lock: it asks the plugin manager, see CodeCompiler
        ServerClasses preferredClasses = classes.preferring(plugin);
        synchronized (this) {
            CodeCompiler preferred = preferring.get(plugin);
            if (preferred == null) {
                preferred = createCompiler(preferredClasses);
                if (isClosed) {
                    preferred.close();
                }
                preferring.put(plugin, preferred);
            }
            return preferred;
        }
    }

    /**
     * @param plugin the plugin whose classes come first, or null
     */
    Callable<Object> compile(String code, String plugin) throws RpcException {
        Class<? extends Callable<?>> snippet = (plugin == null ? compiler : preferring(plugin)).compile(code);
        try {
            return snippet.getConstructor().newInstance()::call;
        } catch (ReflectiveOperationException e) {
            throw new RpcException("Failed to load the code: " + e);
        }
    }

    @Override
    public synchronized void close() {
        isClosed = true;
        compiler.close();
        preferring.values().forEach(CodeCompiler::close);
    }
}
