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

package io.typst.minecraftmcp.paper;

import java.lang.reflect.Array;
import java.util.AbstractList;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Runs a snippet from one {@code wait(ticks)} to the next, so that the main thread is free meanwhile.
 *
 * <p>It's public for the snippets: {@link WaitRewriter} makes them return the static methods of this class.
 */
public final class SnippetSteps {
    /**
     * The end of a body was reached.
     */
    public static final Object END = new Object();
    public static final Object BREAK = new Object();
    public static final Object CONTINUE = new Object();

    /**
     * A part of a snippet that has a variable of a loop.
     */
    public interface Part<T, R> {
        R run(T value) throws Exception;
    }

    /**
     * The catches of a {@code try}: it throws what they don't catch.
     */
    public interface Handler {
        Object handle(Throwable exception) throws Throwable;
    }

    /**
     * A local variable that is changed, which a callback can't do with a real one.
     */
    public static final class Box<T> {
        public T value;

        private Box(T value) {
            this.value = value;
        }
    }

    private record Pause(int ticks, Callable<Object> rest) {
    }

    private record Thrown(Throwable exception) {
    }

    /**
     * A break or a continue with a label.
     */
    private record Jump(String label, boolean isBreak) {
    }

    private enum Kind {
        BRANCH, LOOP, SWITCH, TRY, FINALLY
    }

    /**
     * A statement that has statements.
     */
    private static final class Frame {
        private final Kind kind;
        // runs the statements, once more in a loop, or returns BREAK
        private final Callable<Object> next;
        private final Callable<Object> rest;
        private String label;
        // of a try: null if there is none, or if it was already used
        private Handler handler;
        private AutoCloseable resource;
        private Callable<Object> cleanup;
        // of a finally: how the statements before it have ended
        private Object result;

        private Frame(Kind kind, Callable<Object> next, Callable<Object> rest) {
            this.kind = kind;
            this.next = next;
            this.rest = rest;
        }
    }

    private static final Object STOPPED = new Object();

    private final Deque<Frame> frames = new ArrayDeque<>();
    private Callable<Object> next;
    private Object value;

    SnippetSteps(Callable<Object> snippet) {
        next = snippet;
    }

    private static Object call(Callable<Object> part) {
        try {
            return part.call();
        } catch (Throwable e) {
            return new Thrown(e);
        }
    }

    /**
     * Runs the snippet until its next pause or its end.
     *
     * @return the ticks to pause, or 0 if it has ended
     */
    int run() throws Throwable {
        return run(call(next));
    }

    /**
     * Ends the snippet at its pause: only what is in a {@code finally} still runs, with {@link #run} if it pauses too.
     */
    int stop() throws Throwable {
        return run(STOPPED);
    }

    private int run(Object first) throws Throwable {
        Object result = first;
        while (true) {
            if (result instanceof Pause pause) {
                next = pause.rest;
                return Math.max(1, pause.ticks);
            } else if (result instanceof Frame frame) {
                frames.push(frame);
                result = call(frame.next);
            } else if (!frames.isEmpty()) {
                result = leave(frames.peek(), result);
            } else if (result instanceof Thrown thrown) {
                throw thrown.exception;
            } else {
                value = result == END ? null : result;
                return 0;
            }
        }
    }

    /**
     * Goes on after the statements of the frame have ended with the result: with what follows, or with the same result
     * for the frame around it.
     */
    private Object leave(Frame frame, Object result) {
        boolean isLeft = result == END;
        if (result instanceof Jump jump && jump.label.equals(frame.label)) {
            if (!jump.isBreak) {
                return call(frame.next);
            }
            isLeft = true;
        } else if (frame.kind == Kind.LOOP || frame.kind == Kind.SWITCH) {
            if (result == END || result == CONTINUE && frame.kind == Kind.LOOP) {
                return call(frame.next);
            }
            isLeft = result == BREAK;
        } else if (frame.handler != null && result instanceof Thrown thrown) {
            Handler handler = frame.handler;
            frame.handler = null;
            try {
                return handler.handle(thrown.exception);
            } catch (Throwable e) {
                return new Thrown(e);
            }
        } else if (frame.kind == Kind.FINALLY && result == END) {
            // it goes on as it would have without the finally
            result = frame.result;
            isLeft = result == END;
        }
        frames.pop();
        if (frame.resource != null) {
            try {
                frame.resource.close();
            } catch (Throwable e) {
                if (result instanceof Thrown thrown) {
                    thrown.exception.addSuppressed(e);
                } else {
                    return new Thrown(e);
                }
            }
        }
        if (frame.cleanup != null) {
            Frame cleanup = new Frame(Kind.FINALLY, frame.cleanup, frame.rest);
            cleanup.result = result;
            return cleanup;
        }
        return isLeft ? call(frame.rest) : result;
    }

