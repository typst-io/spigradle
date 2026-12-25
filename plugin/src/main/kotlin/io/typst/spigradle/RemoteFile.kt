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

import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * A file to download from [url] into [target].
 *
 * @param checksum the expected digest of the file in hex, or null if unknown
 * @param algorithm the algorithm of [checksum], e.g. `SHA-1`
 */
internal data class RemoteFile(
    val url: URI,
    val target: Path,
    val checksum: String?,
    val algorithm: String,
) {
    /**
     * Whether [target] is there and matches [checksum] if known.
     */
    fun isDownloaded(): Boolean =
        Files.isRegularFile(target) &&
                (checksum == null || digestOf(target, algorithm).equals(checksum, ignoreCase = true))

    /**
     * Downloads the file, again if the connection is dropped or the server is busy.
     *
     * @param backoff the time to wait before the second attempt if the server is busy, longer for the next ones
     * @throws IOException if the connection is dropped [attempts] times
     * @throws IllegalStateException if the server refuses the request or the file doesn't match [checksum]
     * @see retryHttp
     * @see fetchHttpGetToFile
     */
    fun download(attempts: Int = 3, backoff: Duration = Duration.ofSeconds(1)) =
        retryHttp(url, attempts, backoff) { fetchHttpGetToFile(url, target, checksum, algorithm) }
}
