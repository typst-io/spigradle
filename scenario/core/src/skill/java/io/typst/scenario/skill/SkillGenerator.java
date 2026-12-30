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

package io.typst.scenario.skill;

import com.sun.source.doctree.DocCommentTree;
import com.sun.source.doctree.DocTree;
import com.sun.source.doctree.LinkTree;
import com.sun.source.doctree.LiteralTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.DocTrees;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;

import javax.lang.model.element.Modifier;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Writes the functions of the SDK, with the comments in its code, into the skill for the AI tools.
 */
public final class SkillGenerator {
    private SkillGenerator() {
    }

    /**
     * @param args the template, the directory with the code of the SDK, the names for a Minecraft version, and the output
     */
    public static void main(String[] args) throws IOException {
        Path code = Path.of(args[1]);
        String skill = Files.readString(Path.of(args[0]))
                .replace("{{scenario}}", functions(code.resolve("Scenario.java"), ""))
                .replace("{{client}}", functions(code.resolve("Client.java"), "client(\"alice\")."))
                .replace("{{server}}", functions(code.resolve("Server.java"), "server()."))
                .replace("{{names}}", Files.readString(Path.of(args[2])).strip());
        if (skill.contains("{{")) {
            throw new IllegalStateException("Unknown placeholder: " + skill.substring(skill.indexOf("{{")).lines().findFirst().orElseThrow());
        }
        Path output = Path.of(args[3]);
        Files.createDirectories(output.getParent());
        Files.writeString(output, skill);
    }

    /**
     * @param owner put before the name: the AI calls a function without its object otherwise
     */
    private static String functions(Path file, String owner) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(null, files, null, null, null, files.getJavaFileObjects(file));
            CompilationUnitTree unit = task.parse().iterator().next();
            DocTrees docs = DocTrees.instance(task);
            ClassTree type = (ClassTree) unit.getTypeDecls().getFirst();
            return type.getMembers().stream()
                    .filter(member -> member instanceof MethodTree method && isFunction(method))
                    .map(member -> describe((MethodTree) member, owner, docs.getDocCommentTree(new TreePath(new TreePath(new TreePath(unit), type), member))))
                    .collect(Collectors.joining("\n"));
        }
    }

    private static boolean isFunction(MethodTree method) {
        return method.getModifiers().getFlags().contains(Modifier.PUBLIC) && method.getReturnType() != null;
    }

    private static String describe(MethodTree method, String owner, DocCommentTree doc) {
        if (doc == null) {
            throw new IllegalStateException(method.getName() + " has no comment");
        }
        String parameters = method.getParameters().stream()
                // it has the type of an array otherwise
                .map(it -> it.toString().contains("...") ? it.toString() : it.getType() + " " + it.getName()).collect(Collectors.joining(", "));
        return method.getReturnType() + " " + owner + method.getName() + "(" + parameters + ")\n    // " + text(doc.getFullBody());
    }

    private static String text(List<? extends DocTree> parts) {
        return parts.stream().map(part -> switch (part) {
            case LiteralTree literal -> literal.getBody().getBody();
            case LinkTree link -> link.getReference().getSignature().replace("#", "") + "()";
            default -> part.toString();
        }).collect(Collectors.joining()).replaceAll("\\s+", " ");
    }
}
