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

package io.typst.minecraftmcp.bridge;

/**
 * Handles a method. It's called on a thread of the {@link BridgeServer}, not on the main thread of the game.
 */
@FunctionalInterface
public interface RpcHandler {
    /**
     * @return what Gson can write: a JsonElement, a Map, a List, a record, a String...
     */
    Object handle(Params params) throws Exception;
}
