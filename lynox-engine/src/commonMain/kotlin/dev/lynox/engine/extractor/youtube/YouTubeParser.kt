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

            ResolvedMedia(
                sourceUrl = sourceUrl,
                title = title,
                durationSeconds = lengthSeconds,
                streams = formatsList
            )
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
        val marker = "ytInitialPlayerResponse = "
        val idx = text.indexOf(marker)
        if (idx != -1) {
            val start = idx + marker.length
            var braceCount = 0
            var inString = false
            var escape = false
            var end = start
            while (end < text.length) {
                val c = text[end]
                if (escape) {
                    escape = false
                } else if (c == '\\') {
                    escape = true
                } else if (c == '"') {
                    inString = !inString
                } else if (!inString) {
                    if (c == '{' || c == '[') braceCount++
                    else if (c == '}' || c == ']') {
                        braceCount--
                        if (braceCount == 0) {
                            end++
                            break
                        }
                    }
                }
                end++
            }
            val jsonString = text.substring(start, end)
            return json.parseToJsonElement(jsonString)
        }

        val firstBrace = text.indexOf('{')
        val lastBrace = text.lastIndexOf('}')
        if (firstBrace != -1 && lastBrace != -1 && lastBrace > firstBrace) {
            return json.parseToJsonElement(text.substring(firstBrace, lastBrace + 1))
        }
        throw IllegalArgumentException("Could not extract JSON payload from response")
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

    private fun parseFormat(obj: JsonObject, isAdaptive: Boolean): MediaStream? {
        val url = obj["url"]?.jsonPrimitive?.content ?: return null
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
            url = url,
            kind = kind,
            mimeType = mimeType,
            codecs = codecs,
            bitrate = bitrate,
            width = width,
            height = height,
            frameRate = fps,
            contentLength = contentLength,
            isDefault = false
        )
    }
}
