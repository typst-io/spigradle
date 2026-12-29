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

import java.util.List;
import java.util.Map;

/**
 * An event of the server.
 *
 * @param cancelledBy the plugins that could have cancelled it
 * @param values      what its getters return, by their names, e.g. {@code getBlock}
 */
public record Event(String type, boolean cancelled, List<String> cancelledBy, boolean mainThread, Map<String, Object> values) {
}
