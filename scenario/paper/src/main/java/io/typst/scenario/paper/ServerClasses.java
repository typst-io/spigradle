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
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * The classes of the server and of its plugins.
 *
 * @param server  the class loader of the server
 * @param plugins the class loaders of the plugins
 * @param byName  the ones of the plugin with the name, or none if there is no such plugin
 */
record ServerClasses(ClassLoader server, Supplier<List<URLClassLoader>> plugins,
                     Function<String, List<URLClassLoader>> byName) {
    private static final int MAX_FRAMES = 6;
    private static final int MAX_CAUSES = 4;
    private static final Map<ClassLoader, List<File>> SERVER_FILES = Collections.synchronizedMap(new WeakHashMap<>());

    ServerClasses(ClassLoader server, Supplier<List<URLClassLoader>> plugins) {
        this(server, plugins, name -> List.of());
    }

    /**
     * The same classes, but the ones of the plugin and of its libraries come first: another plugin can have an other
     * version of a library.
     */
    ServerClasses preferring(String plugin) throws RpcException {
        if (byName.apply(plugin).isEmpty()) {
            throw new RpcException("There is no plugin " + plugin + " that is enabled");
        }
        return new ServerClasses(server, () -> {
            // the loaders change when the plugin is reloaded
            Set<URLClassLoader> loaders = new LinkedHashSet<>(byName.apply(plugin));
            loaders.addAll(plugins.get());
            return List.copyOf(loaders);
        }, byName);
    }

    /**
     * The class loader of the plugin, and the one of the libraries that the server downloaded for it.
     */
    static List<URLClassLoader> loadersOf(Plugin plugin) {
        List<URLClassLoader> loaders = new ArrayList<>();
        if (!(plugin.getClass().getClassLoader() instanceof URLClassLoader loader)) {
            return loaders;
        }
        loaders.add(loader);
        for (Class<?> type = loader.getClass(); type != URLClassLoader.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                try {
                    if (ClassLoader.class.isAssignableFrom(field.getType()) && field.trySetAccessible()
                            && field.get(loader) instanceof URLClassLoader libraries) {
                        loaders.add(libraries);
                    }
                } catch (IllegalAccessException ignored) {
                    // the libraries are just not available
                }
            }
        }
        return loaders;
    }

    List<File> classpath() {
        Set<File> files = new LinkedHashSet<>(SERVER_FILES.computeIfAbsent(server, ServerClasses::filesOfServer));
        files.addAll(pluginFiles());
        return List.copyOf(files);
    }

    /**
     * The jars of the plugins: the ones of the server stay the same while it runs.
     */
    List<File> pluginFiles() {
        return filesOf(plugins.get());
    }

    private static List<File> filesOfServer(ClassLoader server) {
        List<URLClassLoader> loaders = new ArrayList<>();
        for (ClassLoader loader = server; loader != null; loader = loader.getParent()) {
            if (loader instanceof URLClassLoader urls) {
                loaders.add(urls);
            }
        }
        return loaders.isEmpty() ? Stream.of(System.getProperty("java.class.path").split(File.pathSeparator)).map(File::new).toList()
                : filesOf(loaders);
    }

    private static List<File> filesOf(List<URLClassLoader> loaders) {
        Set<File> files = new LinkedHashSet<>();
        for (URLClassLoader loader : loaders) {
            for (URL url : loader.getURLs()) {
                try {
                    files.add(new File(url.toURI()));
                } catch (URISyntaxException | IllegalArgumentException ignored) {
                    // not a file
                }
            }
        }
        return List.copyOf(files);
    }

    Class<?> find(String name) throws ClassNotFoundException {
        try {
            return Class.forName(name, false, server);
        } catch (ClassNotFoundException e) {
            return findInPlugins(name);
        }
    }

    Class<?> findInPlugins(String name) throws ClassNotFoundException {
        URLClassLoader loader = ownerOf(name, plugins.get());
        if (loader == null) {
            throw new ClassNotFoundException(name);
        }
        return loader.loadClass(name);
    }

    /**
     * The full names of the classes with the simple name. It reads the index of every jar, so don't call it on the main
     * thread.
     */
    Set<String> namesOf(String simpleName) {
        Set<String> names = new TreeSet<>();
        for (File file : classpath()) {
            if (!file.isFile()) {
                continue;
            }
            try (JarFile jar = new JarFile(file)) {
                jar.stream().map(JarEntry::getName)
                        .filter(entry -> entry.endsWith("/" + simpleName + ".class")
                                || entry.endsWith("$" + simpleName + ".class"))
                        .filter(entry -> !entry.startsWith("META-INF/"))
                        .map(entry -> entry.substring(0, entry.length() - ".class".length()).replace('/', '.'))
                        .forEach(names::add);
            } catch (IOException ignored) {
                // it may be in the others
            }
        }
        return names;
    }

    /**
     * Asking the loader of a plugin for a class of another plugin works too, but Bukkit logs a warning.
     */
    private static URLClassLoader ownerOf(String className, Collection<URLClassLoader> loaders) {
        String path = className.replace('.', '/') + ".class";
        for (URLClassLoader loader : loaders) {
            if (loader.findResource(path) != null) {
                return loader;
            }
        }
        return null;
    }

    /**
     * The exception with its causes, and the frames that matter: where it was thrown, the snippet and the plugins.
     */
    String describe(Throwable thrown) {
        List<URLClassLoader> loaders = plugins.get();
        StringBuilder text = new StringBuilder(thrown.toString());
        Throwable current = thrown;
        for (int causes = 0; current != null && causes < MAX_CAUSES; causes++) {
            if (causes > 0) {
                text.append("\nCaused by: ").append(current);
            }
            int frames = 0;
            StackTraceElement[] trace = current.getStackTrace();
            for (int i = 0; i < trace.length && frames < MAX_FRAMES; i++) {
                String name = trace[i].getClassName();
                boolean isSnippet = CodeCompiler.isCode(name);
                if (!isSnippet && name.startsWith(ServerClasses.class.getPackageName() + ".")) {
                    // what follows is how it was called
                    break;
                }
                if (isSnippet) {
                    text.append("\n  at line ").append(trace[i].getLineNumber()).append(" of the code");
                } else if (i == 0 || ownerOf(name, loaders) != null) {
                    text.append("\n  at ").append(name).append('.').append(trace[i].getMethodName())
                            .append('(').append(trace[i].getFileName()).append(':').append(trace[i].getLineNumber())
                            .append(')');
                } else {
                    continue;
                }
                frames++;
            }
            current = current.getCause();
        }
        return text.toString();
    }
}
