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

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Replaces [target] with the file that [write] fills, atomically if the file system supports it.
 *
 * [write] gets a temporary file next to [target], which is moved to [target] only if [write] succeeds, so [target] is
 * never left partially written.
 */
internal fun replaceFile(target: Path, write: (temp: Path) -> Unit) {
    val dir = target.toAbsolutePath().parent
    Files.createDirectories(dir)
    val temp = Files.createTempFile(dir, "${target.fileName}.", ".part")
    try {
        write(temp)
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temp)
    }
}

/**
 * Replaces [target] with [bytes] if its content differs, so a file in use is touched only if it has to be.
 *
 * @return whether it's written
 * @see replaceFile
 */
internal fun replaceFileIfChanged(target: Path, bytes: ByteArray): Boolean {
    if (Files.isRegularFile(target) && Files.readAllBytes(target).contentEquals(bytes)) return false
    replaceFile(target) { Files.write(it, bytes) }
    return true
}

/**
 * Resolves [path], which comes from a remote server, against this directory.
 *
 * @throws IllegalStateException if [path] leads out of the directory
 */
internal fun Path.resolveInside(path: String): Path {
    val resolved = resolve(path)
    val dir = normalize()
    val normalized = resolved.normalize()
    check(normalized != dir && normalized.startsWith(dir)) { "The path leads out of $this: $path" }
    return resolved
}