    /**
     * What the snippet has returned.
     */
    Object value() {
        return value;
    }

    public static <T> Box<T> box(T value) {
        return new Box<>(value);
    }

    public static Object pause(int ticks, Callable<Object> rest) {
        return new Pause(ticks, rest);
    }

    public static Object when(boolean condition, Callable<Object> then, Callable<Object> otherwise, Callable<Object> rest) {
        return new Frame(Kind.BRANCH, condition ? then : otherwise, rest);
    }

    public static Object loop(Callable<Boolean> condition, Callable<Object> body, Callable<Object> rest) {
        return new Frame(Kind.LOOP, () -> condition.call() ? body.call() : BREAK, rest);
    }

    public static Object tryCatch(Callable<Object> body, Handler handler, Callable<Object> cleanup, Callable<Object> rest) {
        Frame frame = new Frame(Kind.TRY, body, rest);
        frame.handler = handler;
        frame.cleanup = cleanup;
        return frame;
    }

    public static Object resource(AutoCloseable resource, Callable<Object> body, Callable<Object> rest) {
        Frame frame = new Frame(Kind.TRY, body, rest);
        frame.resource = resource;
        return frame;
    }

    /**
     * @param first finds the index of the first group of statements to run, or returns -1
     */
    public static Object cases(Callable<Integer> first, List<Callable<Object>> groups, Callable<Object> rest) {
        int[] index = {-1};
        return new Frame(Kind.SWITCH, () -> {
            index[0] = index[0] < 0 ? first.call() : index[0] + 1;
            return index[0] < 0 || index[0] >= groups.size() ? BREAK : groups.get(index[0]).call();
        }, rest);
    }

    public static Object labeled(String label, Object statement) {
        if (statement instanceof Frame frame) {
            frame.label = label;
        }
        return statement;
    }

    public static Object jump(String label, boolean isBreak) {
        return new Jump(label, isBreak);
    }

    public static Object doLoop(Callable<Object> body, Callable<Boolean> condition, Callable<Object> rest) {
        boolean[] isStarted = {false};
        return loop(() -> !isStarted[0] || condition.call(), () -> {
            isStarted[0] = true;
            return body.call();
        }, rest);
    }

    public static <T> Object each(Iterable<T> values, Part<T, Object> body, Callable<Object> rest) {
        Iterator<T> iterator = values.iterator();
        return loop(iterator::hasNext, () -> body.run(iterator.next()), rest);
    }

    public static <T> Object each(T[] values, Part<T, Object> body, Callable<Object> rest) {
        return each(Arrays.asList(values), body, rest);
    }

    public static Object each(int[] values, Part<Integer, Object> body, Callable<Object> rest) {
        return each(SnippetSteps.<Integer>boxed(values), body, rest);
    }

    public static Object each(long[] values, Part<Long, Object> body, Callable<Object> rest) {
        return each(SnippetSteps.<Long>boxed(values), body, rest);
    }

    public static Object each(double[] values, Part<Double, Object> body, Callable<Object> rest) {
        return each(SnippetSteps.<Double>boxed(values), body, rest);
    }

    public static Object each(float[] values, Part<Float, Object> body, Callable<Object> rest) {
        return each(SnippetSteps.<Float>boxed(values), body, rest);
    }

    public static Object each(boolean[] values, Part<Boolean, Object> body, Callable<Object> rest) {
        return each(SnippetSteps.<Boolean>boxed(values), body, rest);
    }

    public static Object each(char[] values, Part<Character, Object> body, Callable<Object> rest) {
        return each(SnippetSteps.<Character>boxed(values), body, rest);
    }

    public static Object each(byte[] values, Part<Byte, Object> body, Callable<Object> rest) {
        return each(SnippetSteps.<Byte>boxed(values), body, rest);
    }

    public static Object each(short[] values, Part<Short, Object> body, Callable<Object> rest) {
        return each(SnippetSteps.<Short>boxed(values), body, rest);
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> boxed(Object array) {
        int length = Array.getLength(array);
        // like in a loop, an element that is changed meanwhile has its new value
        return new AbstractList<>() {
            @Override
            public T get(int index) {
                return (T) Array.get(array, index);
            }

            @Override
            public int size() {
                return length;
            }
        };
    }

    public static Object forLoop(Callable<Boolean> condition, Callable<Object> update, Callable<Object> body,
                                 Callable<Object> rest) {
        boolean[] isStarted = {false};
        return loop(() -> {
            if (isStarted[0]) {
                update.call();
            }
            isStarted[0] = true;
            return condition.call();
        }, body, rest);
    }
}
