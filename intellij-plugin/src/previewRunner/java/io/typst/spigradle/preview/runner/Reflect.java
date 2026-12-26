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

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Reflection helpers; Bukkit, MockBukkit and the view library are only known at run time. */
final class Reflect {
    private Reflect() {
    }

    static Class<?> load(ClassLoader loader, String name) {
        try {
            return Class.forName(name, true, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    /** Finds a public or declared method by name and arity, searching superclasses and interfaces. */
    static Method find(Class<?> type, String name, int arity) {
        for (Method m : type.getMethods()) {
            if (m.getName().equals(name) && m.getParameterTypes().length == arity) return accessible(m);
        }
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == arity) return accessible(m);
            }
        }
        return null;
    }

    /** Like {@link #find(Class, String, int)}, but skips overloads whose parameters cannot take {@code args}. */
    static Method find(Class<?> type, String name, Object[] args) {
        for (Method m : type.getMethods()) {
            if (m.getName().equals(name) && accepts(m.getParameterTypes(), args)) return accessible(m);
        }
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && accepts(m.getParameterTypes(), args)) return accessible(m);
            }
        }
        return null;
    }

    private static boolean accepts(Class<?>[] parameters, Object[] args) {
        if (parameters.length != args.length) return false;
        for (int i = 0; i < parameters.length; i++) {
            Class<?> parameter = box(parameters[i]);
            if (args[i] == null ? parameters[i].isPrimitive() : !parameter.isInstance(args[i])) return false;
        }
        return true;
    }

    private static Class<?> box(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == boolean.class) return Boolean.class;
        if (type == double.class) return Double.class;
        if (type == float.class) return Float.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        if (type == char.class) return Character.class;
        return Void.class;
    }

    private static Method accessible(Method m) {
        try {
            m.setAccessible(true);
        } catch (RuntimeException ignored) {
            // Module boundaries: public methods still work.
        }
        return m;
    }

    /** Calls a method, returning null when it does not exist or fails. */
    static Object call(Object target, String name, Object... args) {
        if (target == null) return null;
        try {
            return invoke(target, name, args);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Calls a method, rethrowing what the method throws. */
    static Object invoke(Object target, String name, Object... args) throws Throwable {
        Method m = find(target.getClass(), name, args);
        if (m == null) throw new NoSuchMethodException(target.getClass().getName() + "." + name);
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    static Object callStatic(Class<?> type, String name, Object... args) throws Throwable {
        Method m = find(type, name, args);
        if (m == null) throw new NoSuchMethodException(type.getName() + "." + name);
        try {
            return m.invoke(null, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    static Object construct(Class<?> type, Object... args) throws Throwable {
        for (Constructor<?> c : type.getDeclaredConstructors()) {
            if (!accepts(c.getParameterTypes(), args)) continue;
            c.setAccessible(true);
            try {
                return c.newInstance(args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            } catch (IllegalArgumentException ignored) {
                // Another overload with the same arity.
            }
        }
        throw new NoSuchMethodException(type.getName() + ".<init>/" + args.length);
    }

    static Object staticField(Class<?> type, String name) {
        try {
            Field f = type.getDeclaredField(name);
            if (!Modifier.isStatic(f.getModifiers())) return null;
            f.setAccessible(true);
            return f.get(null);
        } catch (Exception e) {
            return null;
        }
    }

    static boolean isA(Object value, String className) {
        if (value == null) return false;
        for (Class<?> c = value.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().equals(className)) return true;
            for (Class<?> i : c.getInterfaces()) {
                if (implementsName(i, className)) return true;
            }
        }
        return false;
    }

    private static boolean implementsName(Class<?> type, String className) {
        if (type.getName().equals(className)) return true;
        for (Class<?> i : type.getInterfaces()) {
            if (implementsName(i, className)) return true;
        }
        return false;
    }
}
