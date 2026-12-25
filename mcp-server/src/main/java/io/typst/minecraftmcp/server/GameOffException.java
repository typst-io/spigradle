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

/**
 * A game didn't answer. It may later.
 */
final class GameOffException extends ToolException {
    enum Reason {
        /**
         * The call didn't reach the game.
         */
        NOT_RUNNING,
        /**
         * The game went away during the call.
         */
        LOST,
        /**
         * The game seems to run.
         */
        NO_ANSWER
    }

    final Reason reason;

    GameOffException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }
}
