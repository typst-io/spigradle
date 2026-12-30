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

package io.typst.scenario.fabric;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.typst.scenario.bridge.CodeCompiler;
import io.typst.scenario.bridge.Params;
import io.typst.scenario.bridge.RpcException;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import java.io.File;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

/**
 * Runs Java code on the main thread of the client, with the classes of the game and of its mods.
 */
final class ClientCode {
    private static final int MAX_CAUSES = 4;
    private static final int MAX_FRAMES = 3;
    private static final List<File> CLASSPATH = findClasspath();
    private static final CodeCompiler COMPILER = createCompiler(Minecraft.class.getClassLoader(), () -> CLASSPATH);

    private ClientCode() {
    }

    /**
     * What the code can change that the client only tells the server in its next tick.
     */
    private record Controls(int slot, float yaw, float pitch, Vec3 position, Vec3 movement, List<Boolean> keys,
                            List<Integer> clicks) {
        static Controls of(LocalPlayer player) {
            KeyMapping[] keys = Minecraft.getInstance().options.keyMappings;
            return new Controls(player.getInventory().getSelectedSlot(), player.getYRot(), player.getXRot(), player.position(),
                    player.getDeltaMovement(), Stream.of(keys).map(KeyMapping::isDown).toList(),
                    Stream.of(keys).map(key -> key.clickCount).toList());
        }
    }

    interface Classpath {
        List<File> get();
    }

    static CodeCompiler createCompiler(ClassLoader game, Classpath classpath) {
        // the names that java.util has too: the code uses the ones of Java much more often
        Map<String, String> preferred = new HashMap<>();
        Stream.of("Arrays", "Collection", "Collections", "Comparator", "Date", "List", "Locale", "Map", "Objects",
                "Optional", "Queue", "Random", "Set", "Stack", "UUID").forEach(name -> preferred.put(name, "java.util." + name));
        preferred.put("Component", "net.minecraft.network.chat.Component");
        return new CodeCompiler(new CodeCompiler.Classes() {
            @Override
            public ClassLoader parent() {
                return game;
            }

            @Override
            public List<File> classpath() {
                return classpath.get();
            }

            @Override
            public List<File> replaceable() {
                // the game has loaded them all
                return List.of();
            }

            @Override
            public Class<?> findElsewhere(String name) throws ClassNotFoundException {
                throw new ClassNotFoundException(name);
            }
        }, new CodeCompiler.Api("net.minecraft",
                List.of("net.minecraft.data.", "net.minecraft.gametest.", "net.minecraft.util.datafix."), preferred),
                (source, parser) -> source);
    }

    private static List<File> findClasspath() {
        Set<File> files = new LinkedHashSet<>();
        for (String path : System.getProperty("java.class.path").split(File.pathSeparator)) {
            files.add(new File(path));
        }
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            for (Path root : mod.getRootPaths()) {
                // the file system of a jar has the path of the jar as its name
                File file = root.getFileSystem() == FileSystems.getDefault()
                        ? root.toFile() : new File(root.getFileSystem().toString());
                if (file.exists()) {
                    files.add(file);
                }
            }
        }
        return List.copyOf(files);
    }

    static Object execute(Params params) throws Exception {
        Callable<?> code = COMPILER.compile(params.getString("code")).getConstructor().newInstance();
        boolean[] isSteering = new boolean[1];
        JsonElement value = GameThread.call(() -> {
            Controls before = Controls.of(ScenarioMod.player());
            try {
                JsonElement returned = ClientValues.ofReturned(code.call());
                isSteering[0] = Minecraft.getInstance().player != null && !before.equals(Controls.of(ScenarioMod.player()));
                return returned;
            } catch (RpcException e) {
                throw e;
            } catch (Throwable e) {
                throw new RpcException(describe(e));
            }
        });
        if (isSteering[0]) {
            GameThread.awaitTicks(1);
        }
        JsonObject result = new JsonObject();
        result.add("value", value);
        return result;
    }

    /**
     * The exception with its causes, and the lines of the code and of the game that they come from.
     */
    static String describe(Throwable thrown) {
        StringBuilder text = new StringBuilder(thrown.toString());
        Throwable current = thrown;
        for (int causes = 0; current != null && causes < MAX_CAUSES; causes++, current = current.getCause()) {
            if (causes > 0) {
                text.append("\nCaused by: ").append(current);
            }
            int frames = 0;
            for (StackTraceElement frame : current.getStackTrace()) {
                if (CodeCompiler.isCode(frame.getClassName())) {
                    text.append("\n  at line ").append(frame.getLineNumber()).append(" of the code");
                    break;
                } else if (frames < MAX_FRAMES) {
                    text.append("\n  at ").append(frame);
                    frames++;
                }
            }
        }
        return text.toString();
    }
}
