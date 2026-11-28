package dev.lynox.engine.extractor.youtube

import dev.lynox.engine.extractor.MediaStream
import dev.lynox.engine.extractor.MediaStreamKind
import dev.lynox.engine.extractor.ResolvedMedia
import dev.lynox.engine.model.MediaItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal const val YOUTUBE_STREAM_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"

object YouTubeParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun extractVideoId(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.length == 11 && trimmed.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            return trimmed
        }
        val patterns = listOf(
            "v=",
            "youtu.be/",
            "embed/",
            "shorts/"
        )
        for (pattern in patterns) {
            val index = trimmed.indexOf(pattern)
            if (index != -1) {
                val start = index + pattern.length
                var end = start
                while (end < trimmed.length && trimmed[end] != '?' && trimmed[end] != '&' && trimmed[end] != '#') {
                    end++
                }
                val id = trimmed.substring(start, end)
                if (id.length >= 11) {
                    return id.substring(0, 11)
                }
            }
        }
        return null
    }

    fun parsePlayerResponse(htmlOrJson: String, sourceUrl: String): Result<ResolvedMedia> {
        return runCatching {
            val rootElement = extractJsonPayload(htmlOrJson)
            val playerResponse = if (rootElement is JsonObject && rootElement.containsKey("streamingData")) {
                rootElement
            } else {
                findStreamingDataRoot(rootElement) ?: throw IllegalArgumentException("Could not find streamingData in YouTube response")
            }

            val videoDetails = playerResponse["videoDetails"]?.jsonObject
            val title = videoDetails?.get("title")?.jsonPrimitive?.content ?: "YouTube Video"
            val lengthSeconds = videoDetails?.get("lengthSeconds")?.jsonPrimitive?.content?.toLongOrNull()

            val streamingData = playerResponse["streamingData"]?.jsonObject
                ?: throw IllegalArgumentException("streamingData is missing")

            val formatsList = mutableListOf<MediaStream>()

            val formats = streamingData["formats"]?.jsonArray.orEmpty()
            for (fmt in formats) {
                parseFormat(fmt.jsonObject, isAdaptive = false)?.let { formatsList.add(it) }
            }

            val adaptiveFormats = streamingData["adaptiveFormats"]?.jsonArray.orEmpty()
            for (fmt in adaptiveFormats) {
                parseFormat(fmt.jsonObject, isAdaptive = true)?.let { formatsList.add(it) }
            }

            if (formatsList.isEmpty()) {
                throw IllegalArgumentException("No playable media streams found for YouTube video")
            }

            // Extract expiry from streams if available (e.g., expire= parameter)
            var expiresAt: Long? = null
            for (stream in formatsList) {
                val expireMatch = "expire=([0-9]+)".toRegex().find(stream.url)
                if (expireMatch != null) {
                    expiresAt = expireMatch.groupValues[1].toLongOrNull()
                    break
                }
            }

            ResolvedMedia(
                sourceUrl = sourceUrl,
                title = title,
                durationSeconds = lengthSeconds,
                streams = formatsList,
                expiresAtEpochSeconds = expiresAt
            )
        }
    }


    /**
     * Parses stream formats while applying YouTube's encrypted signature and throttling
     * transformations as independent operations.
     */
    suspend fun parsePlayerResponseWithTransforms(
        htmlOrJson: String,
        sourceUrl: String,
        transformSignatureUrl: suspend (
            url: String,
            signatureParameter: String,
            encryptedSignature: String
        ) -> String?,
        transformThrottlingUrl: suspend (url: String) -> String?,
        contentPlaybackNonce: String? = null
    ): Result<ResolvedMedia> {
        return parsePlayerResponseWithTransform(
            htmlOrJson,
            sourceUrl,
            transform@ { url, parameter, encryptedSignature ->
                var resolvedUrl = url
                if (!encryptedSignature.isNullOrBlank()) {
                    resolvedUrl = transformSignatureUrl(
                        resolvedUrl,
                        parameter ?: "signature",
                        encryptedSignature
                    )?.takeIf(String::isNotBlank) ?: return@transform null
                }
                if (containsNParameter(resolvedUrl)) {
                    resolvedUrl = transformThrottlingUrl(resolvedUrl)
                        ?.takeIf(String::isNotBlank) ?: return@transform null
                }
                resolvedUrl
            },
            contentPlaybackNonce
        )
    }

    /**
     * Parses a player response and resolves signature and throttling transformations
     * before exposing stream URLs to the caller.
     */
    suspend fun parsePlayerResponseWithTransform(
        htmlOrJson: String,
        sourceUrl: String,
        transformUrl: suspend (url: String, signatureParameter: String?, encryptedSignature: String?) -> String?,
        contentPlaybackNonce: String? = null
    ): Result<ResolvedMedia> {
        return try {
            val rootElement = extractJsonPayload(htmlOrJson)
            val playerResponse = if (rootElement is JsonObject && rootElement.containsKey("streamingData")) {
                rootElement
            } else {
                findStreamingDataRoot(rootElement)
                    ?: throw IllegalArgumentException("Could not find streamingData in YouTube response")
            }

            val videoDetails = playerResponse["videoDetails"]?.jsonObject
            val title = videoDetails?.get("title")?.jsonPrimitive?.content ?: "YouTube Video"
            val lengthSeconds = videoDetails?.get("lengthSeconds")?.jsonPrimitive?.content?.toLongOrNull()
            val streamingData = playerResponse["streamingData"]?.jsonObject
                ?: throw IllegalArgumentException("streamingData is missing")

            val streams = mutableListOf<MediaStream>()
            val transformFailures = mutableListOf<String>()
            val formatGroups = listOf(
                (streamingData["formats"]?.jsonArray.orEmpty()) to false,
                (streamingData["adaptiveFormats"]?.jsonArray.orEmpty()) to true
            )

            for ((formats, isAdaptive) in formatGroups) {
                for (element in formats) {
                    try {
                        val format = element.jsonObject
                        val directUrl = format["url"]?.jsonPrimitive?.content
                        val cipherValue = format["signatureCipher"]?.jsonPrimitive?.content
                            ?: format["cipher"]?.jsonPrimitive?.content
                        val cipher = cipherValue?.let(::parseCipherFields)

                        var candidateUrl = directUrl ?: cipher?.url ?: continue
                        val encryptedSignature = cipher?.encryptedSignature
                        val signatureParameter = cipher?.parameterName

                        if (cipher != null && encryptedSignature.isNullOrBlank()) {
                            val plainSignature = cipher.signature ?: continue
                            candidateUrl = appendSignature(
                                candidateUrl,
                                signatureParameter ?: "signature",
                                plainSignature
                            )
                        }

                        if (!encryptedSignature.isNullOrBlank() || containsNParameter(candidateUrl)) {
                            candidateUrl = transformUrl(
                                candidateUrl,
                                signatureParameter.takeIf { !encryptedSignature.isNullOrBlank() },
                                encryptedSignature
                            )?.takeIf(String::isNotBlank)
                                ?: throw IllegalArgumentException("Player transform returned an empty stream URL")
                        }

                        if (!contentPlaybackNonce.isNullOrBlank()) {
                            candidateUrl = appendQueryParameter(candidateUrl, "cpn", contentPlaybackNonce)
                        }
                        parseFormat(format, isAdaptive, candidateUrl)?.let(streams::add)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        // A malformed or unsupported itag must not discard other playable formats.
                        transformFailures += (error.message ?: error::class.simpleName ?: "format error")
                    }
                }
            }

            if (streams.isEmpty()) {
                val detail = transformFailures.distinct().take(4).joinToString("; ")
                throw IllegalArgumentException(
                    if (detail.isBlank()) "No playable media streams found in YouTube streamingData"
                    else "No playable media streams found; format transforms failed: $detail"
                )
            }

            val expiresAt = streams.firstNotNullOfOrNull { stream ->
                Regex("expire=([0-9]+)").find(stream.url)?.groupValues?.get(1)?.toLongOrNull()
            }

            Result.success(
                ResolvedMedia(
                    sourceUrl = sourceUrl,
                    title = title,
                    durationSeconds = lengthSeconds,
                    streams = streams,
                    expiresAtEpochSeconds = expiresAt
                )
            )
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    fun parseMediaItem(htmlOrJson: String, sourceUrl: String): Result<MediaItem> {
        return runCatching {
            val rootElement = extractJsonPayload(htmlOrJson)
            val playerResponse = if (rootElement is JsonObject && rootElement.containsKey("videoDetails")) {
                rootElement
            } else {
                findVideoDetailsRoot(rootElement) ?: rootElement
            }

            val playerObj = playerResponse as? JsonObject ?: throw IllegalArgumentException("Invalid player JSON")
            val videoDetails = playerObj["videoDetails"]?.jsonObject ?: playerObj
            val videoId = videoDetails["videoId"]?.jsonPrimitive?.content ?: extractVideoId(sourceUrl) ?: "unknown"
            val title = videoDetails["title"]?.jsonPrimitive?.content ?: "YouTube Video"
            val author = videoDetails["author"]?.jsonPrimitive?.content
            val lengthSeconds = videoDetails["lengthSeconds"]?.jsonPrimitive?.content?.toLongOrNull()

            val thumbnails = videoDetails["thumbnail"]?.jsonObject?.get("thumbnails")?.jsonArray
            val thumbnailUrl = thumbnails?.lastOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.content

            MediaItem(
                id = videoId,
                title = title,
                description = videoDetails["shortDescription"]?.jsonPrimitive?.content,
                channelId = null,
                channelTitle = author,
                durationSeconds = lengthSeconds,
                thumbnailUrl = thumbnailUrl,
                webUrl = sourceUrl
            )
        }
    }

    private fun extractJsonPayload(text: String): JsonElement {
        val trimmed = text.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return json.parseToJsonElement(trimmed)
        }

        val markers = listOf(
            "ytInitialPlayerResponse",
            "\"playerResponse\""
        )
        for (marker in markers) {
            val markerIndex = text.indexOf(marker)
            if (markerIndex < 0) continue
            val markerEnd = markerIndex + marker.length
            var start = markerEnd
            while (start < text.length && text[start].isWhitespace()) start++
            if (start < text.length && (text[start] == ':' || text[start] == '=')) {
                start++
            } else {
                continue
            }
            while (start < text.length && text[start].isWhitespace()) start++
            if (start >= text.length || text[start] != '{') continue

            var depth = 0
            var inString = false
            var escaped = false
            var end = start
            while (end < text.length) {
                val c = text[end]
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = !inString
                } else if (!inString) {
                    if (c == '{' || c == '[') depth++
                    else if (c == '}' || c == ']') {
                        depth--
                        if (depth == 0) {
                            end++
                            return json.parseToJsonElement(text.substring(start, end))
                        }
                    }
                }
                end++
            }
        }
        throw IllegalArgumentException("YouTube player response JSON was not found in the page")
    }

    private fun findStreamingDataRoot(element: JsonElement): JsonObject? {
        if (element is JsonObject) {
            if (element.containsKey("streamingData")) return element
            for ((_, v) in element) {
                val found = findStreamingDataRoot(v)
                if (found != null) return found
            }
        } else if (element is kotlinx.serialization.json.JsonArray) {
            for (item in element) {
                val found = findStreamingDataRoot(item)
                if (found != null) return found
            }
        }
        return null
    }

    private fun findVideoDetailsRoot(element: JsonElement): JsonObject? {
        if (element is JsonObject) {
            if (element.containsKey("videoDetails")) return element
            for ((_, v) in element) {
                val found = findVideoDetailsRoot(v)
                if (found != null) return found
            }
        } else if (element is kotlinx.serialization.json.JsonArray) {
            for (item in element) {
                val found = findVideoDetailsRoot(item)
                if (found != null) return found
            }
        }
        return null
    }

    private fun parseFormat(obj: JsonObject, isAdaptive: Boolean, resolvedUrl: String? = null): MediaStream? {
        val rawUrl = resolvedUrl ?: obj["url"]?.jsonPrimitive?.content ?: run {
            val cipher = obj["signatureCipher"]?.jsonPrimitive?.content
                ?: obj["cipher"]?.jsonPrimitive?.content
                ?: return null
            extractUrlFromCipher(cipher)
        } ?: return null

        // Never expose a throttled URL as a playable stream when no player
        // script executor has transformed its n parameter.
        if (resolvedUrl == null && containsNParameter(rawUrl)) return null

        val mimeTypeFull = obj["mimeType"]?.jsonPrimitive?.content ?: "video/mp4"
        val mimeType = mimeTypeFull.substringBefore(';').trim()
        val codecs = mimeTypeFull.substringAfter("codecs=", "").trim().removeSurrounding("\"")
            .ifEmpty { null }

        val bitrate = obj["bitrate"]?.jsonPrimitive?.content?.toLongOrNull()
        val contentLength = obj["contentLength"]?.jsonPrimitive?.content?.toLongOrNull()
        val width = obj["width"]?.jsonPrimitive?.content?.toIntOrNull()
        val height = obj["height"]?.jsonPrimitive?.content?.toIntOrNull()
        val fps = obj["fps"]?.jsonPrimitive?.content?.toFloatOrNull()

        val kind = when {
            mimeType.startsWith("audio/") -> MediaStreamKind.AUDIO
            mimeType.startsWith("video/") -> {
                if (isAdaptive && width == null && height == null) MediaStreamKind.VIDEO
                else MediaStreamKind.AUDIO_VIDEO
            }
            else -> MediaStreamKind.AUDIO_VIDEO
        }

        return MediaStream(
            url = rawUrl,
            kind = kind,
            mimeType = mimeType,
            codecs = codecs,
            bitrate = bitrate,
            width = width,
            height = height,
            frameRate = fps,
            contentLength = contentLength,
            isDefault = false,
            httpHeaders = mapOf(
                "User-Agent" to YOUTUBE_STREAM_USER_AGENT,
                "Referer" to "https://www.youtube.com/",
                "Origin" to "https://www.youtube.com"
            )
        )
    }


    private data class CipherFields(
        val url: String,
        val encryptedSignature: String?,
        val signature: String?,
        val parameterName: String?
    )

    private fun parseCipherFields(cipher: String): CipherFields? {
        val fields = cipher.split('&').mapNotNull { part ->
            val separator = part.indexOf('=')
            if (separator <= 0) null
            else urlDecode(part.substring(0, separator)) to urlDecode(part.substring(separator + 1))
        }.toMap()

        val url = fields["url"] ?: return null
        if (!url.startsWith("https://", ignoreCase = true) &&
            !url.startsWith("http://", ignoreCase = true)
        ) return null

        val parameterName = fields["sp"]?.takeIf {
            it.matches(Regex("[A-Za-z0-9_]+"))
        } ?: "signature"

        return CipherFields(
            url = url,
            encryptedSignature = fields["s"]?.takeIf(String::isNotBlank),
            signature = (fields["sig"] ?: fields["signature"])?.takeIf(String::isNotBlank),
            parameterName = parameterName
        )
    }

    private fun containsNParameter(url: String): Boolean =
        Regex("[?&]n=[^&]+").containsMatchIn(url)

    private fun appendSignature(url: String, parameter: String, signature: String): String {
        val separator = if ('?' in url) '&' else '?'
        return url + separator + parameter + "=" + encodeQueryComponent(signature)
    }

    private fun appendQueryParameter(url: String, parameter: String, value: String): String {
        if (Regex("[?&]${Regex.escape(parameter)}=").containsMatchIn(url)) return url
        val separator = if ('?' in url) '&' else '?'
        return url + separator + parameter + "=" + encodeQueryComponent(value)
    }

    /**
     * Parses YouTube's form-encoded signatureCipher. A plain URL is only
     * playable when YouTube supplied an already-computed signature (sig or
     * signature). The encrypted "s" value must never be mistaken for a valid
     * signature; it requires the player-script transform and is rejected here.
     */
    private fun extractUrlFromCipher(cipher: String): String? {
        val fields = cipher.split('&').mapNotNull { part ->
            val separator = part.indexOf('=')
            if (separator <= 0) null
            else urlDecode(part.substring(0, separator)) to part.substring(separator + 1)
        }.toMap()

        val encodedUrl = fields["url"] ?: return null
        val url = urlDecode(encodedUrl)
        if (!url.startsWith("https://", ignoreCase = true) &&
            !url.startsWith("http://", ignoreCase = true)
        ) return null

        // An encrypted signature is not interchangeable with a precomputed one.
        if (!fields["s"].isNullOrBlank()) return null

        val signature = fields["sig"] ?: fields["signature"] ?: return null
        if (signature.isBlank()) return null
        val parameterName = fields["sp"]?.let(::urlDecode)?.takeIf {
            it.matches(Regex("[A-Za-z0-9_]+"))
        } ?: "signature"

        val separator = if ('?' in url) '&' else '?'
        return "$url$separator$parameterName=${encodeQueryComponent(urlDecode(signature))}"
    }

    /** Decodes application/x-www-form-urlencoded data without JVM-only APIs. */
    private fun urlDecode(value: String): String {
        val output = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char == '+' ) {
                output.append(' ')
                index++
            } else if (char == '%' && index + 2 < value.length) {
                val high = value[index + 1].digitToIntOrNull(16)
                val low = value[index + 2].digitToIntOrNull(16)
                if (high != null && low != null) {
                    output.append((high * 16 + low).toChar())
                    index += 3
                } else {
                    output.append(char)
                    index++
                }
            } else {
                output.append(char)
                index++
            }
        }
        return output.toString()
    }

    private fun encodeQueryComponent(value: String): String {
        val hex = "0123456789ABCDEF"
        return buildString(value.length) {
            value.encodeToByteArray().forEach { byte ->
                val unsigned = byte.toInt() and 0xFF
                val char = unsigned.toChar()
                if (unsigned in 0x41..0x5A || unsigned in 0x61..0x7A ||
                    unsigned in 0x30..0x39 || char in "-._~"
                ) {
                    append(char)
                } else {
                    append('%')
                    append(hex[unsigned ushr 4])
                    append(hex[unsigned and 0x0F])
                }
            }
        }
    }
}
