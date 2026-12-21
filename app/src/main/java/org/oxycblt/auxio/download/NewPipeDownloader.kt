/*
 * Copyright (c) 2026 Auxio Project
 * NewPipeDownloader.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.auxio.download

import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as ExtractorRequest
import org.schabi.newpipe.extractor.downloader.Response as ExtractorResponse

class NewPipeDownloader(
    val client: OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
) : Downloader() {

    val streamClient: OkHttpClient =
        client
            .newBuilder()
            .callTimeout(0, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

    internal fun buildOkHttpRequest(request: ExtractorRequest): Request {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataBody = request.dataToSend()

        val okHttpBuilder = Request.Builder().url(url)
        var hasUserAgent = false
        val cookieParts = mutableListOf<String>()

        for ((key, valueList) in headers) {
            if (key.equals("User-Agent", ignoreCase = true)) {
                hasUserAgent = true
            }
            if (key.equals("Cookie", ignoreCase = true)) {
                for (value in valueList) {
                    val trimmed = value.trim()
                    if (trimmed.isNotEmpty()) {
                        cookieParts.add(trimmed)
                    }
                }
                continue
            }
            for (value in valueList) {
                okHttpBuilder.addHeader(key, value)
            }
        }

        if (!hasUserAgent) {
            okHttpBuilder.header("User-Agent", USER_AGENT)
        }

        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT).orEmpty()
        if (isYouTubeHost(host)) {
            val combinedExisting = cookieParts.joinToString("; ")
            if (!combinedExisting.contains("SOCS=") && !combinedExisting.contains("CONSENT=")) {
                cookieParts.add(YOUTUBE_CONSENT_COOKIES)
            }
        }
        if (cookieParts.isNotEmpty()) {
            okHttpBuilder.header("Cookie", cookieParts.joinToString("; "))
        }

        val body = dataBody?.toRequestBody(null)
        when (httpMethod.uppercase(Locale.ROOT)) {
            "GET" -> okHttpBuilder.get()
            "POST" -> okHttpBuilder.post(body ?: "".toRequestBody(null))
            "HEAD" -> okHttpBuilder.head()
            else -> okHttpBuilder.method(httpMethod, body)
        }

        return okHttpBuilder.build()
    }

    override fun execute(request: ExtractorRequest): ExtractorResponse {
        val okHttpRequest = buildOkHttpRequest(request)
        return client.newCall(okHttpRequest).execute().use { response ->
            val responseBodyString = readBoundedBody(response.body)
            val responseCode = response.code
            val responseMessage = response.message
            val responseHeaders = response.headers.toMultimap()
            val latestUrl = response.request.url.toString()

            ExtractorResponse(
                responseCode,
                responseMessage,
                responseHeaders,
                responseBodyString,
                latestUrl,
            )
        }
    }

    private fun readBoundedBody(body: okhttp3.ResponseBody?): String {
        if (body == null) return ""
        val contentLength = body.contentLength()
        if (contentLength > MAX_RESPONSE_BYTES) {
            throw IOException("Extractor response too large: $contentLength bytes")
        }
        val source = body.source()
        source.request(MAX_RESPONSE_BYTES + 1L)
        if (source.buffer.size > MAX_RESPONSE_BYTES) {
            throw IOException("Extractor response exceeded max size of $MAX_RESPONSE_BYTES bytes")
        }
        return body.string()
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"
        const val YOUTUBE_CONSENT_COOKIES =
            "SOCS=CAESEwgDEgk0ODE3Nzk3MjQaAmVuIAEaBgiA_LyaBg; CONSENT=PENDING+987"
        const val YOUTUBE_ORIGIN = "https://www.youtube.com"
        const val YOUTUBE_REFERER = "https://www.youtube.com/"

        private const val MAX_RESPONSE_BYTES = 16L * 1024L * 1024L
        private val instance = NewPipeDownloader()

        fun getInstance(): NewPipeDownloader = instance

        internal fun isYouTubeHost(host: String): Boolean =
            host == "youtube.com" ||
                host.endsWith(".youtube.com") ||
                host == "youtu.be" ||
                host.endsWith(".youtu.be")
    }
}
