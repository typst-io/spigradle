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

package io.typst.minecraftmcp.paper;

import com.sun.source.util.JavacTask;
import io.typst.minecraftmcp.bridge.RpcException;

import javax.lang.model.SourceVersion;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringWriter;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Compiles the bodies of methods in memory.
 */
final class SnippetCompiler implements AutoCloseable {
    private static final String CLASS_NAME = "Snippet";
    // the implementation of the API, and the block data before 1.13, which has the names of the current one
    private static final List<String> NOT_IMPORTED = List.of("org.bukkit.craftbukkit.", "org.bukkit.material.");
    private static final Pattern LEADING_IMPORTS =
            Pattern.compile("(?:\\s*+(?:import\\s[^;]*+;|//[^\\n]*+\\n|/\\*(?s:.*?)\\*/))*+");
    // the comments and the texts as a whole, and everything else by its characters
    private static final Pattern TOKENS = Pattern.compile("//[^\\n]*+|/\\*(?s:.*?)\\*/|\"\"\"(?s:\\\\.|.)*?\"\"\""
            + "|\"(?:\\\\.|[^\"\\\\\\n])*+\"|'(?:\\\\.|[^'\\\\\\n])*+'|\\S");

    private final ServerClasses classes;
    // opening all the jars takes a second, so they stay open until one of them changes
    private StandardJavaFileManager files;
    private Map<File, Long> openedJars;
    private boolean isClosed;
    // the packages of the Bukkit API that this server has
    private Set<String> packages = Set.of();
    // the classes to use for the simple names that are in several packages
    private Map<String, String> preferred = Map.of();

    SnippetCompiler(ServerClasses classes) {
        this.classes = classes;
    }

    static boolean isSnippet(String className) {
        return className.equals(CLASS_NAME) || className.startsWith(CLASS_NAME + "$");
    }

    /**
     * The lines of the code keep their numbers.
     *
     * @param prefix put before the body, after the imports
     * @param suffix put after the body
     */
    private String wrap(String code, String prefix, String suffix) {
        Matcher matcher = LEADING_IMPORTS.matcher(code);
        int bodyStart = matcher.lookingAt() ? matcher.end() : 0;
        String ownImports = code.substring(0, bodyStart);
        StringBuilder imports = new StringBuilder("import java.util.*;");
        packages.forEach(name -> imports.append("import ").append(name).append(".*;"));
        preferred.forEach((simpleName, name) -> {
            // two imports of the same simple name don't compile
            if (!ownImports.contains("." + simpleName + ";")) {
                imports.append("import ").append(name).append(';');
            }
        });
        return imports + ownImports
                + " public final class " + CLASS_NAME + " implements java.util.concurrent.Callable<Object> {"
                // static, for the classes and records in the code
                + " public static " + SnippetClient.class.getName() + " client;"
                + " public Object call() throws Exception { if (true) {" + prefix + code.substring(bodyStart)
                + "\n" + suffix + "} return null; } }";
    }

    /**
     * @param client what the code can use as {@code client}
     */
    Callable<Object> compile(String code, SnippetClient client) throws RpcException {
        Class<? extends Callable<?>> snippet = compile(code);
        try {
            snippet.getField("client").set(null, client);
            return snippet.getConstructor().newInstance()::call;
        } catch (ReflectiveOperationException e) {
            throw new RpcException("Failed to load the code: " + e);
        }
    }

    /**
     * Whether something comes after a semicolon, which isn't in brackets, a text or a comment.
     */
    static boolean hasSeveralStatements(String code) {
        Matcher tokens = TOKENS.matcher(code);
        int start = LEADING_IMPORTS.matcher(code).results().findFirst().map(MatchResult::end).orElse(0);
        int depth = 0;
        boolean isAfterEnd = false;
        for (boolean found = tokens.find(start); found; found = tokens.find()) {
            String token = tokens.group();
            if (token.startsWith("//") || token.startsWith("/*")) {
                continue;
            }
            if (isAfterEnd) {
                return true;
            }
            switch (token) {
                case "(", "[", "{" -> depth++;
                case ")", "]", "}" -> depth--;
                case ";" -> isAfterEnd = depth == 0;
                default -> {
                    // a text, or anything else
                }
            }
        }
        return false;
    }

