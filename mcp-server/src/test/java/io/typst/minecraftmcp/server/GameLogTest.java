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

import io.typst.minecraftmcp.server.GameLog.Entry;
import io.typst.minecraftmcp.server.GameLog.Level;
import io.typst.minecraftmcp.server.GameLog.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameLogTest {
    @TempDir
    Path dir;
    private Path file;
    private GameLog log;

    @BeforeEach
    void setUp() {
        file = dir.resolve("latest.log");
        log = new GameLog(file);
    }

    private void append(String text) throws IOException {
        append(text.getBytes(StandardCharsets.UTF_8));
    }

    private void append(byte[] bytes) throws IOException {
        Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private Page read(String since) throws Exception {
        return log.read(since, 100, entry -> true);
    }

    private static List<String> texts(Page page) {
        return page.entries().stream().map(Entry::text).toList();
    }

    @Test
    void levelsAndContinuationLines() throws Exception {
        append("""
                [12:00:00] [ServerMain/INFO]: Starting
                [12:00:01] [Craft Scheduler Thread - 5 - My/Plugin/WARN]: [My] careful
                [12:00:02] [Server thread/ERROR]: Could not pass event
                java.lang.IllegalStateException: boom
                \tat my.Plugin.on(Plugin.java:3)
                [12:00:03] [Render thread/INFO] (Minecraft) joined
                [12:00:04] [main/FATAL]: dead
                [12:00:05] [main/DEBUG]: detail
                """);
        List<Entry> entries = read(GameLog.START).entries();
        assertEquals(List.of(Level.INFO, Level.WARN, Level.ERROR, Level.INFO, Level.ERROR, Level.DEBUG),
                entries.stream().map(Entry::level).toList());
        assertEquals("""
                [12:00:02] [Server thread/ERROR]: Could not pass event
                java.lang.IllegalStateException: boom
                \tat my.Plugin.on(Plugin.java:3)""", entries.get(2).text());
    }

    @Test
    void returnsTheLatestAndCountsTheOthers() throws Exception {
        for (int i = 0; i < 10; i++) {
            append("[12:00:0" + i + "] [main/" + (i % 2 == 0 ? "INFO" : "WARN") + "]: " + i + "\r\n");
        }
        Page page = log.read(GameLog.START, 2, entry -> entry.level() == Level.WARN);
        assertEquals(List.of("[12:00:07] [main/WARN]: 7", "[12:00:09] [main/WARN]: 9"), texts(page));
        assertEquals(3, page.omitted());
    }

    @Test
    void cursorContinues() throws Exception {
        assertEquals(GameLog.START, log.cursor());
        assertEquals(new Page(List.of(), 0, false, GameLog.START), read(GameLog.START));

        append("[12:00:00] [main/INFO]: one\n");
        Page first = read(log.cursor());
        assertEquals(List.of(), texts(first));
        assertEquals(first.cursor(), read(GameLog.START).cursor());

        // longer than what the checksum covers
        append("[12:00:01] [main/INFO]: " + "x".repeat(10_000) + "\n");
        Page second = read(first.cursor());
        assertEquals(1, second.entries().size());
        assertFalse(second.restarted());
        append("[12:00:02] [main/INFO]: three\n");
        Page third = read(second.cursor());
        assertEquals(List.of("[12:00:02] [main/INFO]: three"), texts(third));
        assertFalse(third.restarted());
        assertEquals(log.cursor(), third.cursor());
        assertEquals(2, read(first.cursor()).entries().size());
    }

    @Test
    void incompleteLastLine() throws Exception {
        byte[] line = "[12:00:01] [main/INFO]: 안녕하세요, 서버입니다 🎉\n".getBytes(StandardCharsets.UTF_8);
        append("[12:00:00] [main/INFO]: one\n");
        String cursor = log.cursor();
        // every length, so that each character is cut somewhere
        for (int length = 1; length < line.length; length++) {
            append(Arrays.copyOfRange(line, length - 1, length));
            Page page = read(cursor);
            assertEquals(List.of(), texts(page));
            assertEquals(cursor, page.cursor());
            assertEquals(cursor, log.cursor());
        }
        append(Arrays.copyOfRange(line, line.length - 1, line.length));
        Page page = read(cursor);
        assertEquals(List.of("[12:00:01] [main/INFO]: 안녕하세요, 서버입니다 🎉"), texts(page));
        assertEquals(List.of(), texts(read(page.cursor())));
    }

    @Test
    void decodesOldWindowsLogs() {
        Charset korean = Charset.forName("MS949");
        assertEquals("한글", GameLog.decode("한글\r".getBytes(korean), korean));
        assertEquals("한글", GameLog.decode("한글".getBytes(StandardCharsets.UTF_8), korean));
    }

    @Test
    void restart() throws Exception {
        append("[12:00:00] [main/INFO]: old\n[12:00:01] [main/INFO]: old 2\n");
        String cursor = log.cursor();
        Files.delete(file);
        assertTrue(read(cursor).restarted());

        append("[13:00:00] [main/INFO]: new\n");
        Page shorter = read(cursor);
        assertTrue(shorter.restarted());
        assertEquals(List.of("[13:00:00] [main/INFO]: new"), texts(shorter));

        append("[13:00:01] [main/INFO]: " + "x".repeat(100) + "\n");
        Page longer = read(cursor);
        assertTrue(longer.restarted());
        assertEquals(2, longer.entries().size());
        assertFalse(read(longer.cursor()).restarted());
    }

    @Test
    void restOfAnEntryIsNeverHidden() throws Exception {
        append("[12:00:00] [main/ERROR]: failed\n");
        String cursor = log.cursor();
        append("\tat my.Plugin.on(Plugin.java:3)\n[12:00:01] [main/INFO]: next\n");
        List<Entry> entries = read(cursor).entries();
        assertEquals(new Entry(Level.ERROR, "\tat my.Plugin.on(Plugin.java:3)"), entries.get(0));
        assertEquals(2, entries.size());
    }

    @Test
    void rejectsOtherCursors() {
        for (String cursor : List.of("", "1766550000000", "x-y", "-1-0", "0-0-0", "ffffffffffffffffffff-0")) {
            assertThrows(ToolException.class, () -> read(cursor), cursor);
        }
    }

    @Test
    void shortensTheMiddle() {
        assertEquals("abc", GameLog.shorten("abc", 3));
        assertEquals("abcd\n...(14 characters cut)...\ngh", GameLog.shorten("abcd" + "x".repeat(14) + "gh", 6));
        String emojis = GameLog.shorten("🎉".repeat(100), 9);
        assertEquals(emojis, new String(emojis.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
    }
}
