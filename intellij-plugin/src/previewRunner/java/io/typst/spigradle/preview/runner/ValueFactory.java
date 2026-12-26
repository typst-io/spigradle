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

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Makes up arguments for a view function and for the constructor of its class.
 *
 * <p>Real code draws the better picture, so a value comes from the first of these that works: a default the author wrote
 * (Kotlin default arguments), the running MockBukkit server, a sample literal or enum constant, the type's own
 * constructor with arguments made the same way, and last a mock that makes up what its methods return when they are
 * called. Every value is recorded as an {@link Argument}, whose path can be used to replace it.
 */
final class ValueFactory {
    /** The user's replacement for a value does not fit; trying other values would not help. */
    static final class InvalidEdit extends IllegalArgumentException {
        final String path;

        InvalidEdit(String path, String reason) {
            super(path + ": " + reason);
            this.path = path;
        }
    }

    private static final int MAX_DEPTH = 8;
    private static final int MAX_NESTED_CALLS = 48;
    private static final int MAX_CHOICES = 64;
    private static final int MAX_LISTED_ELEMENTS = 20;

    private static final class Context {
        final List<Class<?>> building;
        final int depth;
        final int collections;
        final int index;

        Context(List<Class<?>> building, int depth, int collections, int index) {
            this.building = building;
            this.depth = depth;
            this.collections = collections;
            this.index = index;
        }

        Context inside(Class<?> type) {
            List<Class<?>> all = new ArrayList<Class<?>>(building);
            all.add(type);
            return new Context(all, depth + 1, collections, index);
        }

        Context element(int index) {
            return new Context(building, depth + 1, collections + 1, index);
        }
    }

    private static final Context ROOT = new Context(Collections.<Class<?>>emptyList(), 0, 0, 0);

    private final Environment environment;
    private final Mocks mocks;
    private final Map<String, String> edits;
    private final Map<String, String> adjustments;
    private final Set<String> mocked;
    /** Services are the same object wherever they are asked for, as a plugin would wire them. */
    private final Map<Class<?>, Object> shared = new HashMap<Class<?>, Object>();
    private int nestedCalls;

    /** Classes whose own constructor ran, by name. */
    final Set<String> constructed = new HashSet<String>();
    final Set<String> notes = new LinkedHashSet<String>();

    /**
     * @param edits       tokens the user chose, by argument path
     * @param adjustments tokens found by trying, by argument path
     * @param mocked      classes to mock although they could be constructed
     */
    ValueFactory(Environment environment, Mocks mocks, Map<String, String> edits, Map<String, String> adjustments, Set<String> mocked) {
        this.environment = environment;
        this.mocks = mocks;
        this.edits = edits;
        this.adjustments = adjustments;
        this.mocked = mocked;
    }

    // region entry points

    /** The object to call an instance method on. */
    Object receiver(Class<?> type, Argument root) throws Throwable {
        Argument node = root.child("this", "this", Types.name(type));
        Object plugin = pluginDelegate(type);
        if (Types.isAbstract(type) || plugin != null) {
            // Its own code runs; only what is missing around it is made up.
            node.value = "partial mock";
            return mocks.mockito(type, new Answer(type, node, ROOT.inside(type), plugin, true));
        }
        node.value = Types.name(type);
        return construct(type, type, node, ROOT);
    }

    Object parameter(Type type, String name, boolean nullable, Argument root) throws Throwable {
        Argument node = root.child(name, name, Types.name(type));
        if (nullable && token(name) == null) {
            describeShape(node, Types.raw(type));
            node.value = "null";
            node.alternatives = present(Types.raw(type), name, node);
            addChoice(node, Argument.NULL);
            return null;
        }
        Object value = create(type, name, node, ROOT);
        if (nullable) addChoice(node, Argument.NULL);
        return value;
    }

    /** Lists a parameter that keeps the default value written in the source. */
    void defaultParameter(Type type, String name, String defaultText, boolean nullable, Argument root) {
        Argument node = root.child(name, name, Types.name(type));
        describeShape(node, Types.raw(type));
        node.alternatives = Collections.emptyList();
        node.value = defaultText;
        node.source = Argument.DEFAULT;
        if (nullable) addChoice(node, Argument.NULL);
    }

    boolean isEdited(String path) {
        return edits.containsKey(path) || hasTokenBelow(path);
    }

    // endregion

    private String token(String path) {
        String edit = edits.get(path);
        return edit != null ? edit : adjustments.get(path);
    }

    private boolean hasTokenBelow(String path) {
        return hasBelow(edits, path) || hasBelow(adjustments, path);
    }

    private static boolean hasBelow(Map<String, String> tokens, String path) {
        for (String key : tokens.keySet()) {
            if (key.length() > path.length() && key.startsWith(path) && ".[(".indexOf(key.charAt(path.length())) >= 0) return true;
        }
        return false;
    }

