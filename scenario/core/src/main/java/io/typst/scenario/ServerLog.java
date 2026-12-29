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

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds the exceptions that the server has logged while the scenario ran.
 */
final class ServerLog {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_EXCEPTIONS = 3;
    private static final int MAX_LINES = 6;

    private final Path file;
    private final long start;

    ServerLog(Path file) {
        this.file = file;
        this.start = size(file);
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * The first lines of each exception, without its indentation.
     */
    List<List<String>> exceptions() {
        List<List<String>> result = new ArrayList<>();
        List<String> entry = new ArrayList<>();
        for (String line : (read() + "\n[").lines().toList()) {
            // an entry starts with its time
            if (line.startsWith("[")) {
                if (entry.stream().anyMatch(it -> it.startsWith("at "))) {
                    result.add(List.copyOf(entry.subList(0, Math.min(entry.size(), MAX_LINES))));
                }
                entry.clear();
            }
            entry.add(line.strip());
        }
        return result.subList(0, Math.min(result.size(), MAX_EXCEPTIONS));
    }

    private String read() {
        long size = size(file);
        // it's a new file after a restart
        long from = Math.max(size < start ? 0 : start, size - MAX_BYTES);
        try (RandomAccessFile log = new RandomAccessFile(file.toFile(), "r")) {
            log.seek(from);
            byte[] bytes = new byte[(int) (size - from)];
            log.readFully(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
