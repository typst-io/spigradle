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

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScenarioCodeTest {
    private static int lineOfFailure(String fileName, String text) throws Exception {
        ScenarioCode code = new ScenarioCode(fileName, text);
        Method main = code.compile();
        AssertionError failure = assertThrows(AssertionError.class, () -> ScenarioCode.run(main));
        return code.lineOf(failure.getStackTrace());
    }

    private static ScenarioCode.CompileException errorOf(String text) {
        return assertThrows(ScenarioCode.CompileException.class, () -> new ScenarioCode("Shop.java", text).compile());
    }

    @Test
    void mainAndImportsCanBeLeftOut() throws Exception {
        assertEquals(2, lineOfFailure("Scenario.java", "int a = 1;\ncheck(a, 2);"));
        assertEquals(3, lineOfFailure("Scenario.java", "// void main()\nimport java.util.concurrent.*;\ncheck(TimeUnit.values().length, 0);"));
        assertEquals(2, lineOfFailure("Scenario.java", "record Item(int count) {}\ncheck(new Item(1).count(), 2); // the end"));
    }

    @Test
    void aFileWithMain() throws Exception {
        String code = """
                import static io.typst.scenario.Scenario.*;

                void main() {
                    fail(List.of(1));
                }

                void fail(List<Integer> values) {
                    check(values, List.of());
                }
                """;
        assertEquals(8, lineOfFailure("Shop.java", code));
        // not a name of a class
        assertEquals(8, lineOfFailure("2-shop-test.java", code));
    }

    @Test
    void aFileWithAClass() throws Exception {
        assertEquals(6, lineOfFailure("shop-test.java", """
                // a comment
                package shop;

                public class ShopTest {
                    public static void main(String[] args) {
                        io.typst.scenario.Scenario.check(false);
                    }
                }
                """));
    }

    @Test
    void longTexts() throws Exception {
        String text = "a \\\" \"\" \\\\ void main() ".repeat(2000);
        assertEquals(4, lineOfFailure("Scenario.java", "String text = \"\"\"\n" + text + "\n\"\"\";\ncheck(text.isEmpty());"));
    }

    @Test
    void theLineInALambda() throws Exception {
        assertEquals(2, lineOfFailure("Scenario.java", "eventually(seconds(0),\n() -> { check(1, 2); return true; });"));
    }

    @Test
    void errorsHaveTheirLine() {
        ScenarioCode.CompileException error = errorOf("int a = 1;\nnope(a);");
        assertEquals(2, error.line);
        assertTrue(error.getMessage().contains("cannot find symbol"), error.getMessage());
        assertTrue(error.getMessage().contains("method nope(int)"), error.getMessage());
        assertTrue(error.getMessage().endsWith("\n    nope(a);"), error.getMessage());
        assertEquals("It has no main()", assertThrows(ScenarioCode.CompileException.class,
                () -> new ScenarioCode("Shop.java", "class Shop { void main(int a) {} }").compile()).getMessage());
    }

    @Test
    void mistakesThatDoNotCompile() {
        // the unit is missing
        assertTrue(errorOf("delay(20);").getMessage().contains("Span"));
        // an Object isn't a condition
        assertTrue(errorOf("check(server().java(\"return true;\"));").getMessage().contains("boolean"));
    }

    @Test
    void lambdasAreNotAmbiguous() throws Exception {
        new ScenarioCode("Shop.java", """
                eventually(() -> true);
                eventually(() -> 1, 1);
                eventually(seconds(1), () -> true);
                eventually(ticks(20), () -> 1, 1);
                continually(ticks(20), () -> true);
                continually(seconds(0.1), () -> server().java("return 1;"), 1);
                """).compile();
    }
}
