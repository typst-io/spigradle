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

import java.io.File;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.net.URISyntaxException;
import java.net.URL;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Generic type resolution and class shape checks for {@link ValueFactory}. */
final class Types {
    private Types() {
    }

    static Class<?> raw(Type type) {
        if (type instanceof Class) return (Class<?>) type;
        if (type instanceof ParameterizedType) return raw(((ParameterizedType) type).getRawType());
        if (type instanceof WildcardType) return raw(bound((WildcardType) type));
        if (type instanceof TypeVariable) return raw(((TypeVariable<?>) type).getBounds()[0]);
        if (type instanceof GenericArrayType) {
            return Array.newInstance(raw(((GenericArrayType) type).getGenericComponentType()), 0).getClass();
        }
        return Object.class;
    }

    /** `? super Player` is best served by a Player, `? extends ItemStack` by an ItemStack. */
    private static Type bound(WildcardType type) {
        return type.getLowerBounds().length > 0 ? type.getLowerBounds()[0] : type.getUpperBounds()[0];
    }

    /** Replaces type variables by what {@code bindings} says; unknown ones become their bound. */
    static Type resolve(Type type, Map<TypeVariable<?>, Type> bindings) {
        return resolve(type, bindings, 0);
    }

    private static Type resolve(Type type, Map<TypeVariable<?>, Type> bindings, int depth) {
        if (depth > 8) return raw(type);
        if (type instanceof TypeVariable) {
            Type bound = bindings.get(type);
            return bound != null ? bound : resolve(((TypeVariable<?>) type).getBounds()[0], bindings, depth + 1);
        }
        if (type instanceof WildcardType) return resolve(bound((WildcardType) type), bindings, depth + 1);
        if (type instanceof GenericArrayType) {
            Type component = resolve(((GenericArrayType) type).getGenericComponentType(), bindings, depth + 1);
            return Array.newInstance(raw(component), 0).getClass();
        }
        if (type instanceof ParameterizedType) {
            Type[] arguments = ((ParameterizedType) type).getActualTypeArguments();
            Type[] resolved = new Type[arguments.length];
            for (int i = 0; i < arguments.length; i++) resolved[i] = resolve(arguments[i], bindings, depth + 1);
            return new Parameterized(raw(type), resolved);
        }
        return type;
    }

    /** What every type variable of the type and its supertypes stands for, e.g. `R` of a `Function0<Policy>`. */
    static Map<TypeVariable<?>, Type> bindings(Type type) {
        Map<TypeVariable<?>, Type> bindings = new HashMap<TypeVariable<?>, Type>();
        collect(type, bindings, 0);
        return bindings;
    }

    private static void collect(Type type, Map<TypeVariable<?>, Type> bindings, int depth) {
        if (type == null || depth > 16) return;
        Class<?> raw = raw(type);
        if (type instanceof ParameterizedType) {
            Type[] arguments = ((ParameterizedType) type).getActualTypeArguments();
            TypeVariable<?>[] variables = raw.getTypeParameters();
            for (int i = 0; i < variables.length && i < arguments.length; i++) {
                bindings.put(variables[i], resolve(arguments[i], bindings));
            }
        }
        collect(raw.getGenericSuperclass(), bindings, depth + 1);
        for (Type parent : raw.getGenericInterfaces()) collect(parent, bindings, depth + 1);
    }

    /** The type argument {@code index} that {@code type} gives to its supertype {@code target}, or Object. */
    static Type argument(Type type, Class<?> target, int index) {
        TypeVariable<?>[] variables = target.getTypeParameters();
        if (index >= variables.length) return Object.class;
        Type bound = bindings(type).get(variables[index]);
        return bound == null ? Object.class : bound;
    }

    /** `Map<Integer, ItemStack>`, without packages, and `(Player) -> Unit` for Kotlin functions. */
    static String name(Type type) {
        if (type instanceof ParameterizedType) {
            Type[] arguments = ((ParameterizedType) type).getActualTypeArguments();
            if (raw(type).getName().startsWith("kotlin.jvm.functions.Function")) {
                StringBuilder out = new StringBuilder("(");
                for (int i = 0; i < arguments.length - 1; i++) {
                    if (i > 0) out.append(", ");
                    out.append(name(arguments[i]));
                }
                return out.append(") -> ").append(name(arguments[arguments.length - 1])).toString();
            }
            StringBuilder out = new StringBuilder(name(raw(type))).append('<');
            for (int i = 0; i < arguments.length; i++) {
                if (i > 0) out.append(", ");
                out.append(name(arguments[i]));
            }
            return out.append('>').toString();
        }
        Class<?> raw = raw(type);
        if (raw.isArray()) return name(raw.getComponentType()) + "[]";
        String name = raw.getName();
        name = name.substring(name.lastIndexOf('.') + 1);
        return name.substring(name.lastIndexOf('$') + 1);
    }

