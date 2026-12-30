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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** The previewed function: finds it, makes up its arguments and calls it, trying other arguments when it throws. */
final class TargetFunction {
    /** What the IDE knows about a parameter from the source. */
    static final class ParameterInfo {
        final String name;
        final boolean nullable;
        /** Source text of the default value, or null when there is none. */
        final String defaultText;

        ParameterInfo(String name, boolean nullable, String defaultText) {
            this.name = name;
            this.nullable = nullable;
            this.defaultText = defaultText;
        }
    }

    /** One call. The arguments are listed even when it failed. */
    static final class Attempt {
        final Argument arguments = new Argument("", "", "");
        final List<String> notes = new ArrayList<String>();
        Object result;
        Throwable failure;
        private Set<String> constructed = Collections.emptySet();
    }

    private static final int MAX_ATTEMPTS = 120;
    private static final long MAX_NANOS = 15_000_000_000L;

    private final Environment environment;
    private final Mocks mocks;
    private final String className;
    private final String methodName;
    private final String descriptor;
    private final List<ParameterInfo> parameters;

    /** Tokens chosen by the user, by argument path. */
    final Map<String, String> edits = new TreeMap<String, String>();

    TargetFunction(Environment environment, String className, String methodName, String descriptor, List<ParameterInfo> parameters) {
        this.environment = environment;
        this.mocks = new Mocks(environment.loader);
        this.className = className;
        this.methodName = methodName;
        this.descriptor = descriptor;
        this.parameters = parameters;
    }

    /**
     * Calls the function. When it throws, first replaces the made-up services the exception came from by mocks, then
     * tries other values one at a time.
     *
     * @param dropInvalid whether to go on without edits that do not fit, rather than to fail
     */
    Attempt call(boolean dropInvalid) {
        Map<String, String> adjustments = new LinkedHashMap<String, String>();
        Set<String> mocked = new LinkedHashSet<String>();
        List<String> reasons = new ArrayList<String>();
        Attempt first = attempt(adjustments, mocked);
        while (dropInvalid && first.failure instanceof ValueFactory.InvalidEdit) {
            // Entered for an earlier version of the code.
            ValueFactory.InvalidEdit invalid = (ValueFactory.InvalidEdit) first.failure;
            if (edits.remove(invalid.path) == null) break;
            reasons.add("Dropped a value that does not fit any more: " + invalid.getMessage());
            first = attempt(adjustments, mocked);
        }
        Attempt current = first;
        Set<String> seen = new HashSet<String>();
        long deadline = System.nanoTime() + MAX_NANOS;
        int attempts = 1;

        search:
        while (current.failure != null && !(current.failure instanceof ValueFactory.InvalidEdit)) {
            seen.add(place(current.failure));
            String service = failedService(current);
            if (service != null && mocked.add(service)) {
                reasons.add(simpleName(service) + " is a mock, because it threw " + PreviewSession.describe(current.failure));
                current = attempt(adjustments, mocked);
                if (++attempts > MAX_ATTEMPTS || System.nanoTime() > deadline) break;
                continue;
            }
            // A change that makes the view open wins; otherwise go on from the first one that fails somewhere else.
            Attempt elsewhere = null;
            Map<String, String> elsewhereAdjustments = null;
            String elsewhereReason = null;
            List<Argument> candidates = new ArrayList<Argument>();
            current.arguments.collect(candidates);
            for (Argument argument : candidates) {
                if (edits.containsKey(argument.path) || adjustments.containsKey(argument.path)) continue;
                for (String token : argument.alternatives) {
                    if (++attempts > MAX_ATTEMPTS || System.nanoTime() > deadline) break search;
                    Map<String, String> changed = new LinkedHashMap<String, String>(adjustments);
                    changed.put(argument.path, token);
                    Attempt next = attempt(changed, mocked);
                    String reason = argument.path + " = " + Argument.display(token) + ", because " + argument.value + " threw " + PreviewSession.describe(current.failure);
                    if (next.failure == null) {
                        reasons.add(reason);
                        current = next;
                        break search;
                    }
                    if (seen.add(place(next.failure)) && elsewhere == null) {
                        elsewhere = next;
                        elsewhereAdjustments = changed;
                        elsewhereReason = reason;
                    }
                }
            }
            if (elsewhere == null) break;
            reasons.add(elsewhereReason);
            adjustments = elsewhereAdjustments;
            current = elsewhere;
        }
        // The first failure is about the plain sample values, which is easier to understand than the last one tried.
        if (current.failure != null) {
            if (current != first) {
                first.notes.addAll(reasons);
                for (String note : current.notes) if (!first.notes.contains(note)) first.notes.add(note);
                first.notes.add("Still failed after that: " + PreviewSession.describe(current.failure) + " at " + firstUserFrame(current.failure));
            }
            return first;
        }
        current.notes.addAll(0, reasons);
        return current;
    }

