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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The parameters of a call.
 */
public record Params(JsonObject json) {
    public boolean has(String name) {
        JsonElement value = json.get(name);
        return value != null && !value.isJsonNull();
    }

    public String getString(String name) throws RpcException {
        if (!has(name)) {
            throw new RpcException("Missing parameter: " + name);
        }
        return json.get(name).getAsString();
    }

    public String getString(String name, String fallback) {
        return has(name) ? json.get(name).getAsString() : fallback;
    }

    public int getInt(String name) throws RpcException {
        if (!has(name)) {
            throw new RpcException("Missing parameter: " + name);
        }
        return json.get(name).getAsInt();
    }

    public int getInt(String name, int fallback) {
        return has(name) ? json.get(name).getAsInt() : fallback;
    }

    public long getLong(String name, long fallback) {
        return has(name) ? json.get(name).getAsLong() : fallback;
    }

    public double getDouble(String name, double fallback) {
        return has(name) ? json.get(name).getAsDouble() : fallback;
    }

    public boolean getBoolean(String name, boolean fallback) {
        return has(name) ? json.get(name).getAsBoolean() : fallback;
    }
}