    private static void addChoice(Argument node, String token) {
        if (node.choices.contains(token)) return;
        List<String> choices = new ArrayList<String>(node.choices);
        choices.add(token);
        node.choices = choices;
    }

    /** Tokens for a value that is null now, in case the view needs one. */
    private static List<String> present(Class<?> raw, String name, Argument node) {
        if (Scalars.isScalar(raw)) return Argument.literals(Scalars.candidates(raw, name, 0).subList(0, 1));
        if (isItemStack(raw)) return Argument.literals(Scalars.MATERIALS.subList(0, 1));
        if (raw.isArray() || isContainer(raw)) return Argument.literals(Arrays.asList("3", "0"));
        List<String> tokens = new ArrayList<String>(node.choices);
        tokens.remove(Argument.NULL);
        return tokens;
    }

    /** What the user can enter for a type, whatever its value is now. */
    private void describeShape(Argument node, Class<?> raw) {
        if (Types.box(raw) == Boolean.class) {
            node.choices = Arrays.asList(Argument.literal("true"), Argument.literal("false"));
        } else if (raw.isEnum()) {
            describeChoices(node, enumNames(raw));
        } else if (Scalars.isScalar(raw) || raw == Object.class || isItemStack(raw) || raw.isArray() || isContainer(raw)) {
            node.text = true;
        } else if (Types.isAbstract(raw)) {
            List<String> names = new ArrayList<String>(Types.constants(raw).keySet());
            for (Class<?> c : Types.subclasses(raw)) names.add(Types.name(c));
            describeChoices(node, names);
            if (mocks.canMock(raw)) addChoice(node, Argument.MOCK);
        } else {
            // Only a server can construct the main class of a plugin.
            if (pluginDelegate(raw) == null) addChoice(node, Argument.REAL);
            if (mocks.canMock(raw)) addChoice(node, Argument.MOCK);
        }
    }

    private static void describeChoices(Argument node, List<String> names) {
        if (names.size() > MAX_CHOICES) {
            node.text = true;
            return;
        }
        node.choices = Argument.literals(names);
    }

    private static List<String> enumNames(Class<?> type) {
        List<String> names = new ArrayList<String>();
        for (Object constant : type.getEnumConstants()) names.add(((Enum<?>) constant).name());
        return names;
    }

    private static boolean isItemStack(Class<?> type) {
        return type.getName().equals("org.bukkit.inventory.ItemStack");
    }

    /** Creates the value of {@code node}, which is already part of the tree. {@code name} hints at what the value means. */
    private Object create(Type type, String name, Argument node, Context context) throws Throwable {
        Class<?> raw = Types.raw(type);
        String token = token(node.path);
        if (edits.containsKey(node.path)) node.source = Argument.EDITED;
        else if (token != null) node.source = Argument.ADJUSTED;
        describeShape(node, raw);
        if (Argument.NULL.equals(token) && !raw.isPrimitive()) {
            node.value = "null";
            addChoice(node, Argument.NULL);
            return null;
        }
        if (nestedCalls >= MAX_NESTED_CALLS) {
            node.value = "null";
            return Types.zero(raw);
        }
        nestedCalls++;
        try {
            if (Scalars.isScalar(raw)) return scalar(raw, name, node, token, context);
            if (raw == Object.class) return scalar(String.class, name, node, token, context);
            if (raw.isEnum()) return enumConstant(raw, node, token, context);
            if (isItemStack(raw)) return itemStack(raw, node, token, context);
            if (raw.isArray() || isContainer(raw)) return container(type, raw, name, node, token, context);
            Object known = token == null ? environment.known(raw) : null;
            if (known != null) {
                node.value = Types.name(known.getClass());
                node.choices = Collections.emptyList();
                return known;
            }
            boolean shareable = token == null && type instanceof Class && context.collections == 0 && !Types.isData(raw)
                    && !(Types.isAbstract(raw) && !Types.subclasses(raw).isEmpty());
            if (shareable && shared.containsKey(raw)) {
                node.value = "same " + Types.name(raw);
                node.choices = Collections.emptyList();
                return shared.get(raw);
            }
            Object value = object(type, raw, node, token, context);
            if (shareable && value != null) shared.put(raw, value);
            return value;
        } finally {
            nestedCalls--;
        }
    }

    // region values written as text

    private Object scalar(Class<?> raw, String name, Argument node, String token, Context context) {
        List<String> candidates = Scalars.candidates(raw, name, context.index);
        String literal = Argument.literalOf(token);
        node.value = literal != null ? literal : candidates.get(0);
        if (token == null) node.alternatives = Argument.literals(candidates.subList(1, candidates.size()));
        try {
            return Scalars.parse(raw, node.value);
        } catch (IllegalArgumentException e) {
            throw new InvalidEdit(node.path, e.getMessage());
        }
    }

