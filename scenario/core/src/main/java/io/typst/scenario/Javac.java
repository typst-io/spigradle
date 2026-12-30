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

import com.sun.source.util.JavacTask;
import com.sun.tools.javac.api.JavacTaskPool;

import javax.tools.DiagnosticListener;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The compiler of Java, which compiles into the memory. It takes a tenth of the time if it remembers the classes that it has
 * read. Java only lets JShell do that, so the process has to be started with {@link #JVM_OPTION}. Without it, or with a Java
 * that has changed there, the compiler starts anew each time. The games have the same class in {@code scenario-bridge}.
 */
final class Javac {
    /**
     * It lets this class use {@link JavacTaskPool}.
     */
    static final String JVM_OPTION = "--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED";

    private static final List<String> OPTIONS = List.of(
            // the messages of exceptions have the names of the variables then
            "-g", "-proc:none", "-nowarn");

    private final JavaCompiler compiler;
    // always the same: what remembers the classes goes on writing into the first one
    private final Output output;
    // null if it isn't allowed
    private JavacTaskPool pool;

    /**
     * @param files the classes that the sources can use. It doesn't notice that one of them has changed
     */
    Javac(JavaCompiler compiler, StandardJavaFileManager files) {
        this.compiler = compiler;
        output = new Output(files);
        try {
            pool = new JavacTaskPool(1);
        } catch (LinkageError e) {
            pool = null;
        }
    }

    /**
     * @param otherOutput what isn't an error in the source, or null for the standard error
     * @param onError     is called if it doesn't compile, while the errors can still be described
     * @return the classes by their names, or null if it doesn't compile
     */
    synchronized Map<String, byte[]> compile(Writer otherOutput, DiagnosticListener<JavaFileObject> errors, JavaFileObject source,
                                             Runnable onError) {
        output.classes = new LinkedHashMap<>();
        if (!run(otherOutput, errors, source, onError)) {
            return null;
        }
        Map<String, byte[]> classes = new LinkedHashMap<>();
        output.classes.forEach((name, bytes) -> classes.put(name, bytes.toByteArray()));
        return classes;
    }

    private boolean run(Writer otherOutput, DiagnosticListener<JavaFileObject> errors, JavaFileObject source, Runnable onError) {
        if (pool != null) {
            try {
                return pool.getTask(otherOutput, output, errors, OPTIONS, null, List.of(source), task -> run(task, onError));
            } catch (LinkageError e) {
                pool = null;
            }
        }
        return run((JavacTask) compiler.getTask(otherOutput, output, errors, OPTIONS, null, List.of(source)), onError);
    }

    private static boolean run(JavacTask task, Runnable onError) {
        boolean isCompiled = task.call();
        if (!isCompiled) {
            onError.run();
        }
        return isCompiled;
    }

    private static final class Output extends ForwardingJavaFileManager<StandardJavaFileManager> {
        private Map<String, ByteArrayOutputStream> classes;

        Output(StandardJavaFileManager files) {
            super(files);
        }

        @Override
        public JavaFileObject getJavaFileForOutput(JavaFileManager.Location location, String className,
                                                   JavaFileObject.Kind kind, FileObject sibling) {
            return new SimpleJavaFileObject(URI.create("memory:///" + className.replace('.', '/') + kind.extension), kind) {
                @Override
                public OutputStream openOutputStream() {
                    return classes.computeIfAbsent(className, name -> new ByteArrayOutputStream());
                }
            };
        }
    }
}
