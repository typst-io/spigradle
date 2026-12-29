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

package io.typst.scenario.bridge;

import com.sun.source.util.JavacTask;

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
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Compiles the bodies of methods in memory, with the classes of the game that it runs in.
 */
public final class CodeCompiler implements AutoCloseable {
    /**
     * The classes that the code can use.
     */
    public interface Classes {
        ClassLoader parent();

        List<File> classpath();

        /**
         * Finds a class that the {@link #parent} doesn't have.
         */
        Class<?> findElsewhere(String name) throws ClassNotFoundException;
    }

    /**
     * Changes the source before it's compiled.
     */
    public interface Rewriter {
        /**
         * @param parser creates a task for the source
         */
        String rewrite(String source, Supplier<JavacTask> parser) throws RpcException;
    }

    /**
     * What the code gets without an import.
     *
     * @param packageName the packages in it are imported
     * @param notImported the prefixes of the packages that aren't, each with a dot at the end
     * @param preferred   the classes to use for the simple names that several packages have
     */
    public record Api(String packageName, List<String> notImported, Map<String, String> preferred) {
    }

    private static final String CLASS_NAME = "Snippet";
    private static final int MAX_CACHED = 200;
    private static final Pattern NAME = Pattern.compile("[A-Z]\\w*+");
    private static final Pattern LEADING_IMPORTS =
            Pattern.compile("(?:\\s*+(?:import\\s[^;]*+;|//[^\\n]*+\\n|/\\*(?s:.*?)\\*/))*+");
    // the comments and the texts as a whole, and everything else by its characters
    private static final Pattern TOKENS = Pattern.compile("//[^\\n]*+|/\\*(?s:.*?)\\*/|\"\"\"(?:[^\\\\\"]|\\\\(?s:.)|\"(?!\"\"))*+\"\"\""
            + "|\"(?:\\\\.|[^\"\\\\\\n])*+\"|'(?:\\\\.|[^'\\\\\\n])*+'|\\S");

