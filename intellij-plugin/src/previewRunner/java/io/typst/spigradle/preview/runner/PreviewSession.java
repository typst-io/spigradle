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

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** One opened view: the MockBukkit server, the fake player, the function's arguments and the current ChestView. */
final class PreviewSession {
    static final String CHEST_VIEW = "io.typst.view.ChestView";
    static final String PAGE_LAYOUT = "io.typst.view.page.PageViewLayout";
    private static final int MAX_NESTED_ACTIONS = 16;
    private static final int MAX_LISTED_ARGUMENTS = 600;

    private final ClassLoader loader;
    private final String className;
    private final String methodName;
    private final String descriptor;
    private final List<TargetFunction.ParameterInfo> parameters;
    private final Map<String, String> initialEdits;

    private TargetFunction target;
    private Argument arguments;
    private Object server;
    private Object player;
    private String serverKind = "none";
    private Object view;
    private boolean closed;
    private final List<String> notes = new ArrayList<String>();

    /**
     * @param descriptor JVM descriptor that picks an overload, or null
     * @param edits      tokens for arguments the user changed earlier, by path
     */
    PreviewSession(ClassLoader loader, String className, String methodName, String descriptor,
                   List<TargetFunction.ParameterInfo> parameters, Map<String, String> edits) {
        this.loader = loader;
        this.className = className;
        this.methodName = methodName;
        this.descriptor = descriptor;
        this.parameters = parameters;
        this.initialEdits = edits;
    }

    /** Starts MockBukkit when it is on the classpath, so ItemStack and ItemMeta work outside a server. */
    void boot() {
        String[] candidates = {"org.mockbukkit.mockbukkit.MockBukkit", "be.seeseemelk.mockbukkit.MockBukkit"};
        boolean found = false;
        Class<?> running = null;
        for (String candidate : candidates) {
            Class<?> mockBukkit = Reflect.load(loader, candidate);
            if (mockBukkit == null) continue;
            found = true;
            try {
                Object mocked = Reflect.callStatic(mockBukkit, "isMocked");
                server = Boolean.TRUE.equals(mocked) ? Reflect.callStatic(mockBukkit, "getMock") : Reflect.callStatic(mockBukkit, "mock");
                serverKind = candidate.startsWith("org.") ? "MockBukkit" : "MockBukkit (legacy)";
                running = mockBukkit;
                break;
            } catch (Throwable t) {
                notes.add("MockBukkit failed to start: " + describe(t));
            }
        }
        if (server != null) {
            try {
                player = Reflect.invoke(server, "addPlayer", "Preview");
            } catch (Throwable t) {
                try {
                    player = Reflect.invoke(server, "addPlayer");
                } catch (Throwable t2) {
                    notes.add("Could not create a player: " + describe(t2));
                }
            }
        } else if (!found) {
            notes.add("MockBukkit is not on the classpath; items that need a server will fail to build.");
        }
        target = new TargetFunction(new Environment(loader, running, server, player), className, methodName, descriptor, parameters);
        target.edits.putAll(initialEdits);
    }

    Map<String, Object> open() throws Throwable {
        return open(target.call(true));
    }

    private Map<String, Object> open(TargetFunction.Attempt attempt) throws Throwable {
        view = null;
        arguments = attempt.arguments;
        notes.addAll(attempt.notes);
        if (attempt.failure != null) throw attempt.failure;
        view = attempt.result;
        closed = false;
        drainMessages();
        return render(null);
    }

    /**
     * Replaces the made-up value at {@code path} and opens the view again; see {@link Argument} for tokens. The view stays
     * as it is when the value does not fit the type.
     */
    Map<String, Object> set(String path, String token) throws Throwable {
        String previous = target.edits.put(path, token);
        TargetFunction.Attempt attempt = target.call(false);
        if (attempt.failure instanceof ValueFactory.InvalidEdit) {
            if (previous == null) target.edits.remove(path);
            else target.edits.put(path, previous);
            throw attempt.failure;
        }
        return open(attempt);
    }

    /** Goes back to the made-up value at {@code path}, or to all of them when it is null. */
    Map<String, Object> reset(String path) throws Throwable {
        if (path == null) target.edits.clear();
        else target.edits.remove(path);
        return open();
    }

