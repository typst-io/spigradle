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

package io.typst.scenario.coverage;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.AccessFlags;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Measures how much of the code of the client the functions of the SDK can access, without running the game.
 * <p>
 * The whole is every class that the client has and the server doesn't, with all its methods and fields, except what the
 * compiler has added. Something counts as accessed if a function uses it itself, not if the game does so because of it.
 */
public final class ClientCoverage {
    /**
     * How the code of {@code Client.java} gets to a class or a member.
     */
    enum Access {
        /**
         * By its name, or by the one of what it overrides. Protected members aren't, since only a class that extends theirs
         * can use them.
         */
        DIRECT,
        /**
         * A field that isn't accessible by its name, but a method that is returns it.
         */
        GETTER,
        /**
         * Only with {@code setAccessible}, or as a class without a name.
         */
        REFLECTION
    }

    /**
     * @param member the name with the descriptor, or an empty text for the class itself
     */
    record Target(String type, Kind kind, String member) {
    }

    enum Kind {
        CLASS, METHOD, FIELD
    }

    private final Map<String, ClassModel> game = new HashMap<>();
    private final Map<String, Optional<ClassModel>> others = new HashMap<>();
    private final Map<String, List<ClassModel>> subclasses = new HashMap<>();
    private final Set<String> clientOnly = new HashSet<>();
    private final String version;

    private ClientCoverage(Path clientJar, Path serverJar) throws IOException {
        try (ZipFile client = new ZipFile(clientJar.toFile()); ZipFile server = new ZipFile(serverJar.toFile())) {
            for (ZipEntry entry : Collections.list(client.entries())) {
                if (!entry.getName().endsWith(".class")) {
                    continue;
                }
                try (InputStream in = client.getInputStream(entry)) {
                    ClassModel type = ClassFile.of().parse(in.readAllBytes());
                    String name = type.thisClass().asInternalName();
                    game.put(name, type);
                    supertypeNames(type).forEach(parent -> subclasses.computeIfAbsent(parent, key -> new ArrayList<>()).add(type));
                    if (server.getEntry(entry.getName()) == null && !type.flags().has(AccessFlag.SYNTHETIC)) {
                        clientOnly.add(name);
                    }
                }
            }
            try (InputStream in = client.getInputStream(client.getEntry("version.json"))) {
                version = Pattern.compile("\"id\":\\s*\"([^\"]+)\"").matcher(new String(in.readAllBytes())).results()
                        .findFirst().orElseThrow().group(1);
            }
        }
    }

    /**
     * @param args the client.jar and the server.jar of Mojang, and the file to write the access of each member to
     */
    public static void main(String[] args) throws IOException {
        ClientCoverage coverage = new ClientCoverage(Path.of(args[0]), Path.of(args[1]));
        Map<Target, Access> all = coverage.accessOfAll();
        Map<String, Set<Target>> functions = new SdkFunctions(coverage).targets();
        print(coverage.version, all, functions);
        Path report = Path.of(args[2]);
        Files.createDirectories(report.getParent());
        Files.write(report, Stream.concat(Stream.of("java\tkind\tclass\tmember\tother functions"), all.entrySet().stream()
                .map(it -> String.join("\t", it.getValue().name(), it.getKey().kind().name(), it.getKey().type(), it.getKey().member(),
                        String.join(",", functions.keySet().stream().filter(name -> functions.get(name).contains(it.getKey())).toList())))
                .sorted()).toList());
        System.out.println("\nEach of them: " + report);
    }