    private final Classes classes;
    private final Api api;
    private final Rewriter rewriter;
    // opening all the jars takes a second, so they stay open until one of them changes
    private StandardJavaFileManager files;
    private Map<File, Long> openedJars;
    private boolean isClosed;
    // the packages of the API that have a class with the simple name, in this version of the game
    private Map<String, SortedSet<String>> packagesByName = Map.of();
    // the classes to use for the simple names that are in several packages
    private Map<String, String> preferred = Map.of();
    // a scenario runs the same code again and again until something has happened
    private final Map<String, Map<String, byte[]>> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Map<String, byte[]>> eldest) {
            return size() > MAX_CACHED;
        }
    };

    public CodeCompiler(Classes classes, Api api, Rewriter rewriter) {
        this.classes = classes;
        this.api = api;
        this.rewriter = rewriter;
    }

    /**
     * Whether it's the class of a code, or one in it.
     */
    public static boolean isCode(String className) {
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
        return "import java.util.*;" + findImports(code, ownImports) + ownImports
                + " public final class " + CLASS_NAME + " implements java.util.concurrent.Callable<Object> {"
                + " public Object call() throws Exception { if (true) {" + prefix + code.substring(bodyStart)
                + "\n" + suffix + "} return null; } }";
    }

    /**
     * Whether something comes after a semicolon, which isn't in brackets, a text or a comment.
     */
    public static boolean hasSeveralStatements(String code) {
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

    /**
     * Only imports what the code may use: all the packages of the game take most of the time of the compiler.
     */
    private String findImports(String code, String ownImports) {
        Set<String> imports = new TreeSet<>();
        NAME.matcher(code).results().map(MatchResult::group).distinct().forEach(name -> {
            Set<String> packages = packagesByName.getOrDefault(name, Collections.emptySortedSet());
            if (packages.isEmpty() || ownImports.contains("." + name + ";")) {
                // two imports of the same simple name don't compile
                return;
            }
            if (preferred.containsKey(name)) {
                imports.add(preferred.get(name));
            } else if (packages.size() == 1 && !isInJavaUtil(name)) {
                imports.add(packages.iterator().next() + "." + name);
            } else {
                // the compiler tells that it's ambiguous
                packages.forEach(it -> imports.add(it + ".*"));
            }
        });
        return imports.stream().map(name -> "import " + name + ";").collect(Collectors.joining());
    }

    private static boolean isInJavaUtil(String name) {
        try {
            Class.forName("java.util." + name, false, null);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * The class has a constructor without parameters.
     */
    @SuppressWarnings("unchecked")
    public Class<? extends Callable<?>> compile(String code) throws RpcException {
        // Both ask the plugin manager, which Spigot locks while it disables the plugins. Holding the lock of this class
        // meanwhile would be a deadlock with close(), which is called then.
        List<File> classpath = classes.classpath();
        Loader loader = new Loader(classes, compile(code, classpath));
        try {
            return (Class<? extends Callable<?>>) loader.loadClass(CLASS_NAME).asSubclass(Callable.class);
        } catch (ReflectiveOperationException e) {
            throw new RpcException("Failed to load the code: " + e);
        }
    }

    /**
     * The classes are loaded again each time, so that nothing is left in their static fields.
     */
    private synchronized Map<String, byte[]> compile(String code, List<File> classpath) throws RpcException {
        if (isClosed) {
            throw new RpcException("The server is stopping or reloading its plugins");
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new RpcException("The Java of the game has no compiler: " + System.getProperty("java.home")
                    + ". Run the game with a JDK.");
        }
        openJars(compiler, classpath);
        Map<String, byte[]> compiled = cache.get(code);
        if (compiled == null) {
            compiled = compile(compiler, code);
            cache.put(code, compiled);
        }
        return compiled;
    }

    private Map<String, byte[]> compile(JavaCompiler compiler, String code) throws RpcException {
        String end = code.stripTrailing();
        if (hasSeveralStatements(code) && (end.endsWith(";") || end.endsWith("}"))) {
            return compile(compiler, code, "", "");
        }
        RpcException notAnExpression;
        try {
            // first, since `player.getHealth();` is a statement too
            return compile(compiler, code, "return ", end.endsWith(";") ? "" : ";");
        } catch (RpcException e) {
            notAnExpression = e;
        }
        if (end.endsWith(";") || end.endsWith("}")) {
            return compile(compiler, code, "", "");
        }
        try {
            // the last semicolon is missing
            return compile(compiler, code, "", ";");
        } catch (RpcException e) {
            try {
                // it ends with a comment
                return compile(compiler, code, "", "");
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

    private Map<String, byte[]> compile(JavaCompiler compiler, String code, String prefix, String suffix)
            throws RpcException {
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        StringWriter otherOutput = new StringWriter();
        Map<String, ByteArrayOutputStream> compiled = new ConcurrentHashMap<>();
        String source = wrap(code, prefix, suffix);
        List<Source> sources = List.of(new Source(source));
        // the errors come again below
        source = rewriter.rewrite(source, () -> (JavacTask) compiler.getTask(
                Writer.nullWriter(), files, diagnostic -> {
                }, List.of("-proc:none"), null, sources));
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
        return compiled.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> entry.getValue().toByteArray()));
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
            findPackages();
        } catch (IOException e) {
            throw new RpcException("Failed to open the jars of the game: " + e);
        }
        openedJars = jars;
    }

    /**
     * Finds what to import in the jars, since every version of the game adds packages.
     */
    private void findPackages() throws IOException {
        packagesByName = new HashMap<>();
        Set<JavaFileObject.Kind> kinds = Set.of(JavaFileObject.Kind.CLASS);
        for (JavaFileObject file : files.list(StandardLocation.CLASS_PATH, api.packageName(), kinds, true)) {
            String name = files.inferBinaryName(StandardLocation.CLASS_PATH, file);
            int dot = name.lastIndexOf('.');
            String simpleName = name.substring(dot + 1);
            boolean isTopLevel = !simpleName.contains("$") && SourceVersion.isIdentifier(simpleName);
            if (isTopLevel && api.notImported().stream().noneMatch(name::startsWith)) {
                packagesByName.computeIfAbsent(simpleName, key -> new TreeSet<>()).add(name.substring(0, dot));
            }
        }
        preferred = new TreeMap<>();
        packagesByName.forEach((simpleName, names) -> {
            // e.g. the Chest of org.bukkit.block, not the one of org.bukkit.block.data.type
            String parent = names.first();
            if (names.size() > 1 && names.stream().allMatch(name -> (name + ".").startsWith(parent + "."))) {
                preferred.put(simpleName, parent + "." + simpleName);
            }
        });
        preferred.putAll(api.preferred());
    }

    @Override
    public synchronized void close() {
        isClosed = true;
        closeJars();
    }

    private void closeJars() {
        openedJars = null;
        cache.clear();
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
        private final Classes classes;
        private final Map<String, byte[]> compiled;

        Loader(Classes classes, Map<String, byte[]> compiled) {
            super(classes.parent());
            this.classes = classes;
            this.compiled = compiled;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = compiled.get(name);
            if (bytes == null) {
                return classes.findElsewhere(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