    private Object enumConstant(Class<?> raw, Argument node, String token, Context context) {
        List<String> names = enumNames(raw);
        if (names.isEmpty()) {
            node.value = "null";
            return null;
        }
        String literal = Argument.literalOf(token);
        if (literal == null) {
            literal = names.get(context.index % names.size());
            if (raw.getName().equals("org.bukkit.Material")) {
                String sample = Scalars.MATERIALS.get(context.index % Scalars.MATERIALS.size());
                if (names.contains(sample)) literal = sample;
            } else if (names.size() <= MAX_CHOICES) {
                List<String> others = new ArrayList<String>(names);
                others.remove(literal);
                node.alternatives = Argument.literals(others);
            }
        }
        node.value = literal;
        for (Object constant : raw.getEnumConstants()) {
            if (((Enum<?>) constant).name().equalsIgnoreCase(literal.trim())) return constant;
        }
        throw new InvalidEdit(node.path, Scalars.invalid(raw, literal).getMessage());
    }

    private Object itemStack(Class<?> raw, Argument node, String token, Context context) throws Throwable {
        String literal = Argument.literalOf(token);
        node.value = literal != null ? literal : Scalars.MATERIALS.get(context.index % Scalars.MATERIALS.size());
        Class<?> materialType = Class.forName("org.bukkit.Material", true, environment.loader);
        Object material = Reflect.callStatic(materialType, "matchMaterial", node.value.trim());
        if (material == null) throw new InvalidEdit(node.path, "\"" + node.value + "\" is not a material");
        return Reflect.construct(raw, material);
    }

    // endregion

    // region collections and other holders

    private static boolean isContainer(Class<?> raw) {
        if (raw == Iterable.class) return true;
        if (!raw.getName().startsWith("java.util.") || raw == java.util.Properties.class) return false;
        return Iterable.class.isAssignableFrom(raw) || Map.class.isAssignableFrom(raw) || raw == Iterator.class
                || raw == Stream.class || raw == Optional.class || raw.isAssignableFrom(CompletableFuture.class);
    }

    private Object container(Type type, Class<?> raw, String name, Argument node, String token, Context context) throws Throwable {
        if (raw == Optional.class || raw.isAssignableFrom(CompletableFuture.class) && !raw.isArray()) {
            Type valueType = Types.argument(type, raw, 0);
            node.text = false;
            node.value = Types.name(raw);
            Object value = create(valueType, name, node.child(node.path + ".value", "value", Types.name(valueType)), context);
            return raw == Optional.class ? Optional.ofNullable(value) : CompletableFuture.completedFuture(value);
        }
        if (raw.isArray()) {
            Class<?> component = raw.getComponentType();
            List<Object> elements = elements(component, name, node, token, context);
            Object array = Array.newInstance(component, elements.size());
            for (int i = 0; i < elements.size(); i++) Array.set(array, i, elements.get(i));
            return array;
        }
        if (Map.class.isAssignableFrom(raw)) return map(type, raw, name, node, token, context);
        Type elementType = Types.argument(type, raw == Iterator.class ? Iterator.class : raw == Stream.class ? Stream.class : Iterable.class, 0);
        List<Object> elements = elements(elementType, name, node, token, context);
        if (raw == Iterator.class) return elements.iterator();
        if (raw == Stream.class) return elements.stream();
        if (raw.isAssignableFrom(ArrayList.class)) return elements;
        if (raw.isAssignableFrom(LinkedHashSet.class)) return new LinkedHashSet<Object>(elements);
        if (raw.isAssignableFrom(TreeSet.class)) return new TreeSet<Object>(elements);
        if (raw.isAssignableFrom(ArrayDeque.class)) return new ArrayDeque<Object>(elements);
        Object collection = Reflect.construct(raw);
        for (Object element : elements) Reflect.invoke(collection, "add", element);
        return collection;
    }

    private Object map(Type type, Class<?> raw, String name, Argument node, String token, Context context) throws Throwable {
        Type keyType = Types.argument(type, Map.class, 0);
        Type valueType = Types.argument(type, Map.class, 1);
        Map<Object, Object> map = new LinkedHashMap<Object, Object>();
        int count = count(valueType, node, token, context);
        for (int i = 0; i < count; i++) {
            String path = node.path + "[" + i + "]";
            Argument entry = node.child(path, "[" + i + "]", "");
            Object key = create(keyType, "key", entry.child(path + ".key", "key", Types.name(keyType)), context.element(i));
            Object value = create(valueType, singular(name), entry.child(path + ".value", "value", Types.name(valueType)), context.element(i));
            if (key != null) map.put(key, value);
        }
        if (raw.isAssignableFrom(LinkedHashMap.class)) return map;
        if (raw.isAssignableFrom(TreeMap.class)) return new TreeMap<Object, Object>(map);
        if (raw.isAssignableFrom(ConcurrentHashMap.class)) return new ConcurrentHashMap<Object, Object>(map);
        Object result = Reflect.construct(raw);
        Reflect.invoke(result, "putAll", map);
        return result;
    }