    private Attempt attempt(Map<String, String> adjustments, Set<String> mocked) {
        Attempt attempt = new Attempt();
        ValueFactory factory = new ValueFactory(environment, mocks, edits, adjustments, mocked);
        try {
            attempt.result = invoke(factory, attempt.arguments);
        } catch (VirtualMachineError e) {
            if (!(e instanceof StackOverflowError)) throw e;
            attempt.failure = e;
        } catch (Throwable t) {
            attempt.failure = t;
        }
        attempt.constructed = factory.constructed;
        attempt.notes.addAll(factory.notes);
        return attempt;
    }

    private Object invoke(ValueFactory factory, Argument root) throws Throwable {
        Class<?> type = Class.forName(className, true, environment.loader);
        Method method = find(type);
        method.setAccessible(true);
        Type[] types = method.getGenericParameterTypes();
        Class<?>[] raw = method.getParameterTypes();
        if (types.length != raw.length) types = raw;

        Object[] arguments = new Object[raw.length];
        int extension = 0;
        boolean useDefaults = false;
        int[] masks = new int[0];
        Method withDefaults = null;
        for (ParameterInfo p : parameters) if (p.defaultText != null) useDefaults = true;
        if (useDefaults) {
            // The bits of the default arguments do not count the receiver of an extension function.
            extension = parameters.get(0).name.startsWith("$this$") ? 1 : 0;
            masks = new int[ValueFactory.masks(raw.length - extension)];
            withDefaults = findDefaults(method, masks.length);
        }
        for (int i = 0; i < raw.length; i++) {
            ParameterInfo info = i < parameters.size() ? parameters.get(i) : new ParameterInfo("arg" + i, false, null);
            String name = info.name.startsWith("$this$") ? "receiver" : info.name;
            Type resolved = Types.resolve(types[i], Collections.<java.lang.reflect.TypeVariable<?>, Type>emptyMap());
            if (withDefaults != null && info.defaultText != null && !factory.isEdited(name)) {
                factory.defaultParameter(resolved, name, info.defaultText, info.nullable, root);
                arguments[i] = Types.zero(raw[i]);
                masks[(i - extension) / 32] |= 1 << ((i - extension) % 32);
            } else {
                arguments[i] = factory.parameter(resolved, name, info.nullable, root);
            }
        }
        boolean isStatic = Modifier.isStatic(method.getModifiers());
        Object receiver = isStatic ? null : receiver(factory, type, root);
        try {
            Object result;
            if (withDefaults == null) {
                result = method.invoke(receiver, arguments);
            } else {
                List<Object> all = new ArrayList<Object>();
                if (!isStatic) all.add(receiver);
                all.addAll(Arrays.asList(arguments));
                for (int mask : masks) all.add(mask);
                all.add(null);
                withDefaults.setAccessible(true);
                result = withDefaults.invoke(null, all.toArray());
            }
            if (Reflect.isA(result, PreviewSession.PAGE_LAYOUT)) result = Reflect.invoke(result, "toView", 1);
            if (!Reflect.isA(result, PreviewSession.CHEST_VIEW)) {
                String actual = result == null ? "null" : result.getClass().getName();
                throw new IllegalStateException(className + "." + methodName + " returned " + actual + ", expected a ChestView");
            }
            return result;
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private Object receiver(ValueFactory factory, Class<?> type, Argument root) throws Throwable {
        Object receiver = Reflect.staticField(type, "INSTANCE");
        if (type.isInstance(receiver)) return receiver;
        if (className.endsWith("$Companion")) {
            Class<?> outer = Reflect.load(environment.loader, className.substring(0, className.length() - "$Companion".length()));
            receiver = outer == null ? null : Reflect.staticField(outer, "Companion");
            if (receiver != null) return receiver;
        }
        return factory.receiver(type, root);
    }

    private Method find(Class<?> type) throws NoSuchMethodException {
        Method sameCount = null;
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(methodName) || m.isSynthetic()) continue;
                if (descriptor != null && descriptor.equals(descriptor(m))) return m;
                if (m.getParameterTypes().length == parameters.size() && sameCount == null) sameCount = m;
            }
        }
        if (sameCount != null) return sameCount;
        throw new NoSuchMethodException(className + "." + methodName + " with " + parameters.size()
                + " parameters was not found; build the project and try again");
    }

    /** Kotlin compiles `fun view(page: Int = 1)` to `view` and a static `view$default` that takes the bit masks. */
    private Method findDefaults(Method method, int masks) {
        List<Class<?>> expected = new ArrayList<Class<?>>();
        if (!Modifier.isStatic(method.getModifiers())) expected.add(method.getDeclaringClass());
        expected.addAll(Arrays.asList(method.getParameterTypes()));
        for (int i = 0; i < masks; i++) expected.add(int.class);
        expected.add(Object.class);
        for (Method m : method.getDeclaringClass().getDeclaredMethods()) {
            if (m.getName().equals(method.getName() + "$default") && Arrays.asList(m.getParameterTypes()).equals(expected)) return m;
        }
        return null;
    }

    static String descriptor(Method method) {
        StringBuilder out = new StringBuilder("(");
        for (Class<?> p : method.getParameterTypes()) out.append(descriptor(p));
        return out.append(')').append(descriptor(method.getReturnType())).toString();
    }

    private static String descriptor(Class<?> type) {
        if (type == void.class) return "V";
        // The name of an array class is its descriptor.
        String array = java.lang.reflect.Array.newInstance(type, 0).getClass().getName().substring(1);
        return array.replace('.', '/');
    }

    // region failures

    /** Where the user's code failed. */
    private String place(Throwable failure) {
        Throwable root = root(failure);
        StackTraceElement[] trace = root.getStackTrace();
        for (StackTraceElement frame : trace) {
            if (isUserFrame(frame)) return root.getClass().getName() + " " + frame.getClassName() + ":" + frame.getLineNumber();
        }
        return root.getClass().getName() + " " + root.getMessage();
    }

    private String firstUserFrame(Throwable failure) {
        for (StackTraceElement frame : root(failure).getStackTrace()) if (isUserFrame(frame)) return frame.toString();
        return "an unknown place";
    }

    /** The made-up service the exception came out of, or null when it came from the view itself. */
    private String failedService(Attempt attempt) {
        String own = outermost(className);
        for (StackTraceElement frame : root(attempt.failure).getStackTrace()) {
            String owner = outermost(frame.getClassName());
            if (owner.equals(own)) return null;
            for (String constructed : attempt.constructed) {
                if (!owner.equals(outermost(constructed)) || !frame.getClassName().startsWith(constructed)) continue;
                Class<?> type = Reflect.load(environment.loader, constructed);
                if (type != null && !Types.isData(type) && mocks.canMock(type)) return constructed;
            }
        }
        return null;
    }

    private boolean isUserFrame(StackTraceElement frame) {
        String name = frame.getClassName();
        if (name.startsWith("java.") || name.startsWith("jdk.") || name.startsWith("sun.") || name.startsWith("kotlin.")) return false;
        Class<?> type = Reflect.load(environment.loader, name);
        return type != null && Types.isUserCode(type);
    }

    static Throwable root(Throwable failure) {
        Throwable root = failure;
        for (int i = 0; i < 16 && root.getCause() != null && root.getCause() != root; i++) root = root.getCause();
        return root;
    }

    private static String outermost(String name) {
        int nested = name.indexOf('$');
        return nested < 0 ? name : name.substring(0, nested);
    }

    private static String simpleName(String name) {
        return name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('$')) + 1);
    }

    // endregion
}