    Map<String, Object> click(int slot, String click) throws Throwable {
        requireView();
        if (closed) return render("The view is closed");
        Object contents = Reflect.invoke(view, "getContents");
        Map<?, ?> controls = (Map<?, ?>) Reflect.invoke(contents, "getControls");
        Object control = controls.get(slot);
        if (control == null) {
            return render("Slot " + slot + " is a player slot: items can be placed there");
        }
        Object onClick = Reflect.invoke(control, "getOnClick");
        Class<?> clickEventType = Reflect.load(loader, "io.typst.view.ClickEvent");
        Object event = Reflect.construct(clickEventType, view, player, click, inventoryAction(click), -1);
        Object action = Reflect.invoke(onClick, "apply", event);
        String note = apply(action, 0);
        tick();
        return render(note);
    }

    /** The player pressed Escape: runs the view's onClose handler like BukkitView does. */
    Map<String, Object> closeByPlayer() throws Throwable {
        requireView();
        if (closed) return render(null);
        String note = runOnClose(0);
        tick();
        return render(note);
    }

    boolean isOpen() {
        return view != null;
    }

    private void requireView() {
        if (view == null) throw new IllegalStateException("No view is open; fix the error above and rerun the preview");
    }

    private String runOnClose(int depth) throws Throwable {
        Object onClose = Reflect.invoke(view, "getOnClose");
        Class<?> closeEventType = Reflect.load(loader, "io.typst.view.CloseEvent");
        Object event = Reflect.construct(closeEventType, player, view);
        Object action = Reflect.invoke(onClose, "apply", event);
        closed = true;
        String simple = action == null ? "Nothing" : action.getClass().getSimpleName();
        if ("Open".equals(simple) || "OpenAsync".equals(simple) || "Reopen".equals(simple)) {
            return apply(action, depth + 1);
        }
        return "Closed";
    }

    private String apply(Object action, int depth) throws Throwable {
        if (depth > MAX_NESTED_ACTIONS) throw new IllegalStateException("Too many nested view actions");
        if (action == null) return null;
        String simple = action.getClass().getSimpleName();
        if ("Nothing".equals(simple)) {
            return null;
        } else if ("Update".equals(simple)) {
            view = Reflect.invoke(view, "withContents", Reflect.invoke(action, "getContents"));
            return "Updated";
        } else if ("UpdateAsync".equals(simple)) {
            Future<?> future = (Future<?>) Reflect.invoke(action, "getContentsFuture");
            view = Reflect.invoke(view, "withContents", future.get(10, TimeUnit.SECONDS));
            return "Updated (async)";
        } else if ("Open".equals(simple)) {
            view = Reflect.invoke(action, "getView");
            closed = false;
            return "Opened another view";
        } else if ("OpenAsync".equals(simple)) {
            Future<?> future = (Future<?>) Reflect.invoke(action, "getFuture");
            view = future.get(10, TimeUnit.SECONDS);
            closed = false;
            return "Opened another view (async)";
        } else if ("Reopen".equals(simple)) {
            closed = false;
            return "Reopened";
        } else if ("Close".equals(simple)) {
            return runOnClose(depth);
        }
        return "Unhandled action " + simple;
    }

    private Map<String, Object> render(String note) throws Throwable {
        Map<String, Object> event = new LinkedHashMap<String, Object>();
        event.put("type", "render");
        event.put("server", serverKind);
        event.put("closed", closed);
        event.put("title", text(Reflect.invoke(view, "getTitle")));
        int rows = ((Number) Reflect.invoke(view, "getRow")).intValue();
        event.put("rows", rows);

        Object contents = Reflect.invoke(view, "getContents");
        Map<?, ?> controls = (Map<?, ?>) Reflect.invoke(contents, "getControls");
        Map<?, ?> items = (Map<?, ?>) Reflect.invoke(contents, "getItems");
        Class<?> openEventType = Reflect.load(loader, "io.typst.view.OpenEvent");
        Object openEvent = Reflect.construct(openEventType, player, view);

        Map<Integer, Map<String, Object>> slots = new TreeMap<Integer, Map<String, Object>>();
        List<String> slotErrors = new ArrayList<String>();
        for (Map.Entry<?, ?> entry : controls.entrySet()) {
            int slot = ((Number) entry.getKey()).intValue();
            try {
                Object item = Reflect.invoke(entry.getValue(), "getItem", openEvent);
                Map<String, Object> described = ItemDescriber.describe(loader, item);
                if (described != null) {
                    described.put("slot", slot);
                    described.put("control", true);
                    slots.put(slot, described);
                }
            } catch (Throwable t) {
                slotErrors.add("slot " + slot + ": " + describe(t));
            }
        }
        for (Map.Entry<?, ?> entry : items.entrySet()) {
            int slot = ((Number) entry.getKey()).intValue();
            Map<String, Object> described = ItemDescriber.describe(loader, entry.getValue());
            if (described != null) {
                described.put("slot", slot);
                described.put("control", false);
                slots.put(slot, described);
            }
        }
        List<Integer> controlSlots = new ArrayList<Integer>();
        for (Object key : controls.keySet()) controlSlots.add(((Number) key).intValue());
        Collections.sort(controlSlots);

        event.put("slots", new ArrayList<Map<String, Object>>(slots.values()));
        event.put("controlSlots", controlSlots);
        event.put("messages", drainMessages());
        List<String> allNotes = new ArrayList<String>(notes);
        notes.clear();
        allNotes.addAll(slotErrors);
        if (note != null) allNotes.add(0, note);
        event.put("notes", allNotes);
        event.put("arguments", listArguments());
        event.put("edits", new TreeMap<String, String>(target.edits));
        return event;
    }