    private List<Object> elements(Type type, String name, Argument node, String token, Context context) throws Throwable {
        int count = count(type, node, token, context);
        List<Object> elements = new ArrayList<Object>();
        for (int i = 0; i < count; i++) {
            Argument child = node.child(node.path + "[" + i + "]", "[" + i + "]", Types.name(type));
            elements.add(create(type, singular(name), child, context.element(i)));
        }
        return elements;
    }

    /** How many elements to make; collections are edited by their size. */
    private int count(Type elementType, Argument node, String token, Context context) {
        String literal = Argument.literalOf(token);
        int count;
        if (literal != null) {
            try {
                count = Integer.parseInt(literal.trim());
            } catch (NumberFormatException e) {
                count = -1;
            }
            if (count < 0 || count > 1000) throw new InvalidEdit(node.path, "\"" + literal + "\" is not a number of elements");
        } else {
            // A tree node with children of its own type would never end.
            boolean endless = context.building.contains(Types.raw(elementType)) || context.depth >= MAX_DEPTH;
            count = endless ? 0 : Math.max(1, 3 - context.collections);
            node.alternatives = Argument.literals(Arrays.asList("1", "0"));
        }
        node.value = String.valueOf(count);
        return count;
    }

    private static String singular(String name) {
        if (name.endsWith("ies")) return name.substring(0, name.length() - 3) + "y";
        if (name.endsWith("s") && !name.endsWith("ss") && name.length() > 2) return name.substring(0, name.length() - 1);
        return name;
    }

    // endregion

    // region objects

    private Object object(Type type, Class<?> raw, Argument node, String token, Context context) throws Throwable {
        Object singleton = Reflect.staticField(raw, "INSTANCE");
        if (raw.isInstance(singleton)) {
            node.value = Types.name(raw);
            node.choices = Collections.emptyList();
            return singleton;
        }
        if (Types.isAbstract(raw)) return abstractObject(type, raw, node, token, context);

        boolean mockable = mocks.canMock(raw);
        Throwable failure = null;
        if (!Argument.MOCK.equals(token) && (Argument.REAL.equals(token) || !mockable || !prefersMock(raw, context))) {
            boolean endless = context.building.contains(raw) || context.depth >= MAX_DEPTH;
            if (!endless) {
                try {
                    Object value = construct(type, raw, node, context);
                    if (node.value.isEmpty()) node.value = Types.name(raw);
                    constructed.add(raw.getName());
                    return value;
                } catch (InvalidEdit e) {
                    throw e;
                } catch (Throwable t) {
                    if (Argument.REAL.equals(token)) throw t;
                    failure = t;
                    node.children.clear();
                }
            }
        }
        if (mockable) {
            try {
                return mock(type, raw, node, context);
            } catch (Throwable t) {
                if (failure == null) failure = t;
            }
        }
        node.value = "null";
        notes.add(node.path + " is null: could not create a " + Types.name(raw) + (failure == null ? "" : " (" + PreviewSession.describe(TargetFunction.root(failure)) + ")"));
        return null;
    }

    private boolean prefersMock(Class<?> raw, Context context) {
        if (mocked.contains(raw.getName()) || context.building.contains(raw) || context.depth >= MAX_DEPTH) return true;
        if (pluginDelegate(raw) != null) return true;
        String name = raw.getName();
        if (Types.isUserCode(raw) || name.startsWith("java.") || name.startsWith("kotlin.") || Types.isData(raw)) return false;
        // Library services open connections and files; plain values of a library are fine.
        for (Constructor<?> c : raw.getConstructors()) {
            boolean plain = c.getParameterTypes().length > 0;
            for (Class<?> p : c.getParameterTypes()) plain &= Scalars.isScalar(p) || p.isEnum();
            if (plain) return false;
        }
        return true;
    }

    private Object abstractObject(Type type, Class<?> raw, Argument node, String token, Context context) throws Throwable {
        Map<String, Object> constants = Types.constants(raw);
        List<Class<?>> subclasses = Types.subclasses(raw);
        String literal = Argument.literalOf(token);
        if (literal != null) {
            if (constants.containsKey(literal)) {
                node.value = literal;
                return constants.get(literal);
            }
            for (Class<?> c : subclasses) {
                if (Types.name(c).equals(literal)) return subclass(c, node, context);
            }
            throw new InvalidEdit(node.path, "there is no " + literal + " in " + Types.name(raw));
        }
        if (!Argument.MOCK.equals(token)) {
            if (!constants.isEmpty()) {
                List<String> names = new ArrayList<String>(constants.keySet());
                node.value = names.get(context.index % names.size());
                return constants.get(node.value);
            }
            for (int i = 0; i < subclasses.size(); i++) {
                Class<?> c = subclasses.get((context.index + i) % subclasses.size());
                Object value = subclass(c, node, context);
                if (value != null) {
                    List<String> others = new ArrayList<String>();
                    for (Class<?> other : subclasses) if (other != c) others.add(Types.name(other));
                    node.alternatives = Argument.literals(others);
                    return value;
                }
            }
        }
        if (mocks.canMock(raw)) return mock(type, raw, node, context);
        node.value = "null";
        notes.add(node.path + " is null: found no class to create for " + Types.name(raw));
        return null;
    }

