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

package io.typst.spigradle

import io.typst.spigradle.core.InstallLog
import org.gradle.api.logging.Logger

internal class GradleInstallLog(private val logger: Logger) : InstallLog {
    override fun progress(message: String) = logger.lifecycle(message)

    override fun warn(message: String) = logger.warn(message)

    override fun debug(message: String, cause: Throwable?) = logger.info(message, cause)
}