    private static void print(String version, Map<Target, Access> all, Map<String, Set<Target>> functions) {
        System.out.println("The code that only the client of Minecraft " + version + " has\n");
        String row = "%-44s %16s %16s %16s%n";
        System.out.printf(row, "", "classes", "methods", "fields");
        System.out.printf(row, "all", count(all.keySet(), Kind.CLASS), count(all.keySet(), Kind.METHOD), count(all.keySet(), Kind.FIELD));
        functions.forEach((name, targets) -> print(row, name, all.keySet(), targets::contains));
        print(row, "all functions except java", all.keySet(), it -> functions.values().stream().anyMatch(targets -> targets.contains(it)));
        print(row, "java, by name", all.keySet(), it -> all.get(it) == Access.DIRECT);
        print(row, "java, by name or getter", all.keySet(), it -> all.get(it) != Access.REFLECTION);
        print(row, "java, only by reflection", all.keySet(), it -> all.get(it) == Access.REFLECTION);
        System.out.println("\njava, by name or getter, in each package\n");
        Map<String, List<Target>> packages = new TreeMap<>();
        all.keySet().forEach(it -> packages.computeIfAbsent(packageOf(it.type()), key -> new ArrayList<>()).add(it));
        packages.forEach((name, targets) -> print(row, name, targets, it -> all.get(it) != Access.REFLECTION));
    }

    private static void print(String row, String name, Collection<Target> all, Predicate<Target> isAccessed) {
        List<Target> accessed = all.stream().filter(isAccessed).toList();
        System.out.printf(row, Stream.concat(Stream.of(name), Stream.of(Kind.values()).map(kind -> {
            long total = count(all, kind);
            return total == 0 ? "-" : "%d (%.2f%%)".formatted(count(accessed, kind), 100.0 * count(accessed, kind) / total);
        })).toArray());
    }

    private static long count(Collection<Target> targets, Kind kind) {
        return targets.stream().filter(it -> it.kind() == kind).count();
    }

    /**
     * The first four parts, e.g. {@code net/minecraft/client/gui}.
     */
    private static String packageOf(String type) {
        String[] parts = type.split("/");
        return String.join("/", List.of(parts).subList(0, Math.min(4, parts.length - 1)));
    }

    private Map<Target, Access> accessOfAll() {
        Map<Target, Access> all = new HashMap<>();
        for (String name : clientOnly) {
            ClassModel type = game.get(name);
            all.put(new Target(name, Kind.CLASS, ""), isAccessible(type) ? Access.DIRECT : Access.REFLECTION);
            Set<String> returned = new HashSet<>();
            for (MethodModel method : type.methods()) {
                if (isWritten(method)) {
                    boolean isDirect = isAccessible(type, method);
                    all.put(targetOf(type, method), isDirect ? Access.DIRECT : Access.REFLECTION);
                    if (isDirect) {
                        returnedField(type, method).ifPresent(returned::add);
                    }
                }
            }
            for (FieldModel field : type.fields()) {
                if (!field.flags().has(AccessFlag.SYNTHETIC)) {
                    Target target = targetOf(type, field);
                    all.put(target, isInherited(type, field.flags()) ? Access.DIRECT
                            : returned.contains(target.member()) ? Access.GETTER : Access.REFLECTION);
                }
            }
        }
        return all;
    }

    /**
     * Not what the compiler has added.
     */
    private static boolean isWritten(MethodModel method) {
        return !method.flags().has(AccessFlag.SYNTHETIC) && !method.methodName().equalsString("<clinit>");
    }

    private static Target targetOf(ClassModel type, MethodModel method) {
        return new Target(type.thisClass().asInternalName(), Kind.METHOD, signature(method));
    }

    private static Target targetOf(ClassModel type, FieldModel field) {
        return new Target(type.thisClass().asInternalName(), Kind.FIELD, field.fieldName() + " " + field.fieldType());
    }

    private static String signature(MethodModel method) {
        return method.methodName().stringValue() + method.methodType().stringValue();
    }

    private static List<String> supertypeNames(ClassModel type) {
        return Stream.concat(type.superclass().stream(), type.interfaces().stream()).map(ClassEntry::asInternalName).toList();
    }

    private List<ClassModel> supertypes(ClassModel type) {
        return supertypeNames(type).stream().map(this::find).flatMap(Optional::stream).toList();
    }

