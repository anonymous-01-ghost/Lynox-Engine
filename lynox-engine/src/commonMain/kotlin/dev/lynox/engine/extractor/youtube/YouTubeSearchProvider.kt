package dev.lynox.engine.extractor.youtube

import dev.lynox.engine.SearchProvider
import dev.lynox.engine.extractor.ManifestHttpClient
import dev.lynox.engine.extractor.ManifestHttpRequest
import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult
import dev.lynox.engine.model.MediaItem
import dev.lynox.engine.model.SearchPage
import dev.lynox.engine.model.SearchRequest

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

        val items = parseSearchResults(response.body)
        return EngineResult.Success(SearchPage(items = items, nextPageToken = null))
    }

    private fun parseSearchResults(html: String): List<MediaItem> {
        val items = mutableListOf<MediaItem>()
        val videoIdRegex = """"videoId"\s*:\s*"([a-zA-Z0-9_-]{11})"""".toRegex()
        val titleRegex = """"title"\s*:\s*\{\s*"runs"\s*:\s*\[\s*\{\s*"text"\s*:\s*"([^"]+)"""".toRegex()

        val matches = videoIdRegex.findAll(html).toList()
        val titles = titleRegex.findAll(html).toList()

        for (i in matches.indices) {
            val videoId = matches[i].groupValues[1]
            val title = if (i < titles.size) titles[i].groupValues[1] else "YouTube Video"
            if (items.none { it.id == videoId }) {
                items.add(
                    MediaItem(
                        id = videoId,
                        title = title,
                        thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                        webUrl = "https://www.youtube.com/watch?v=$videoId"
                    )
                )
            }
            if (items.size >= 20) break
        }
        return items
    }
}
