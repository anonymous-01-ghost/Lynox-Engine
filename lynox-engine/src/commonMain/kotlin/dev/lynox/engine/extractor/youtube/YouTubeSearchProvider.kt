package dev.lynox.engine.extractor.youtube

import dev.lynox.engine.SearchProvider
import dev.lynox.engine.extractor.ManifestHttpClient
import dev.lynox.engine.extractor.ManifestHttpRequest
import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult
import dev.lynox.engine.model.MediaItem
import dev.lynox.engine.model.SearchPage
import dev.lynox.engine.model.SearchRequest
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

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
        val pageToken = request.pageToken?.takeIf(String::isNotBlank)
        return if (pageToken == null) {
            initialSearch(query, request.pageSize)
        } else {
            continuationSearch(pageToken, request.pageSize)
        }
    }

    private suspend fun initialSearch(
        query: String,
        pageSize: Int
    ): EngineResult<SearchPage<MediaItem>> {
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
                EngineError.ProviderFailure(
                    "HTTP_${response.statusCode}",
                    "YouTube search failed with status ${response.statusCode}"
                )
            )
        }

        val page = try {
            parseSearchPage(extractInitialData(response.body), pageSize)
        } catch (e: Exception) {
            return EngineResult.Failure(
                EngineError.ProviderFailure(
                    "PARSE_ERROR",
                    e.message ?: "Could not parse YouTube search results"
                )
            )
        }
        val context = searchClientContext(response.body)
        val nextPageToken = if (page.continuation != null && context != null) {
            encodePageToken(page.continuation, context.apiKey, context.clientVersion)
        } else {
            null
        }
        return EngineResult.Success(SearchPage(items = page.items, nextPageToken = nextPageToken))
    }

    private suspend fun continuationSearch(
        pageToken: String,
        pageSize: Int
    ): EngineResult<SearchPage<MediaItem>> {
        val context = decodePageToken(pageToken)
            ?: return EngineResult.Failure(
                EngineError.InvalidRequest("Invalid YouTube search page token")
            )
        val requestBody = buildJsonObject {
            put("context", buildJsonObject {
                put("client", buildJsonObject {
                    put("clientName", "WEB")
                    put("clientVersion", context.clientVersion)
                    put("hl", "en")
                    put("gl", "US")
                })
            })
            put("continuation", context.continuation)
        }.toString()
        val headers = defaultHeaders + mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
            "X-Youtube-Client-Name" to "1",
            "X-Youtube-Client-Version" to context.clientVersion,
            "Origin" to "https://www.youtube.com",
            "Referer" to "https://www.youtube.com/"
        )
        val response = try {
            httpClient.get(
                ManifestHttpRequest(
                    url = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false&key=${context.apiKey}",
                    maxResponseChars = maxResponseChars,
                    timeoutMillis = timeoutMillis,
                    headers = headers,
                    method = "POST",
                    body = requestBody
                )
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return EngineResult.Failure(EngineError.Network(e.message))
        }

        if (response.statusCode != 200) {
            return EngineResult.Failure(
                EngineError.ProviderFailure(
                    "HTTP_${response.statusCode}",
                    "YouTube search continuation failed with status ${response.statusCode}"
                )
            )
        }

        val page = try {
            parseSearchPage(json.parseToJsonElement(response.body), pageSize)
        } catch (e: Exception) {
            return EngineResult.Failure(
                EngineError.ProviderFailure(
                    "PARSE_ERROR",
                    e.message ?: "Could not parse YouTube search continuation"
                )
            )
        }
        val nextPageToken = page.continuation?.let {
            encodePageToken(it, context.apiKey, context.clientVersion)
        }
        return EngineResult.Success(SearchPage(items = page.items, nextPageToken = nextPageToken))
    }

    private fun parseSearchPage(payload: JsonElement, pageSize: Int): ParsedSearchPage {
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
            if (items.size >= pageSize) break
        }
        return ParsedSearchPage(items.values.toList(), findContinuationToken(payload))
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

    private fun searchClientContext(html: String): SearchClientContext? {
        val apiKey = API_KEY_PATTERN.find(html)?.groupValues?.getOrNull(1)
            ?.takeIf(String::isNotBlank) ?: return null
        val clientVersion = CLIENT_VERSION_PATTERN.find(html)?.groupValues?.getOrNull(1)
            ?.takeIf(String::isNotBlank) ?: return null
        return SearchClientContext(apiKey, clientVersion)
    }

    private fun encodePageToken(
        continuation: String,
        apiKey: String,
        clientVersion: String
    ): String = json.encodeToString(SearchClientToken(continuation, apiKey, clientVersion))

    private fun decodePageToken(pageToken: String): SearchClientToken? = runCatching {
        json.decodeFromString<SearchClientToken>(pageToken)
    }.getOrNull()?.takeIf {
        it.continuation.isNotBlank() && it.apiKey.isNotBlank() && it.clientVersion.isNotBlank()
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

    private fun findContinuationToken(element: JsonElement): String? {
        when (element) {
            is JsonObject -> {
                val renderer = element["continuationItemRenderer"] as? JsonObject
                if (renderer != null) {
                    val token = renderer["continuationEndpoint"]?.jsonObject
                        ?.get("continuationCommand")?.jsonObject
                        ?.get("token")?.jsonPrimitive?.contentOrNull
                    if (!token.isNullOrBlank()) return token
                }
                element.values.forEach { value ->
                    findContinuationToken(value)?.let { return it }
                }
            }
            is JsonArray -> element.forEach { value ->
                findContinuationToken(value)?.let { return it }
            }
            else -> Unit
        }
        return null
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

    private data class ParsedSearchPage(
        val items: List<MediaItem>,
        val continuation: String?
    )

    private data class SearchClientContext(
        val apiKey: String,
        val clientVersion: String
    )

    @Serializable
    private data class SearchClientToken(
        val continuation: String,
        val apiKey: String,
        val clientVersion: String
    )

    private companion object {
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        val API_KEY_PATTERN = Regex("\"INNERTUBE_API_KEY\"\\s*:\\s*\"([^\"]+)\"")
        val CLIENT_VERSION_PATTERN = Regex("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([^\"]+)\"")
    }
}
