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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Collects what is logged until it's closed.
 */
final class LogCollector extends AbstractAppender implements AutoCloseable {
    // the ANSI escape codes, the hex colors of Paper, and the legacy codes, which also make up the hex colors of Spigot
    private static final Pattern COLORS = Pattern.compile(
            "\u001B\\[[0-9;]*[A-Za-z]|[\u00A7\u007F]#[0-9a-f]{6}|\u00A7[0-9a-fk-orx]", Pattern.CASE_INSENSITIVE);

    private final LoggerConfig root = ((Logger) LogManager.getRootLogger()).get();
    private final List<String> lines = new ArrayList<>();
    private final Function<Throwable, String> describe;

    private LogCollector(Function<Throwable, String> describe) {
        super("minecraft-mcp-" + UUID.randomUUID(), null, null, true, Property.EMPTY_ARRAY);
        this.describe = describe;
    }

    static LogCollector start(Function<Throwable, String> describe) {
        LogCollector collector = new LogCollector(describe);
        collector.start();
        collector.root.addAppender(collector, null, null);
        return collector;
    }

    static String stripColors(String text) {
        return COLORS.matcher(text).replaceAll("");
    }

    @Override
    public void append(LogEvent event) {
        add(event.getMessage().getFormattedMessage());
        if (event.getThrown() != null) {
            add(describe.apply(event.getThrown()));
        }
    }

    void add(String text) {
        synchronized (lines) {
            stripColors(text).lines().forEach(lines::add);
        }
    }

    List<String> lines() {
        synchronized (lines) {
            return List.copyOf(lines);
        }
    }

    @Override
    public void close() {
        root.removeAppender(getName());
    }
}
