/*
 * Copyright (c) 2025 Spigradle contributors.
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
import java.io.OutputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat

internal val DEFAULT_CONNECT_TIMEOUT: Duration = Duration.ofSeconds(30)

/**
 * The timeout until the response headers are received, or since Java 26 until the body is read.
 */
internal val DEFAULT_REQUEST_TIMEOUT: Duration = Duration.ofSeconds(60)

/**
 * Long enough for a large file on a slow network.
 */
private val FILE_REQUEST_TIMEOUT: Duration = Duration.ofMinutes(10)

// HttpClient is thread-safe and pools connections, so share a single client across requests
private val httpClient: HttpClient by lazy {
    HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(DEFAULT_CONNECT_TIMEOUT)
        .build()
}

// a redirect would take the bearer token to another address
private val httpClientWithoutRedirects: HttpClient by lazy {
    HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(DEFAULT_CONNECT_TIMEOUT)
        .build()
}

/**
 * The server responded with a [status] other than 2xx.
 */
internal class HttpStatusException(uri: URI, val status: Int) :
    IllegalStateException("Download failed: HTTP $uri $status") {
    /**
     * Whether the same request may succeed later: the server is busy or broken for now.
     */
    val isTemporary: Boolean
        get() = status == 429 || status / 100 == 5
}

/**
 * Runs [request] to [uri], again if the connection is dropped or the server is busy.
 *
 * @param backoff the time to wait before the second attempt if the server is busy, longer for the next ones
 * @throws IOException if the connection is dropped at the last of the [attempts]
 */
internal fun <A> retryHttp(
    uri: URI,
    attempts: Int = 3,
    backoff: Duration = Duration.ofSeconds(1),
    request: () -> A,
): A {
    for (attempt in 1 until attempts) {
        try {
            return request()
        } catch (_: IOException) {
            // try again at once
        } catch (e: HttpStatusException) {
            if (!e.isTemporary) throw e
            Thread.sleep(backoff.multipliedBy(attempt.toLong()).toMillis())
        }
    }
    return try {
        request()
    } catch (e: IOException) {
        throw IOException("Couldn't download $uri: $e", e)
    }
}

/**
 * Encodes [xs] as a single segment of the path of a URI.
 */
internal fun encodePathSegment(xs: String): String =
    // it encodes a space as '+', which is literal in a path
    URLEncoder.encode(xs, Charsets.UTF_8).replace("+", "%20")

/**
 * @throws HttpStatusException if the status isn't 2xx
 */
internal fun <A> fetchHttpGet(
    uri: URI,
    handler: HttpResponse.BodyHandler<A>,
    timeout: Duration = DEFAULT_REQUEST_TIMEOUT,
): HttpResponse<A> {
    val req = HttpRequest.newBuilder()
        .uri(uri)
        .header("User-Agent", "spigradle")
        .timeout(timeout)
        .GET()
        .build()

    val response = httpClient.send(req, handler)
    if (response.statusCode() / 100 != 2) {
        throw HttpStatusException(uri, response.statusCode())
    }
    return response
}

/**
 * Posts the JSON [body] and returns the response body, whatever the status code is. Redirects aren't followed.
 */
internal fun fetchHttpPostJson(
    uri: URI,
    body: String,
    bearerToken: String?,
    timeout: Duration = DEFAULT_REQUEST_TIMEOUT,
): String {
    val req = HttpRequest.newBuilder()
        .uri(uri)
        .version(HttpClient.Version.HTTP_1_1)
        .header("User-Agent", "spigradle")
        .header("Content-Type", "application/json")
        .apply { if (bearerToken != null) header("Authorization", "Bearer $bearerToken") }
        .timeout(timeout)
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build()
    return httpClientWithoutRedirects.send(req, HttpResponse.BodyHandlers.ofString()).body()
}

internal fun fetchHttpGetAsString(uri: URI): HttpResponse<String> =
    fetchHttpGet(uri, HttpResponse.BodyHandlers.ofString())

internal fun fetchHttpGetAsByteArray(uri: URI): HttpResponse<ByteArray> =
    fetchHttpGet(uri, HttpResponse.BodyHandlers.ofByteArray())

/**
 * Downloads [uri] into [target] atomically.
 *
 * The body is streamed into a temporary file next to [target], and moved to [target] only after the download
 * completes and matches [checksum] if given, so [target] is never left partially written or corrupted.
 *
 * @param checksum the expected digest of the body in hex
 * @param algorithm the algorithm of [checksum], e.g. `SHA-1`
 * @throws HttpStatusException if the status isn't 2xx
 */
internal fun fetchHttpGetToFile(
    uri: URI,
    target: Path,
    checksum: String? = null,
    algorithm: String = "SHA-256",
): Unit = replaceFile(target) { temp ->
    fetchHttpGet(uri, HttpResponse.BodyHandlers.ofFile(temp), FILE_REQUEST_TIMEOUT)
    if (checksum != null) {
        val actual = digestOf(temp, algorithm)
        if (!actual.equals(checksum, ignoreCase = true)) {
            throw IllegalStateException("Checksum mismatch: $uri, expected $algorithm $checksum but was $actual")
        }
    }
}

internal fun digestOf(file: Path, algorithm: String): String {
    val digest = MessageDigest.getInstance(algorithm)
    DigestInputStream(Files.newInputStream(file), digest).use {
        it.transferTo(OutputStream.nullOutputStream())
    }
    return HexFormat.of().formatHex(digest.digest())
}
