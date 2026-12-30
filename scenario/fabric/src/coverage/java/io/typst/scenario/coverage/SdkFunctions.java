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

import io.typst.scenario.coverage.ClientCoverage.Kind;
import io.typst.scenario.coverage.ClientCoverage.Target;

import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Follows the functions of the SDK into the mod, to what they use of the game: a function calls a method of the bridge by its
 * name, and the mod has a handler for it.
 * <p>
 * What the mod only uses with reflection ({@code Compat}) or in its mixins is missing.
 */
final class SdkFunctions {
    private static final String OWN = "io/typst/scenario/";
    private static final String CLIENT = OWN + "Client";
    private static final String MOD = OWN + "fabric/ScenarioMod";

    private final ClientCoverage coverage;
    private final Map<String, MemberRefEntry> handlers;

    SdkFunctions(ClientCoverage coverage) {
        this.coverage = coverage;
        this.handlers = findHandlers();
    }

    /**
     * What one function reaches.
     */
    private final class Trace {
        private final Set<String> visited = new HashSet<>();
        private final Set<String> texts = new HashSet<>();
        private final Set<Target> targets = new HashSet<>();

        void method(String owner, String name, String descriptor) {
            if (!owner.startsWith(OWN)) {
                add(Kind.METHOD, owner, name, descriptor);
                return;
            }
            if (!visited.add(owner + "." + name + descriptor)) {
                return;
            }
            ClassModel type = coverage.find(owner).orElseThrow(() -> new IllegalStateException(owner + " isn't in the classpath"));
            // runs when the class is used first
            type.methods().stream().filter(it -> it.methodName().equalsString("<clinit>")).findFirst().ifPresent(it -> {
                if (visited.add(owner + ".<clinit>()V")) {
                    code(it);
                }
            });
            Optional<MethodModel> method = type.methods().stream()
                    .filter(it -> it.methodName().equalsString(name) && it.methodType().equalsString(descriptor)).findFirst();
            if (method.isPresent()) {
                code(method.get());
            } else {
                type.superclass().ifPresent(parent -> method(parent.asInternalName(), name, descriptor));
            }
        }

        private void code(MethodModel method) {
            method.code().ifPresent(code -> code.forEach(this::element));
        }

        private void element(CodeElement element) {
            switch (element) {
                case InvokeInstruction call -> member(call.method());
                case FieldInstruction access -> field(access.field());
                case InvokeDynamicInstruction lambda -> handlesOf(lambda).forEach(this::member);
                case NewObjectInstruction created -> type(created.className());
                case TypeCheckInstruction check -> type(check.type());
                case ConstantInstruction constant when constant.constantValue() instanceof String text -> texts.add(text);
                case ConstantInstruction constant when constant.constantValue() instanceof ClassDesc type && type.isClassOrInterface() ->
                        add(Kind.CLASS, type.descriptorString().substring(1, type.descriptorString().length() - 1), "", "");
                default -> {
                    // doesn't use a class
                }
            }
        }

        private void member(MemberRefEntry member) {
            type(member.owner());
            method(member.owner().asInternalName(), member.name().stringValue(), member.type().stringValue());
        }

        private void field(MemberRefEntry field) {
            type(field.owner());
            add(Kind.FIELD, field.owner().asInternalName(), field.name().stringValue(), field.type().stringValue());
        }

        private void type(ClassEntry type) {
            if (!type.asInternalName().startsWith("[")) {
                add(Kind.CLASS, type.asInternalName(), "", "");
            }
        }

        private void add(Kind kind, String owner, String name, String descriptor) {
            coverage.findTarget(kind, owner, name, descriptor).ifPresent(targets::add);
        }
    }

    private static List<MemberRefEntry> handlesOf(InvokeDynamicInstruction lambda) {
        return lambda.invokedynamic().bootstrap().arguments().stream()
                .filter(MethodHandleEntry.class::isInstance)
                .map(it -> ((MethodHandleEntry) it).reference())
                // a method, not a field
                .filter(it -> it.type().stringValue().startsWith("("))
                .toList();
    }

    /**
     * {@code handlers.put("name", lambda)}
     */
    private Map<String, MemberRefEntry> findHandlers() {
        Map<String, MemberRefEntry> found = new HashMap<>();
        MethodModel start = coverage.find(MOD).orElseThrow().methods().stream()
                .filter(it -> it.methodName().equalsString("start")).findFirst().orElseThrow();
        String name = null;
        for (CodeElement element : start.code().orElseThrow()) {
            if (element instanceof ConstantInstruction constant && constant.constantValue() instanceof String text) {
                name = text;
            } else if (element instanceof InvokeDynamicInstruction lambda && name != null) {
                found.put(name, handlesOf(lambda).getFirst());
                name = null;
            }
        }
        if (!found.containsKey("java.execute")) {
            throw new IllegalStateException("The handlers of the mod weren't found, only " + found.keySet());
        }
        return found;
    }

    /**
     * What the functions of {@code Client} use, by their names, without {@code java}: that depends on the code.
     */
    Map<String, Set<Target>> targets() {
        Map<String, Set<Target>> functions = new LinkedHashMap<>();
        for (MethodModel function : coverage.find(CLIENT).orElseThrow().methods()) {
            if (!function.flags().has(AccessFlag.PUBLIC) || function.methodName().equalsString("java")) {
                continue;
            }
            Trace sdk = new Trace();
            sdk.method(CLIENT, function.methodName().stringValue(), function.methodType().stringValue());
            Trace mod = new Trace();
            sdk.texts.stream().map(handlers::get).filter(it -> it != null)
                    .forEach(it -> mod.method(it.owner().asInternalName(), it.name().stringValue(), it.type().stringValue()));
            functions.computeIfAbsent(function.methodName().stringValue(), key -> new HashSet<>()).addAll(mod.targets);
        }
        return functions;
    }
}
