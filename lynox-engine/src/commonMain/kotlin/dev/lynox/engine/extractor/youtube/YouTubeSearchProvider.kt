package dev.lynox.engine.extractor.youtube

import dev.lynox.engine.SearchProvider
import dev.lynox.engine.extractor.ManifestHttpClient
import dev.lynox.engine.extractor.ManifestHttpRequest
import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult
import dev.lynox.engine.model.MediaItem
import dev.lynox.engine.model.SearchPage
import dev.lynox.engine.model.SearchRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

class YouTubeSearchProvider(
    private val httpClient: ManifestHttpClient,
    private val maxResponseChars: Int = 2_000_000,
    private val timeoutMillis: Long = 15_000L
) : SearchProvider {

    private val defaultHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9"
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun search(request: SearchRequest): EngineResult<SearchPage<MediaItem>> {
        val query = request.query.trim()
        if (query.isBlank()) {
            return EngineResult.Failure(EngineError.InvalidRequest("Search query cannot be blank"))
        }

        val encodedQuery = query.replace(" ", "+")
        val searchUrl = "https://www.youtube.com/results?search_query=$encodedQuery"

        val response = try {
            httpClient.get(
                ManifestHttpRequest(
                    url = searchUrl,
                    maxResponseChars = maxResponseChars,
                    timeoutMillis = timeoutMillis,
                    headers = defaultHeaders
                )
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return EngineResult.Failure(EngineError.Network(e.message))
        }

        if (response.statusCode != 200) {
            return EngineResult.Failure(
                EngineError.ProviderFailure("HTTP_${response.statusCode}", "YouTube search failed with status ${response.statusCode}")
            )
        }

        val items = try {
            parseSearchResults(response.body)
        } catch (e: Exception) {
            return EngineResult.Failure(
                EngineError.ProviderFailure("PARSE_ERROR", e.message ?: "Could not parse YouTube search results")
            )
        }
        return EngineResult.Success(SearchPage(items = items, nextPageToken = null))
    }

    private fun parseSearchResults(html: String): List<MediaItem> {
        val payload = extractInitialData(html)
        val renderers = mutableListOf<JsonObject>()
        collectVideoRenderers(payload, renderers)

        val items = LinkedHashMap<String, MediaItem>()
        for (renderer in renderers) {
            val id = renderer.string("videoId") ?: continue
            if (!VIDEO_ID.matches(id) || items.containsKey(id)) continue

            val titleObject = renderer["title"] as? JsonObject
            val title = titleObject?.runsText()
                ?: titleObject?.string("simpleText")
                ?: continue
            val channelObject = (renderer["ownerText"] ?: renderer["longBylineText"]) as? JsonObject
            val channel = channelObject?.runsText() ?: channelObject?.string("simpleText")
            val thumbnails = renderer["thumbnail"]?.jsonObject
                ?.get("thumbnails")?.jsonArray
            val thumbnail = thumbnails?.lastOrNull()?.jsonObject?.string("url")
            val duration = renderer["lengthText"]?.jsonObject
                ?.string("simpleText")?.toDurationSeconds()

            items[id] = MediaItem(
                id = id,
                title = title,
                channelTitle = channel,
                durationSeconds = duration,
                thumbnailUrl = thumbnail ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg",
                webUrl = "https://www.youtube.com/watch?v=$id"
            )
            if (items.size >= 20) break
        }
        return items.values.toList()
    }

    private fun extractInitialData(html: String): JsonElement {
        val trimmed = html.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return json.parseToJsonElement(trimmed)
        }

        val markers = listOf("var ytInitialData = ", "ytInitialData = ")
        val markerIndex = markers.asSequence().map { html.indexOf(it) }.firstOrNull { it >= 0 }
            ?: throw IllegalArgumentException("YouTube initial search data was not present")
        val marker = markers.first { html.indexOf(it) == markerIndex }
        val start = markerIndex + marker.length
        var depth = 0
        var inString = false
        var escaped = false
        var end = start
        while (end < html.length) {
            val char = html[end]
            if (escaped) {
                escaped = false
            } else if (char == '\\') {
                escaped = true
            } else if (char == '"') {
                inString = !inString
            } else if (!inString) {
                if (char == '{' || char == '[') depth++
                if (char == '}' || char == ']') {
                    depth--
                    if (depth == 0) {
                        end++
                        break
                    }
                }
            }
            end++
        }
        if (depth != 0) throw IllegalArgumentException("YouTube initial search data was incomplete")
        return json.parseToJsonElement(html.substring(start, end))
    }

    private fun collectVideoRenderers(element: JsonElement, output: MutableList<JsonObject>) {
        when (element) {
            is JsonObject -> {
                val renderer = element["videoRenderer"] as? JsonObject
                if (renderer != null) output += renderer
                element.values.forEach { collectVideoRenderers(it, output) }
            }
            is JsonArray -> element.forEach { collectVideoRenderers(it, output) }
            else -> Unit
        }
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.runsText(): String? =
        this["runs"]?.jsonArray?.firstOrNull()?.jsonObject?.get("text")
            ?.jsonPrimitive?.contentOrNull

    private fun String.toDurationSeconds(): Long? {
        val parts = split(':').map { it.toLongOrNull() ?: return null }
        if (parts.isEmpty() || parts.size > 3) return null
        return parts.fold(0L) { total, part -> total * 60 + part }
    }

    private companion object {
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
