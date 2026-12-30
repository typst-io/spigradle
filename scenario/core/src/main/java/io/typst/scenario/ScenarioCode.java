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

package io.typst.scenario;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The code of a scenario, which is compiled in memory. The lines keep their numbers.
 */
final class ScenarioCode {
    private static final String IMPORTS = "import static io.typst.scenario.Scenario.*; import io.typst.scenario.*; ";
    private static final Pattern LEADING_IMPORTS =
            Pattern.compile("(?:\\s*+(?:import\\s[^;]*+;|//[^\\n]*+(?:\\n|$)|/\\*(?s:.*?)\\*/))*+");
    private static final Pattern PACKAGE = Pattern.compile("\\bpackage\\s[^;]*+;");
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s++main\\s*+\\(");
    // what looks like code in it isn't
    private static final Pattern TEXTS_AND_COMMENTS = Pattern.compile("//[^\\n]*+|/\\*(?s:.*?)\\*/|\"\"\"(?:[^\\\\\"]|\\\\(?s:.)|\"(?!\"\"))*+\"\"\""
            + "|\"(?:\\\\.|[^\"\\\\\\n])*+\"|'(?:\\\\.|[^'\\\\\\n])*+'");

    // opening the jars takes longer than to compile a scenario
    private static Javac javac;

    private final String fileName;
    private final String text;
    private final List<String> lines;
    private final String source;
    private final String className;
    private final Map<String, byte[]> classes = new LinkedHashMap<>();
    // null before it's compiled
    private Method main;

    /**
     * The code doesn't compile.
     *
     * @param line the first line with an error, or 0
     */
    static final class CompileException extends Exception {
        final int line;

        CompileException(int line, String message) {
            super(message);
            this.line = line;
        }
    }

    /**
     * @param fileName the class of a file without a class is named after it
     */
    ScenarioCode(String fileName, String code) {
        this.fileName = fileName;
        text = code;
        lines = code.lines().toList();
        source = complete(code);
        String name = fileName.replaceFirst("\\.java$", "").replaceAll("\\W", "_");
        className = name.isEmpty() || Character.isDigit(name.charAt(0)) ? "_" + name : name;
    }

    /**
     * Adds what may be left out: the imports of the SDK and {@code void main()}.
     */
    static String complete(String code) {
        String bare = TEXTS_AND_COMMENTS.matcher(code).replaceAll(match -> " ".repeat(match.end() - match.start()));
        if (MAIN.matcher(bare).find()) {
            Matcher declaration = PACKAGE.matcher(bare);
            int start = declaration.find() ? declaration.end() : 0;
            return code.substring(0, start) + IMPORTS + code.substring(start);
        }
        Matcher own = LEADING_IMPORTS.matcher(code);
        int start = own.lookingAt() ? own.end() : 0;
        return IMPORTS + code.substring(0, start) + "void main() throws Exception {" + code.substring(start) + "\n}";
    }

    boolean isSame(ScenarioCode other) {
        return fileName.equals(other.fileName) && text.equals(other.text);
    }

    /**
     * Whether nothing of it can be left in the process after it has run. It has to be compiled.
     */
    boolean leavesNothing() {
        return !Leftovers.arePossible(classes);
    }

    private static synchronized Javac openCompiler() throws CompileException {
        if (javac == null) {
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            if (compiler == null) {
                throw new CompileException(0, "This Java has no compiler: " + System.getProperty("java.home") + ". Use a JDK");
            }
            StandardJavaFileManager files = compiler.getStandardFileManager(null, Locale.ENGLISH, StandardCharsets.UTF_8);
            try {
                files.setLocation(StandardLocation.CLASS_PATH,
                        Stream.of(System.getProperty("java.class.path").split(File.pathSeparator)).map(File::new).toList());
            } catch (IOException e) {
                throw new CompileException(0, "The classes of the SDK can't be read: " + e);
            }
            javac = new Javac(compiler, files);
        }
        return javac;
    }

    /**
     * Compiles it unless it already is, and finds its {@code main}.
     */
    Method compile() throws CompileException {
        if (main != null) {
            return main;
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        CompileException[] error = new CompileException[1];
        Map<String, byte[]> compiled = openCompiler().compile(null, diagnostics, new Source(className, source),
                () -> error[0] = describe(diagnostics.getDiagnostics().stream()
                        .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR).toList()));
        if (compiled == null) {
            throw error[0];
        }
        classes.putAll(compiled);
        main = findMain();
        return main;
    }

    private CompileException describe(List<? extends Diagnostic<?>> errors) {
        StringBuilder text = new StringBuilder();
        int first = 0;
        for (Diagnostic<?> error : errors.subList(0, Math.min(errors.size(), 5))) {
            int line = (int) Math.clamp(error.getLineNumber(), 1, Math.max(1, lines.size()));
            String message = error.getMessage(Locale.ENGLISH);
            if (first == 0) {
                first = line;
                text.append(message);
            } else {
                text.append("\nline ").append(line).append(": ").append(message);
            }
            text.append("\n    ").append(line(line));
        }
        if (errors.size() > 5) {
            text.append("\nand ").append(errors.size() - 5).append(" more errors");
        }
        return new CompileException(first, text.toString());
    }

    private Method findMain() throws CompileException {
        ClassLoader loader = new ClassLoader(ScenarioCode.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] bytes = classes.get(name);
                if (bytes == null) {
                    throw new ClassNotFoundException(name);
                }
                return defineClass(name, bytes, 0, bytes.length);
            }
        };
        try {
            for (String name : classes.keySet()) {
                for (Method method : loader.loadClass(name).getDeclaredMethods()) {
                    Class<?>[] parameters = method.getParameterTypes();
                    if (method.getName().equals("main") && !method.isSynthetic()
                            && (parameters.length == 0 || parameters.length == 1 && parameters[0] == String[].class)) {
                        return method;
                    }
                }
            }
        } catch (ClassNotFoundException | LinkageError e) {
            throw new CompileException(0, "The compiled code can't be loaded: " + e);
        }
        throw new CompileException(0, "It has no main()");
    }

    static void run(Method main) throws Throwable {
        main.setAccessible(true);
        try {
            Object self = null;
            if (!Modifier.isStatic(main.getModifiers())) {
                var constructor = main.getDeclaringClass().getDeclaredConstructor();
                constructor.setAccessible(true);
                self = constructor.newInstance();
            }
            main.invoke(self, main.getParameterCount() == 0 ? new Object[0] : new Object[]{new String[0]});
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * The line of the scenario that the trace comes from, or 0.
     */
    int lineOf(StackTraceElement[] trace) {
        for (StackTraceElement frame : trace) {
            if (classes.containsKey(frame.getClassName()) && frame.getLineNumber() > 0) {
                return Math.min(frame.getLineNumber(), lines.size());
            }
        }
        return 0;
    }

    String line(int number) {
        return number < 1 || number > lines.size() ? "" : lines.get(number - 1).strip();
    }

    private static final class Source extends SimpleJavaFileObject {
        private final String content;

        Source(String className, String content) {
            super(URI.create("memory:///" + className + ".java"), Kind.SOURCE);
            this.content = content;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return content;
        }

        @Override
        public boolean isNameCompatible(String simpleName, Kind kind) {
            // a public class may have another name than the file
            return true;
        }
    }
}
