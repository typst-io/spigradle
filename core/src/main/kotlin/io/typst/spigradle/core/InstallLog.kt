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

package io.typst.spigradle.core

/**
 * What an installer tells whoever runs it.
 */
interface InstallLog {
    /**
     * Something that takes a while has started, or goes on.
     */
    fun progress(message: String)

    /**
     * It goes on, but not as well as it should.
     */
    fun warn(message: String)

    /**
     * Only of interest to find a bug.
     */
    fun debug(message: String, cause: Throwable? = null)
}
