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

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Stand-ins whose calls end in a {@link Handler}: JDK proxies for interfaces, Mockito for classes, final ones included. */
final class Mocks {
    interface RealCall {
        Object call() throws Throwable;
    }

    interface Handler {
        Object handle(Object self, Method method, Object[] arguments, RealCall real) throws Throwable;
    }

    private static final Object[] NO_ARGUMENTS = new Object[0];

    private final ClassLoader loader;
    private final Class<?> mockito;

    Mocks(ClassLoader loader) {
        this.loader = loader;
        this.mockito = Reflect.load(loader, "org.mockito.Mockito");
    }

    boolean canMock(Class<?> type) {
        if (type.isPrimitive() || type.isArray() || type.isEnum() || type.isAnnotation() || isSealed(type)) return false;
        if (type.isInterface()) return true;
        return mockito != null && type != Object.class && type != Class.class && !Scalars.isScalar(type);
    }

    private static boolean isSealed(Class<?> type) {
        try {
            return Boolean.TRUE.equals(Class.class.getMethod("isSealed").invoke(type));
        } catch (Exception e) {
            return false; // Before Java 17.
        }
    }

    /** Interfaces work without Mockito. */
    Object mock(Class<?> type, Handler handler) throws Throwable {
        return type.isInterface() ? proxy(type, handler) : mockito(type, handler);
    }

    private Object proxy(Class<?> type, final Handler handler) {
        ClassLoader owner = type.getClassLoader() == null ? loader : type.getClassLoader();
        return Proxy.newProxyInstance(owner, new Class<?>[]{type}, new InvocationHandler() {
            @Override
            public Object invoke(final Object self, final Method method, Object[] args) throws Throwable {
                final Object[] arguments = args == null ? NO_ARGUMENTS : args;
                return handler.handle(self, method, arguments, new RealCall() {
                    @Override
                    public Object call() throws Throwable {
                        try {
                            // InvocationHandler.invokeDefault, Java 16.
                            return InvocationHandler.class.getMethod("invokeDefault", Object.class, Method.class, Object[].class)
                                    .invoke(null, self, method, arguments);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }
                });
            }
        });
    }

    Object mockito(Class<?> type, final Handler handler) throws Throwable {
        if (mockito == null) throw new IllegalStateException("Mockito is not available to mock " + type.getName());
        Class<?> answerType = Class.forName("org.mockito.stubbing.Answer", true, loader);
        Class<?> invocationType = Class.forName("org.mockito.invocation.InvocationOnMock", true, loader);
        final Method getMethod = invocationType.getMethod("getMethod");
        final Method getArguments = invocationType.getMethod("getArguments");
        final Method getMock = invocationType.getMethod("getMock");
        final Method callRealMethod = invocationType.getMethod("callRealMethod");
        Object answer = Proxy.newProxyInstance(loader, new Class<?>[]{answerType}, new InvocationHandler() {
            @Override
            public Object invoke(Object self, Method method, Object[] args) throws Throwable {
                if (!method.getName().equals("answer")) {
                    if (method.getName().equals("equals")) return self == args[0];
                    if (method.getName().equals("hashCode")) return System.identityHashCode(self);
                    return "preview answer";
                }
                final Object invocation = args[0];
                return handler.handle(getMock.invoke(invocation), (Method) getMethod.invoke(invocation),
                        (Object[]) getArguments.invoke(invocation), new RealCall() {
                            @Override
                            public Object call() throws Throwable {
                                try {
                                    return callRealMethod.invoke(invocation);
                                } catch (InvocationTargetException e) {
                                    throw e.getCause();
                                }
                            }
                        });
            }
        });
        Object settings = Reflect.callStatic(mockito, "withSettings");
        Class<?> settingsType = Class.forName("org.mockito.MockSettings", true, loader);
        settings = settingsType.getMethod("defaultAnswer", answerType).invoke(settings, answer);
        settings = settingsType.getMethod("stubOnly").invoke(settings);
        try {
            return mockito.getMethod("mock", Class.class, settingsType).invoke(null, type, settings);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