    static Class<?> box(Class<?> type) {
        return type.isPrimitive() ? Array.get(Array.newInstance(type, 1), 0).getClass() : type;
    }

    static Object zero(Class<?> type) {
        return type.isPrimitive() && type != void.class ? Array.get(Array.newInstance(type, 1), 0) : null;
    }

    static boolean isAbstract(Class<?> type) {
        return Modifier.isAbstract(type.getModifiers());
    }

    static boolean isKotlin(Class<?> type) {
        for (java.lang.annotation.Annotation annotation : type.getDeclaredAnnotations()) {
            if (annotation.annotationType().getName().equals("kotlin.Metadata")) return true;
        }
        return false;
    }

    static boolean isRecord(Class<?> type) {
        return type.getSuperclass() != null && type.getSuperclass().getName().equals("java.lang.Record");
    }

    /** Kotlin data classes and records: every constructor parameter is a field, so instances can be rebuilt. */
    static boolean isData(Class<?> type) {
        if (isRecord(type)) return true;
        boolean component = false;
        boolean copy = false;
        for (Method m : type.getDeclaredMethods()) {
            if (m.getName().equals("copy$default")) copy = true;
            // The getter of an internal property has a suffix: component1$module_main.
            if (m.getName().equals("component1") || m.getName().startsWith("component1$")) component = true;
        }
        // A private first property has no component1.
        return copy && (component || isKotlin(type));
    }

    /** The concrete classes of a sealed type, or the implementations nested in it. */
    static List<Class<?>> subclasses(Class<?> type) {
        Set<Class<?>> found = new LinkedHashSet<Class<?>>();
        collectSubclasses(type, found, 0);
        found.remove(type);
        return new ArrayList<Class<?>>(found);
    }

    private static void collectSubclasses(Class<?> type, Set<Class<?>> found, int depth) {
        if (depth > 4) return;
        List<Class<?>> direct = new ArrayList<Class<?>>();
        try {
            // Class.getPermittedSubclasses, Java 17.
            Class<?>[] permitted = (Class<?>[]) Class.class.getMethod("getPermittedSubclasses").invoke(type);
            if (permitted != null) direct.addAll(Arrays.asList(permitted));
        } catch (Exception ignored) {
            // An older Java.
        }
        try {
            for (Class<?> nested : type.getDeclaredClasses()) {
                if (nested != type && type.isAssignableFrom(nested) && !direct.contains(nested)) direct.add(nested);
            }
        } catch (LinkageError ignored) {
            // A nested class refers to something that is not on the classpath.
        }
        for (Class<?> c : direct) {
            if (isAbstract(c)) collectSubclasses(c, found, depth + 1);
            else found.add(c);
        }
    }

    /** `static final` fields that hold an instance of their own class, e.g. `Enchantment.SHARPNESS`. */
    static Map<String, Object> constants(Class<?> type) {
        Map<String, Object> constants = new java.util.LinkedHashMap<String, Object>();
        for (Field f : type.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) || !Modifier.isPublic(f.getModifiers()) || !type.isAssignableFrom(f.getType())) continue;
            try {
                f.setAccessible(true);
                Object value = f.get(null);
                if (value != null) constants.put(f.getName(), value);
            } catch (Throwable t) {
                // The class needs a server to initialize.
                return constants;
            }
        }
        return constants;
    }

    /** Whether the class was compiled by this build rather than taken from a library. */
    static boolean isUserCode(Class<?> type) {
        try {
            CodeSource source = type.getProtectionDomain().getCodeSource();
            URL location = source == null ? null : source.getLocation();
            if (location == null) return false;
            File file = new File(location.toURI());
            // Class directories, and the jars of other modules.
            return file.isDirectory() || file.getPath().replace('\\', '/').contains("/build/libs/");
        } catch (RuntimeException e) {
            return false;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static final class Parameterized implements ParameterizedType {
        private final Class<?> raw;
        private final Type[] arguments;

        Parameterized(Class<?> raw, Type[] arguments) {
            this.raw = raw;
            this.arguments = arguments;
        }

        @Override
        public Type[] getActualTypeArguments() {
            return arguments.clone();
        }

        @Override
        public Type getRawType() {
            return raw;
        }

        @Override
        public Type getOwnerType() {
            return raw.getDeclaringClass();
        }
    }
}
