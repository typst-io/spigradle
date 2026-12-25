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
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LogCollectorTest {
    @Test
    void colorsAreStripped() {
        assertEquals("a red text", LogCollector.stripColors("a \u00A7cred\u00A7r text"));
        assertEquals("hex", LogCollector.stripColors("\u00A7x\u00A7f\u00A7F\u00A70\u00A70\u00A7a\u00A7Ahex"));
        assertEquals("hex", LogCollector.stripColors("\u00A7#ff00aahex"));
        assertEquals("ansi", LogCollector.stripColors("\u001B[0;31;1mansi\u001B[m\u001B[38;2;1;2;3m"));
        assertEquals("\u00A7z 5 [m", LogCollector.stripColors("\u00A7z 5 [m"));
    }

    @Test
    void collectsUntilItsClosed() {
        Logger logger = LogManager.getLogger("test");
        LogCollector log = LogCollector.start(Throwable::toString);
        logger.error("\u00A7afirst\nsecond");
        logger.error("failed", new IllegalStateException("broken"));
        log.close();
        logger.error("after");
        assertEquals(List.of("first", "second", "failed", "java.lang.IllegalStateException: broken"), log.lines());
    }
}
