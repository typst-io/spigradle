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

import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Tells whether a scenario could leave something in its process, e.g. a thread, so that it needs one of its own. It only
 * knows what is harmless: everything else could.
 */
final class Leftovers {
    // with the packages in them
    private static final List<String> PACKAGES = List.of("io/typst/scenario/", "java/lang/invoke/", "java/lang/runtime/",
            "java/math/", "java/nio/file/attribute/", "java/nio/charset/", "java/text/", "java/time/", "java/util/function/",
            "java/util/regex/", "java/util/stream/", "java/util/concurrent/atomic/");
    // a file that isn't closed stays open, so the ones that open one aren't here
    private static final Set<String> CLASSES = Set.of("java/io/ByteArrayInputStream", "java/io/ByteArrayOutputStream",
            "java/io/Closeable", "java/io/File", "java/io/FileNotFoundException", "java/io/IOException", "java/io/PrintStream",
            "java/io/Serializable", "java/io/StringReader", "java/io/StringWriter", "java/io/UncheckedIOException",
            "java/nio/file/CopyOption", "java/nio/file/Files", "java/nio/file/LinkOption", "java/nio/file/NoSuchFileException",
            "java/nio/file/OpenOption", "java/nio/file/Path", "java/nio/file/Paths", "java/nio/file/StandardCopyOption",
            "java/nio/file/StandardOpenOption",
            "java/util/concurrent/ConcurrentHashMap", "java/util/concurrent/ConcurrentMap",
            "java/util/concurrent/ConcurrentLinkedQueue", "java/util/concurrent/CopyOnWriteArrayList",
            "java/util/concurrent/ThreadLocalRandom", "java/util/concurrent/TimeUnit");
    private static final String LANG = "java/lang/";
    private static final String UTIL = "java/util/";
    // of the packages above
    private static final Set<String> HARMFUL_CLASSES = Set.of("java/lang/ClassLoader", "java/lang/InheritableThreadLocal",
            "java/lang/Module", "java/lang/ModuleLayer", "java/lang/Process", "java/lang/ProcessBuilder", "java/lang/ProcessHandle",
            "java/lang/Runtime", "java/lang/ScopedValue", "java/lang/StackWalker", "java/lang/ThreadGroup", "java/lang/ThreadLocal",
            "java/util/Formatter", "java/util/Scanner", "java/util/ServiceLoader", "java/util/Timer", "java/util/TimerTask");
    private static final Set<String> HARMFUL_MEMBERS = Set.of("setDefault", "parallel", "parallelStream");
    // the only ones of these classes that are harmless
    private static final Map<String, Set<String>> MEMBERS = Map.of(
            "java/lang/System", Set.of("out", "err", "currentTimeMillis", "nanoTime", "lineSeparator", "identityHashCode", "arraycopy",
                    "getProperty"),
            "java/lang/Thread", Set.of("sleep"),
            "java/lang/Class", Set.of("getName", "getSimpleName", "isInstance", "cast", "desiredAssertionStatus", "getEnumConstants"),
            // of `System.out`; a new one could open a file
            "java/io/PrintStream", Set.of("append", "flush", "format", "print", "printf", "println", "write"),
            // they close the file before they return
            "java/nio/file/Files", Set.of("copy", "createDirectories", "createDirectory", "createFile", "createTempDirectory",
                    "createTempFile", "delete", "deleteIfExists", "exists", "getLastModifiedTime", "isDirectory", "isRegularFile",
                    "mismatch", "move", "notExists", "readAllBytes", "readAllLines", "readString", "size", "write", "writeString"),
            // the compiler only names them
            "java/lang/invoke/MethodHandles", Set.of(),
            "java/lang/invoke/MethodHandles$Lookup", Set.of()
    );

    private Leftovers() {
    }

    /**
     * @param classes of the scenario, by their names
     */
    static boolean arePossible(Map<String, byte[]> classes) {
        Set<String> own = classes.keySet().stream().map(name -> name.replace('.', '/')).collect(Collectors.toSet());
        for (byte[] bytes : classes.values()) {
            for (PoolEntry entry : ClassFile.of().parse(bytes).constantPool()) {
                boolean isHarmless = switch (entry) {
                    case ClassEntry type -> own.contains(elementOf(type)) || isHarmless(elementOf(type));
                    case MemberRefEntry member -> isHarmless(elementOf(member.owner()), member.name().stringValue());
                    default -> true;
                };
                if (!isHarmless) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * {@code java/lang/String} for {@code [[Ljava/lang/String;}, and {@code java/lang/Object} for an array of numbers.
     */
    private static String elementOf(ClassEntry type) {
        String name = type.asInternalName();
        if (!name.startsWith("[")) {
            return name;
        }
        return name.endsWith(";") ? name.substring(name.indexOf('L') + 1, name.length() - 1) : "java/lang/Object";
    }

    private static boolean isHarmless(String type) {
        return !HARMFUL_CLASSES.contains(type)
                && (CLASSES.contains(type) || PACKAGES.stream().anyMatch(type::startsWith) || isIn(LANG, type) || isIn(UTIL, type));
    }

    private static boolean isIn(String packageName, String type) {
        return type.startsWith(packageName) && type.indexOf('/', packageName.length()) < 0;
    }

    private static boolean isHarmless(String type, String member) {
        Set<String> harmless = MEMBERS.get(type);
        return harmless == null ? !HARMFUL_MEMBERS.contains(member) : harmless.contains(member);
    }
}
