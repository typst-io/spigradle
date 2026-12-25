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

package io.typst.minecraftmcp.server;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/**
 * Reads {@code latest.log} of a game without the game, so it works after a crash too.
 *
 * <p>A cursor is {@code <offset>-<checksum of the start of the log>}, both in hex. The offset is always the start of a
 * line, and the checksum tells whether it's still the same log: a restarted game begins a new one.
 */
final class GameLog {
    /**
     * The cursor to read a log from its start.
     */
    static final String START = "0-0";

    private static final int CHECKED_BYTES = 4096;
    private static final Pattern CURSOR = Pattern.compile("(\\p{XDigit}{1,15})-(\\p{XDigit}{1,8})");
    private static final Pattern HEADER = Pattern.compile("^\\[[^]]*] \\[.*?/(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)]");
    // the log of a game that runs with Java 17 or older isn't in UTF-8 on Windows
    private static final Charset NATIVE = Charset.forName(System.getProperty("native.encoding", "UTF-8"));

    enum Level {
        DEBUG, INFO, WARN, ERROR;

        private static Level of(String name) {
            return switch (name) {
                case "TRACE" -> DEBUG;
                case "FATAL" -> ERROR;
                default -> valueOf(name);
            };
        }
    }

    /**
     * @param text all of its lines, e.g. with the stack trace
     */
    record Entry(Level level, String text) {
    }

    /**
     * @param entries   the latest ones that match, oldest first
     * @param omitted   how many older ones match too
     * @param restarted whether the log was replaced after the cursor, and so was read from its start
     */
    record Page(List<Entry> entries, int omitted, boolean restarted, String cursor) {
    }

    private final Path path;

    GameLog(Path path) {
        this.path = path;
    }

    Path path() {
        return path;
    }

    /**
     * The cursor to read only what is logged from now on.
     */
    String cursor() throws IOException {
        try (FileChannel channel = FileChannel.open(path)) {
            long end = channel.size();
            ByteBuffer last = ByteBuffer.allocate(1);
            while (end > 0 && channel.read(last.clear(), end - 1) == 1 && last.get(0) != '\n') {
                end--;
            }
            return cursor(end, readStart(channel));
        } catch (NoSuchFileException e) {
            return START;
        }
    }

    /**
     * Reads the entries after {@code since}, up to the last complete line. A log that doesn't exist is empty.
     */
    Page read(String since, int limit, Predicate<Entry> filter) throws IOException, ToolException {
        Matcher cursor = CURSOR.matcher(since);
        if (!cursor.matches()) {
            throw new ToolException("`" + since + "` isn't a cursor of a log. Use the `cursor` of `logs` or the "
                    + "`logCursor` of `status`.");
        }
        long offset = Long.parseLong(cursor.group(1), 16);
        try (FileChannel channel = FileChannel.open(path)) {
            long size = channel.size();
            byte[] start = readStart(channel);
            boolean restarted = offset > size || !cursor(offset, start).equalsIgnoreCase(since);
            long end = restarted ? 0 : offset;
            Collector entries = new Collector(limit, filter);
            InputStream in = new BufferedInputStream(Channels.newInputStream(channel.position(end)), 1 << 16);
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            for (long next = end + 1; next <= size; next++) {
                int b = in.read();
                if (b != '\n') {
                    line.write(b);
                    continue;
                }
                entries.addLine(decode(line.toByteArray(), NATIVE));
                line.reset();
                end = next;
            }
            entries.finishEntry();
            return new Page(new ArrayList<>(entries.matched), entries.omitted, restarted, cursor(end, start));
        } catch (NoSuchFileException e) {
            return new Page(List.of(), 0, offset > 0, START);
        }
    }

    /**
     * Cuts the middle out of a long text, since a stack trace has its message first and its root cause last.
     */
    static String shorten(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        int head = maxLength * 2 / 3;
        int tail = text.length() - (maxLength - head);
        // don't split a pair of surrogates
        head -= Character.isLowSurrogate(text.charAt(head)) ? 1 : 0;
        tail += Character.isLowSurrogate(text.charAt(tail)) ? 1 : 0;
        return text.substring(0, head) + "\n...(" + (tail - head) + " characters cut)...\n" + text.substring(tail);
    }

    private static byte[] readStart(FileChannel channel) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(CHECKED_BYTES, channel.size()));
        while (buffer.hasRemaining() && channel.read(buffer, buffer.position()) >= 0) {
            // reads until it's full
        }
        return buffer.array();
    }

    private static String cursor(long offset, byte[] start) {
        CRC32 checksum = new CRC32();
        checksum.update(start, 0, (int) Math.min(offset, start.length));
        return Long.toHexString(offset) + "-" + Long.toHexString(checksum.getValue());
    }

    static String decode(byte[] line, Charset fallback) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(line)).toString();
        } catch (CharacterCodingException e) {
            text = new String(line, fallback);
        }
        return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
    }

    private static final class Collector {
        private final int limit;
        private final Predicate<Entry> filter;
        private final ArrayDeque<Entry> matched = new ArrayDeque<>();
        private int omitted;
        private StringBuilder text;
        private Level level;

        private Collector(int limit, Predicate<Entry> filter) {
            this.limit = limit;
            this.filter = filter;
        }

        private void addLine(String line) {
            Matcher header = HEADER.matcher(line);
            if (header.find()) {
                finishEntry();
                level = Level.of(header.group(1));
                text = new StringBuilder(line);
            } else if (text != null) {
                text.append('\n').append(line);
            } else {
                // the rest of an entry that was read before; its level is unknown, so no level hides it
                level = Level.ERROR;
                text = new StringBuilder(line);
            }
        }

        private void finishEntry() {
            if (text == null) {
                return;
            }
            Entry entry = new Entry(level, text.toString());
            text = null;
            if (filter.test(entry)) {
                matched.addLast(entry);
                if (matched.size() > limit) {
                    matched.removeFirst();
                    omitted++;
                }
            }
        }
    }
}