    private List<Object> listArguments() {
        List<Object> listed = new ArrayList<Object>();
        if (arguments == null) return listed;
        int[] budget = {MAX_LISTED_ARGUMENTS};
        for (Argument argument : new ArrayList<Argument>(arguments.children.values())) listed.add(argument.toJson(budget));
        return listed;
    }

    /** Chat messages the view sent to the fake player. */
    private List<String> drainMessages() {
        List<String> messages = new ArrayList<String>();
        if (player == null) return messages;
        for (int i = 0; i < 200; i++) {
            Object message = Reflect.call(player, "nextMessage");
            if (message == null) break;
            messages.add(text(message));
        }
        return messages;
    }

    /** Runs scheduled tasks once so `runTask` callbacks of a click take effect. */
    private void tick() {
        if (server == null) return;
        Object scheduler = Reflect.call(server, "getScheduler");
        if (scheduler == null) return;
        if (Reflect.find(scheduler.getClass(), "performOneTick", 0) != null) {
            Reflect.call(scheduler, "performOneTick");
        } else {
            Reflect.call(scheduler, "performTicks", 1L);
        }
    }

    void shutdown() {
        for (String candidate : new String[]{"org.mockbukkit.mockbukkit.MockBukkit", "be.seeseemelk.mockbukkit.MockBukkit"}) {
            Class<?> mockBukkit = Reflect.load(loader, candidate);
            if (mockBukkit == null) continue;
            try {
                Reflect.callStatic(mockBukkit, "unmock");
            } catch (Throwable ignored) {
                // Exiting anyway.
            }
        }
    }

    private String text(Object value) {
        return ItemDescriber.text(loader, value);
    }

    private static String inventoryAction(String click) {
        if ("RIGHT".equals(click)) return "PICKUP_HALF";
        if (click.startsWith("SHIFT")) return "MOVE_TO_OTHER_INVENTORY";
        if ("MIDDLE".equals(click)) return "CLONE_STACK";
        if ("DROP".equals(click)) return "DROP_ONE_SLOT";
        return "PICKUP_ALL";
    }

    static String describe(Throwable t) {
        if (t instanceof ValueFactory.InvalidEdit) return t.getMessage();
        String message = t.getMessage();
        return t.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    /** An error event that also carries what happened before it, such as MockBukkit failing to start. */
    Map<String, Object> failure(String message, Throwable t) {
        Map<String, Object> event = error(message, t);
        event.put("notes", new ArrayList<String>(notes));
        notes.clear();
        event.put("arguments", listArguments());
        if (target != null) event.put("edits", new TreeMap<String, String>(target.edits));
        event.put("open", view != null);
        return event;
    }

    static Map<String, Object> error(String message, Throwable t) {
        Map<String, Object> event = new LinkedHashMap<String, Object>();
        event.put("type", "error");
        event.put("message", t == null ? message : message + ": " + describe(t));
        if (t != null) {
            StringWriter trace = new StringWriter();
            t.printStackTrace(new PrintWriter(trace));
            event.put("trace", trimTrace(trace.toString()));
        }
        return event;
    }

    /** Drops the runner's own reflection frames from the end of a stack trace. */
    private static String trimTrace(String trace) {
        StringBuilder out = new StringBuilder();
        for (String line : trace.split("\r?\n")) {
            if (line.contains("io.typst.spigradle.preview.runner.") || line.contains("jdk.internal.reflect.")
                    || line.contains("java.lang.reflect.Method.invoke") || line.contains("sun.reflect.")) {
                continue;
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }
}