    /**
     * Also the classes of Java, the libraries, the mod and the SDK, which are in the classpath.
     */
    Optional<ClassModel> find(String name) {
        ClassModel type = game.get(name);
        return type != null ? Optional.of(type) : others.computeIfAbsent(name, key -> {
            try (InputStream in = ClassLoader.getSystemResourceAsStream(key + ".class")) {
                return in == null ? Optional.empty() : Optional.of(ClassFile.of().parse(in.readAllBytes()));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /**
     * Whether another package can name the class. A class without a name has no outer class.
     */
    private boolean isAccessible(ClassModel type) {
        Optional<InnerClassInfo> inner = type.findAttribute(Attributes.innerClasses()).stream()
                .flatMap(it -> it.classes().stream())
                .filter(it -> it.innerClass().asInternalName().equals(type.thisClass().asInternalName()))
                .findFirst();
        if (inner.isEmpty()) {
            return type.flags().has(AccessFlag.PUBLIC);
        }
        return inner.get().has(AccessFlag.PUBLIC) && inner.get().outerClass()
                .flatMap(outer -> find(outer.asInternalName())).filter(this::isAccessible).isPresent();
    }

    private boolean isAccessible(ClassModel type, MethodModel method) {
        AccessFlags flags = method.flags();
        if (!flags.has(AccessFlag.PUBLIC)) {
            return false;
        }
        if (method.methodName().equalsString("<init>")) {
            return isAccessible(type);
        }
        return isInherited(type, flags) || !flags.has(AccessFlag.STATIC) && isOverriding(type, type, method);
    }

    /**
     * Whether a public member can be used through its class, or through one that extends it.
     */
    private boolean isInherited(ClassModel type, AccessFlags flags) {
        return flags.has(AccessFlag.PUBLIC) && (isAccessible(type)
                || subclasses.getOrDefault(type.thisClass().asInternalName(), List.of()).stream().anyMatch(it -> isInherited(it, flags)));
    }

    /**
     * Whether the method can be called through an accessible class or interface that declares it.
     */
    private boolean isOverriding(ClassModel type, ClassModel current, MethodModel method) {
        for (ClassModel parent : supertypes(current)) {
            for (MethodModel overridden : parent.methods()) {
                if (overridden.methodName().equalsString(method.methodName().stringValue())
                        && overridden.flags().has(AccessFlag.PUBLIC) && !overridden.flags().has(AccessFlag.STATIC)
                        && isAccessible(parent)
                        && (signature(overridden).equals(signature(method)) || hasBridge(type, signature(overridden)))) {
                    return true;
                }
            }
            if (isOverriding(type, parent, method)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The compiler adds one if the types of the overridden method are others, e.g. because of its generics.
     */
    private static boolean hasBridge(ClassModel type, String signature) {
        return type.methods().stream().anyMatch(it -> it.flags().has(AccessFlag.BRIDGE) && signature(it).equals(signature));
    }

    /**
     * The field that the method returns, if it does nothing else.
     */
    private static Optional<String> returnedField(ClassModel type, MethodModel method) {
        List<Instruction> code = method.code().stream().flatMap(it -> it.elementStream())
                .filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
        if (method.methodTypeSymbol().parameterCount() == 0 && code.size() >= 2 && code.size() <= 3
                && code.get(code.size() - 2) instanceof FieldInstruction read
                && (read.opcode() == Opcode.GETFIELD || read.opcode() == Opcode.GETSTATIC)
                && read.owner().asInternalName().equals(type.thisClass().asInternalName())) {
            return Optional.of(read.name() + " " + read.type());
        }
        return Optional.empty();
    }

    /**
     * Where the member that a code uses is declared, if only the client has it.
     */
    Optional<Target> findTarget(Kind kind, String owner, String name, String descriptor) {
        ClassModel type = find(owner).orElse(null);
        if (type == null) {
            return Optional.empty();
        }
        Optional<Target> own = kind == Kind.CLASS ? Optional.of(new Target(owner, kind, ""))
                : kind == Kind.METHOD
                ? type.methods().stream().filter(it -> signature(it).equals(name + descriptor)).findFirst().map(it -> targetOf(type, it))
                : type.fields().stream().filter(it -> it.fieldName().equalsString(name) && it.fieldType().equalsString(descriptor))
                .findFirst().map(it -> targetOf(type, it));
        if (own.isPresent()) {
            return own.filter(it -> clientOnly.contains(owner));
        }
        return supertypeNames(type).stream().map(parent -> findTarget(kind, parent, name, descriptor))
                .flatMap(Optional::stream).findFirst();
    }
}