    private Object subclass(Class<?> type, Argument node, Context context) throws Throwable {
        List<String> choices = node.choices;
        node.children.clear();
        Object value = object(type, type, node, null, context);
        node.choices = choices;
        if (value != null) node.value = Types.name(type);
        return value;
    }

    private Object mock(Type type, Class<?> raw, Argument node, Context context) throws Throwable {
        node.value = "mock";
        return mocks.mock(raw, new Answer(type, node, context.inside(raw), pluginDelegate(raw), false));
    }

    /** The plugin that answers JavaPlugin's own methods when {@code type} is a plugin's main class. */
    private Object pluginDelegate(Class<?> type) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            if (c.getName().equals("org.bukkit.plugin.java.JavaPlugin")) return environment.plugin();
        }
        return null;
    }

    // endregion

    // region constructors

    /** A constructor and what is known about its parameters. */
    private static final class Shape {
        final Constructor<?> constructor;
        final Type[] types;
        final String[] names;
        /** The field that keeps each parameter, or null. */
        final Field[] fields;

        Shape(Class<?> owner, Constructor<?> constructor, Map<TypeVariable<?>, Type> bindings) {
            this.constructor = constructor;
            Class<?>[] raw = constructor.getParameterTypes();
            Type[] generic = constructor.getGenericParameterTypes();
            types = new Type[raw.length];
            names = new String[raw.length];
            fields = new Field[raw.length];
            Parameter[] parameters = constructor.getParameters();
            List<Field> declared = new ArrayList<Field>();
            for (Field f : owner.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && !f.isSynthetic()) declared.add(f);
            }
            Set<String> used = new HashSet<String>();
            int next = 0;
            for (int i = 0; i < raw.length; i++) {
                types[i] = generic.length == raw.length ? Types.resolve(generic[i], bindings) : raw[i];
                if (parameters[i].isNamePresent()) {
                    names[i] = parameters[i].getName();
                    for (Field f : declared) if (f.getName().equals(names[i]) && f.getType() == raw[i]) fields[i] = f;
                } else {
                    // Kotlin and javac keep properties in the order of the constructor, without the parameter names.
                    for (int j = next; j < declared.size(); j++) {
                        if (declared.get(j).getType() == raw[i]) {
                            fields[i] = declared.get(j);
                            names[i] = fields[i].getName();
                            next = j + 1;
                            break;
                        }
                    }
                }
                if (names[i] == null) names[i] = Character.toLowerCase(Types.name(raw[i]).charAt(0)) + Types.name(raw[i]).substring(1);
                String base = names[i];
                for (int n = 2; !used.add(names[i]); n++) names[i] = base + n;
                if (fields[i] != null) {
                    try {
                        fields[i].setAccessible(true);
                    } catch (RuntimeException e) {
                        fields[i] = null; // A class of the JDK.
                    }
                }
            }
        }

        boolean keepsAll() {
            for (Field f : fields) if (f == null) return false;
            return true;
        }
    }

    private Object construct(Type type, Class<?> raw, Argument node, Context context) throws Throwable {
        Context inside = context.inside(raw);
        Map<TypeVariable<?>, Type> bindings = Types.bindings(type);
        List<Constructor<?>> constructors = new ArrayList<Constructor<?>>();
        Constructor<?> withDefaults = null;
        Constructor<?> empty = null;
        for (Constructor<?> c : raw.getDeclaredConstructors()) {
            Class<?>[] parameters = c.getParameterTypes();
            if (c.isSynthetic()) {
                if (parameters.length > 2 && parameters[parameters.length - 1].getName().equals("kotlin.jvm.internal.DefaultConstructorMarker")) {
                    withDefaults = c;
                }
                continue;
            }
            if (parameters.length == 0) empty = c;
            constructors.add(c);
        }
        // Records and Kotlin classes state what they need in the longest one; Java classes often have shorter overloads.
        final int direction = Types.isRecord(raw) || Types.isKotlin(raw) ? -1 : 1;
        Collections.sort(constructors, new java.util.Comparator<Constructor<?>>() {
            @Override
            public int compare(Constructor<?> a, Constructor<?> b) {
                int hidden = Boolean.compare(Modifier.isPrivate(a.getModifiers()), Modifier.isPrivate(b.getModifiers()));
                return hidden != 0 ? hidden : direction * Integer.compare(a.getParameterTypes().length, b.getParameterTypes().length);
            }
        });

        Throwable failure = null;
        if (withDefaults != null) {
            Constructor<?> plain = matching(constructors, withDefaults);
            if (plain != null) {
                Shape shape = new Shape(raw, plain, bindings);
                try {
                    if (empty != null && (shape.keepsAll() && Types.isData(raw) || !hasTokenBelow(node.path))) {
                        return keepDefaults(newInstance(empty), raw, null, shape, node, inside);
                    }
                    return build(raw, shape, withDefaults, node, inside);
                } catch (InvalidEdit e) {
                    throw e;
                } catch (Throwable t) {
                    failure = t;
                }
            }
        }
        for (Constructor<?> c : constructors) {
            node.children.clear();
            try {
                return build(raw, new Shape(raw, c, bindings), null, node, inside);
            } catch (InvalidEdit e) {
                throw e;
            } catch (Throwable t) {
                if (failure == null) failure = t;
            }
        }
        throw failure != null ? failure : new InstantiationException(raw.getName() + " has no constructor");
    }

    /** The constructor whose default arguments {@code withDefaults} fills in: the same parameters without the bit masks. */
    private static Constructor<?> matching(List<Constructor<?>> constructors, Constructor<?> withDefaults) {
        Class<?>[] all = withDefaults.getParameterTypes();
        for (Constructor<?> c : constructors) {
            Class<?>[] own = c.getParameterTypes();
            if (own.length > 0 && own.length + masks(own.length) + 1 == all.length && Arrays.equals(own, Arrays.copyOf(all, own.length))) return c;
        }
        return null;
    }

    /** Kotlin passes one bit per parameter, in ints. */
    static int masks(int parameters) {
        return (parameters + 31) / 32;
    }

    private Object build(Class<?> raw, Shape shape, Constructor<?> withDefaults, Argument node, Context context) throws Throwable {
        int count = shape.types.length;
        boolean data = Types.isData(raw) && shape.keepsAll();
        Object[] values = new Object[count];
        int[] masks = new int[masks(count)];
        List<Argument> children = new ArrayList<Argument>();
        for (int i = 0; i < count; i++) {
            String path = node.path + "." + shape.names[i];
            Argument child = node.child(path, shape.names[i], Types.name(shape.types[i]));
            children.add(child);
            values[i] = create(shape.types[i], shape.names[i], child, context);
            // The bit asks for the default; it is ignored for parameters without one.
            boolean replaced = token(path) != null || hasTokenBelow(path) && !data;
            if (!replaced) masks[i / 32] |= 1 << (i % 32);
        }
        Object result;
        try {
            result = newInstance(shape, withDefaults, values, masks);
        } catch (InvocationTargetException e) {
            result = vary(raw, shape, withDefaults, values, masks, children);
            if (result == null) throw e.getCause();
        }
        if (withDefaults == null) return result;
        return keepDefaults(result, raw, values, shape, node, context);
    }

    private static Object newInstance(Shape shape, Constructor<?> withDefaults, Object[] values, int[] masks) throws Throwable {
        if (withDefaults == null) {
            shape.constructor.setAccessible(true);
            return shape.constructor.newInstance(values);
        }
        Object[] all = Arrays.copyOf(values, values.length + masks.length + 1);
        for (int i = 0; i < masks.length; i++) all[values.length + i] = masks[i];
        withDefaults.setAccessible(true);
        return withDefaults.newInstance(all);
    }

    private static Object newInstance(Constructor<?> constructor) throws Throwable {
        constructor.setAccessible(true);
        try {
            return constructor.newInstance();
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /** A value class rejected its arguments, as in `init { require(min <= max) }`: tries other literals one at a time. */
    private Object vary(Class<?> raw, Shape shape, Constructor<?> withDefaults, Object[] values, int[] masks, List<Argument> children) throws Throwable {
        if (!Types.isData(raw)) return null;
        for (int i = 0; i < values.length; i++) {
            Class<?> type = Types.raw(shape.types[i]);
            if (!Scalars.isScalar(type)) continue;
            Argument child = children.get(i);
            for (String token : child.alternatives) {
                String literal = Argument.literalOf(token);
                Object[] changed = values.clone();
                changed[i] = Scalars.parse(type, literal);
                try {
                    Object result = newInstance(shape, withDefaults, changed, masks);
                    child.value = literal;
                    child.source = Argument.ADJUSTED;
                    values[i] = changed[i];
                    return result;
                } catch (InvocationTargetException ignored) {
                    // Rejected as well.
                }
            }
        }
        return null;
    }

    /**
     * Lists what the author's default arguments made of {@code result}, and applies edits below them.
     *
     * @param passed the values given to the constructor, or null when it was called without any
     */
    private Object keepDefaults(Object result, Class<?> raw, Object[] passed, Shape shape, Argument node, Context context) throws Throwable {
        if (node.value.isEmpty() || passed == null) node.value = Types.name(raw);
        boolean changed = false;
        Object[] values = new Object[shape.types.length];
        for (int i = 0; i < values.length; i++) {
            if (shape.fields[i] == null) {
                // Not kept as a property, so there is no telling whether the default was used.
                continue;
            }
            Object actual = shape.fields[i].get(result);
            values[i] = actual;
            if (passed != null && (actual == passed[i] || actual != null && Scalars.isScalar(actual.getClass()) && actual.equals(passed[i]))) continue;
            Argument child = node.child(node.path + "." + shape.names[i], shape.names[i], Types.name(shape.types[i]));
            values[i] = describe(actual, shape.types[i], shape.names[i], child, context, 1);
            changed |= values[i] != actual;
        }
        if (!changed || !shape.keepsAll() || !Types.isData(raw)) return result;
        shape.constructor.setAccessible(true);
        try {
            return shape.constructor.newInstance(values);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /** Lists an existing value; returns it, or a copy with the edits below it. */
    private Object describe(Object value, Type type, String name, Argument node, Context context, int depth) throws Throwable {
        if (token(node.path) != null) return create(type, name, node, context);
        Class<?> raw = Types.raw(type);
        node.source = Argument.DEFAULT;
        describeShape(node, raw);
        if (value == null) {
            node.value = "null";
            node.alternatives = present(raw, name, node);
            addChoice(node, Argument.NULL);
            return null;
        }
        Class<?> actual = value.getClass();
        if (Scalars.isScalar(actual)) {
            node.value = String.valueOf(value);
        } else if (value instanceof Enum) {
            node.value = ((Enum<?>) value).name();
        } else if (value instanceof List) {
            return describeList((List<?>) value, type, name, node, context, depth);
        } else if (value instanceof Collection || value instanceof Map) {
            node.value = String.valueOf(value instanceof Map ? ((Map<?, ?>) value).size() : ((Collection<?>) value).size());
        } else if (raw.isArray()) {
            node.value = String.valueOf(Array.getLength(value));
        } else if (isItemStack(raw)) {
            node.value = String.valueOf(Reflect.call(value, "getType"));
        } else {
            node.value = actual.isSynthetic() || isGenerated(actual) ? "default" : Types.name(actual);
            if (depth < 5 && Types.isData(actual)) {
                Shape shape = longest(actual, type);
                if (shape != null && shape.keepsAll()) return describeData(value, shape, node, context, depth);
            }
        }
        return value;
    }

    /** Lambdas have generated class names. */
    private static boolean isGenerated(Class<?> type) {
        return type.getName().contains("$$Lambda") || type.getName().matches(".*\\$\\d+") || java.lang.reflect.Proxy.isProxyClass(type);
    }

    private static Shape longest(Class<?> type, Type generic) {
        Constructor<?> longest = null;
        for (Constructor<?> c : type.getDeclaredConstructors()) {
            if (!c.isSynthetic() && (longest == null || c.getParameterTypes().length > longest.getParameterTypes().length)) longest = c;
        }
        return longest == null ? null : new Shape(type, longest, Types.bindings(generic));
    }

    private Object describeData(Object value, Shape shape, Argument node, Context context, int depth) throws Throwable {
        Object[] values = new Object[shape.types.length];
        boolean changed = false;
        for (int i = 0; i < values.length; i++) {
            Object current = shape.fields[i].get(value);
            Argument child = node.child(node.path + "." + shape.names[i], shape.names[i], Types.name(shape.types[i]));
            values[i] = describe(current, shape.types[i], shape.names[i], child, context, depth + 1);
            changed |= values[i] != current;
        }
        if (!changed) return value;
        shape.constructor.setAccessible(true);
        try {
            return shape.constructor.newInstance(values);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private Object describeList(List<?> list, Type type, String name, Argument node, Context context, int depth) throws Throwable {
        node.value = String.valueOf(list.size());
        if (depth >= 5) return list;
        Type elementType = Types.argument(type, Iterable.class, 0);
        List<Object> copy = new ArrayList<Object>(list);
        boolean changed = false;
        for (int i = 0; i < Math.min(list.size(), MAX_LISTED_ELEMENTS); i++) {
            Argument child = node.child(node.path + "[" + i + "]", "[" + i + "]", Types.name(elementType));
            copy.set(i, describe(list.get(i), elementType, singular(name), child, context, depth + 1));
            changed |= copy.get(i) != list.get(i);
        }
        return changed ? copy : list;
    }

    // endregion

    /** Makes up what the methods of a mock return, once per method, when they are called. */
    private final class Answer implements Mocks.Handler {
        private final Class<?> raw;
        private final Map<TypeVariable<?>, Type> bindings;
        private final Argument node;
        private final Context context;
        private final Object delegate;
        /** Runs the class's own methods and only fills in what is missing. */
        private final boolean partial;
        private final Map<String, Object> returned = new HashMap<String, Object>();

        Answer(Type type, Argument node, Context context, Object delegate, boolean partial) {
            this.raw = Types.raw(type);
            this.bindings = Types.bindings(type);
            this.node = node;
            // Calls happen later, so nothing is being built around them any more.
            this.context = new Context(Collections.<Class<?>>emptyList(), Math.min(context.depth, 3), context.collections, context.index);
            this.delegate = delegate;
            this.partial = partial;
        }

        @Override
        public Object handle(Object self, Method method, Object[] arguments, Mocks.RealCall real) throws Throwable {
            String name = method.getName();
            if (arguments.length == 0 && name.equals("toString")) return Types.name(raw) + " (preview)";
            if (arguments.length == 0 && name.equals("hashCode")) return System.identityHashCode(self);
            if (arguments.length == 1 && name.equals("equals")) return self == arguments[0];
            if (delegate != null && method.getDeclaringClass().getName().startsWith("org.bukkit.plugin.")) {
                // MockBukkit's plugin is not a JavaPlugin, but it has the same methods.
                Method same = sameMethod(delegate.getClass(), method);
                if (same != null) {
                    try {
                        return same.invoke(delegate, arguments);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }
            }
            boolean concrete = !Modifier.isAbstract(method.getModifiers());
            if (partial && concrete && !isMissing(self, method)) return real.call();
            if (raw.isInterface() && concrete) {
                try {
                    return real.call();
                } catch (Throwable ignored) {
                    // Java before 16, or a default method that needs more than there is.
                }
            }
            Class<?> erased = method.getReturnType();
            if (erased == void.class) return null;
            if (erased == int.class && name.startsWith("compare")) return 0;

            Type type = returnType(method, arguments);
            Class<?> result = Types.raw(type);
            if (result != Object.class && result.isInstance(self)) return self; // A builder.
            String key = label(method) + ":" + result.getName();
            if (returned.containsKey(key)) return returned.get(key);
            String path = node.path + label(method);
            Object value;
            try {
                String hint = name.equals("invoke") || name.equals("get") || name.equals("apply") ? node.name : property(name);
                Argument child = node.child(path, label(method).startsWith(".") ? label(method).substring(1) : label(method), Types.name(type));
                value = create(type, hint, child, context);
            } catch (InvalidEdit e) {
                throw e;
            } catch (Throwable t) {
                notes.add(path + " returned nothing: " + PreviewSession.describe(t));
                value = null;
            }
            if (value == null) value = Types.zero(erased);
            // Iterators and streams can be used once.
            if (result != Iterator.class && result != Stream.class) returned.put(key, value);
            return value;
        }

        private Method sameMethod(Class<?> type, Method method) {
            try {
                Method same = type.getMethod(method.getName(), method.getParameterTypes());
                same.setAccessible(true);
                return same;
            } catch (NoSuchMethodException e) {
                return null;
            }
        }

        /** A property that would be set while the plugin starts, such as `lateinit var config`. */
        private boolean isMissing(Object self, Method method) {
            if (method.getParameterTypes().length != 0 || method.getReturnType().isPrimitive()) return false;
            try {
                Field f = method.getDeclaringClass().getDeclaredField(property(method.getName()));
                f.setAccessible(true);
                return f.get(self) == null;
            } catch (Exception e) {
                return false;
            }
        }

        private Type returnType(Method method, Object[] arguments) {
            Type generic = method.getGenericReturnType();
            if (generic instanceof TypeVariable && ((TypeVariable<?>) generic).getGenericDeclaration() instanceof Method) {
                // <T> T get(Class<T> type)
                for (Object argument : arguments) {
                    if (argument instanceof Class && method.getReturnType().isAssignableFrom((Class<?>) argument)) return (Class<?>) argument;
                }
            }
            return Types.resolve(generic, bindings);
        }

        private String label(Method method) {
            String name = method.getName();
            if (name.equals("invoke") && raw.getName().startsWith("kotlin.")) return "()";
            String property = property(name);
            return method.getParameterTypes().length == 0 && !property.equals(name) ? "." + property : "." + name + "()";
        }
    }

    /** `getPluginConfig` -> `pluginConfig`; other names stay as they are. */
    private static String property(String method) {
        int prefix = method.startsWith("get") ? 3 : method.startsWith("is") ? 2 : 0;
        if (prefix == 0 || method.length() <= prefix || !Character.isUpperCase(method.charAt(prefix))) return method;
        if (prefix == 2) return method;
        return Character.toLowerCase(method.charAt(prefix)) + method.substring(prefix + 1);
    }
}