    private Class<? extends Callable<?>> compile(String code) throws RpcException {
        String end = code.stripTrailing();
        if (hasSeveralStatements(code) && (end.endsWith(";") || end.endsWith("}"))) {
            return compile(code, "", "");
        }
        RpcException notAnExpression;
        try {
            // first, since `player.getHealth();` is a statement too
            return compile(code, "return ", end.endsWith(";") ? "" : ";");
        } catch (RpcException e) {
            notAnExpression = e;
        }
        if (end.endsWith(";") || end.endsWith("}")) {
            return compile(code, "", "");
        }
        try {
            // the last semicolon is missing
            return compile(code, "", ";");
        } catch (RpcException e) {
            try {
                // it ends with a comment
                return compile(code, "", "");
            } catch (RpcException ignored) {
                if (!code.contains(";") && !code.strip().startsWith("return ")) {
                    throw notAnExpression;
                }
                // the semicolon can be in a lambda or a string of an expression
                throw e.getMessage().endsWith("not a statement")
                        ? new RpcException(notAnExpression.getMessage() + "\nOr, as statements: " + e.getMessage()) : e;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Class<? extends Callable<?>> compile(String code, String prefix, String suffix) throws RpcException {
        // Both ask the plugin manager, which Spigot locks while it disables the plugins. Holding the lock of this class
        // meanwhile would be a deadlock with close(), which is called then.
        List<File> classpath = classes.classpath();
        Loader loader = new Loader(classes, compile(code, prefix, suffix, classpath));
        try {
            return (Class<? extends Callable<?>>) loader.loadClass(CLASS_NAME).asSubclass(Callable.class);
        } catch (ReflectiveOperationException e) {
            throw new RpcException("Failed to load the code: " + e);
        }
    }

    private synchronized Map<String, ByteArrayOutputStream> compile(
            String code, String prefix, String suffix, List<File> classpath) throws RpcException {
        if (isClosed) {
            throw new RpcException("The server is stopping or reloading its plugins");
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new RpcException("The Java of the server has no compiler: " + System.getProperty("java.home")
                    + ". Run the server with a JDK.");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        StringWriter otherOutput = new StringWriter();
        Map<String, ByteArrayOutputStream> compiled = new ConcurrentHashMap<>();
        openJars(compiler, classpath);
        String source = wrap(code, prefix, suffix);
        if (code.contains("wait")) {
            List<Source> sources = List.of(new Source(source));
            // the errors come again below
            source = WaitRewriter.rewrite(source, () -> (JavacTask) compiler.getTask(
                    Writer.nullWriter(), files, diagnostic -> {
                    }, List.of("-proc:none"), null, sources), "call");
        }
        boolean isCompiled = compiler.getTask(
                otherOutput, new MemoryOutput(files, compiled), diagnostics,
                // the messages of exceptions have the names of the variables with -g
                List.of("-g", "-proc:none", "-nowarn"), null, List.of(new Source(source))
        ).call();
        if (!isCompiled) {
            long lines = code.lines().count();
            String errors = diagnostics.getDiagnostics().stream()
                    .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR)
                    .map(error -> "line " + Math.min(error.getLineNumber(), lines) + ": "
                            + error.getMessage(Locale.ENGLISH))
                    .collect(Collectors.joining("\n"));
            throw new RpcException("The code doesn't compile:\n" + (errors.isEmpty() ? otherOutput : errors));
        }
        return compiled;
    }

    private void openJars(JavaCompiler compiler, List<File> classpath) throws RpcException {
        Map<File, Long> jars = classpath.stream().collect(Collectors.toMap(jar -> jar, File::lastModified));
        if (jars.equals(openedJars)) {
            return;
        }
        closeJars();
        files = compiler.getStandardFileManager(null, Locale.ENGLISH, StandardCharsets.UTF_8);
        try {
            files.setLocation(StandardLocation.CLASS_PATH, classpath);
            // or it would look for plugins of the compiler in all the jars, each time
            files.setLocation(StandardLocation.ANNOTATION_PROCESSOR_PATH, List.of());
            findImports();
        } catch (IOException e) {
            throw new RpcException("Failed to open the jars of the server: " + e);
        }
        openedJars = jars;
    }

    /**
     * Finds what to import in the jars, since every version of Bukkit adds packages.
     */
    private void findImports() throws IOException {
        Map<String, SortedSet<String>> packagesByName = new HashMap<>();
        Set<JavaFileObject.Kind> kinds = Set.of(JavaFileObject.Kind.CLASS);
        for (JavaFileObject file : files.list(StandardLocation.CLASS_PATH, "org.bukkit", kinds, true)) {
            String name = files.inferBinaryName(StandardLocation.CLASS_PATH, file);
            int dot = name.lastIndexOf('.');
            String simpleName = name.substring(dot + 1);
            boolean isTopLevel = !simpleName.contains("$") && SourceVersion.isIdentifier(simpleName);
            if (isTopLevel && NOT_IMPORTED.stream().noneMatch(name::startsWith)) {
                packagesByName.computeIfAbsent(simpleName, key -> new TreeSet<>()).add(name.substring(0, dot));
            }
        }
        packages = new TreeSet<>();
        preferred = new TreeMap<>();
        packagesByName.forEach((simpleName, names) -> {
            packages.addAll(names);
            // e.g. the Chest of org.bukkit.block, not the one of org.bukkit.block.data.type
            String parent = names.first();
            if (names.size() > 1 && names.stream().allMatch(name -> (name + ".").startsWith(parent + "."))) {
                preferred.put(simpleName, parent + "." + simpleName);
            }
        });
        // the names that java.util has too
        preferred.put("Vector", "org.bukkit.util.Vector");
        preferred.put("Comparator", "java.util.Comparator");
    }

    @Override
    public synchronized void close() {
        isClosed = true;
        closeJars();
    }

    private void closeJars() {
        openedJars = null;
        if (files != null) {
            try {
                files.close();
            } catch (IOException ignored) {
                // nothing else can be done
            }
        }
    }

    private static final class Source extends SimpleJavaFileObject {
        private final String content;

        Source(String content) {
            super(URI.create("memory:///" + CLASS_NAME + ".java"), Kind.SOURCE);
            this.content = content;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return content;
        }
    }

    private static final class MemoryOutput extends ForwardingJavaFileManager<StandardJavaFileManager> {
        private final Map<String, ByteArrayOutputStream> compiled;

        MemoryOutput(StandardJavaFileManager files, Map<String, ByteArrayOutputStream> compiled) {
            super(files);
            this.compiled = compiled;
        }

        @Override
        public JavaFileObject getJavaFileForOutput(JavaFileManager.Location location, String className,
                                                   JavaFileObject.Kind kind, FileObject sibling) {
            return new SimpleJavaFileObject(URI.create("memory:///" + className + kind.extension), kind) {
                @Override
                public OutputStream openOutputStream() {
                    return compiled.computeIfAbsent(className, name -> new ByteArrayOutputStream());
                }
            };
        }
    }

    private static final class Loader extends ClassLoader {
        private final ServerClasses classes;
        private final Map<String, ByteArrayOutputStream> compiled;

        Loader(ServerClasses classes, Map<String, ByteArrayOutputStream> compiled) {
            super(classes.server());
            this.classes = classes;
            this.compiled = compiled;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            ByteArrayOutputStream output = compiled.get(name);
            if (output == null) {
                return classes.findInPlugins(name);
            }
            byte[] bytes = output.toByteArray();
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
