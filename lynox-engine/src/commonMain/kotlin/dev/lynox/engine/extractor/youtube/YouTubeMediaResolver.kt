package dev.lynox.engine.extractor.youtube

import dev.lynox.engine.extractor.ManifestHttpClient
import dev.lynox.engine.extractor.ManifestHttpRequest
import dev.lynox.engine.extractor.MediaResolver
import dev.lynox.engine.extractor.ResolvedMedia
import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult

class YouTubeMediaResolver(
    private val httpClient: ManifestHttpClient,
    private val maxResponseChars: Int = 2_000_000,
    private val timeoutMillis: Long = 15_000L
) : MediaResolver {

    private val defaultHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9"
    )

    override suspend fun resolve(sourceUrl: String): EngineResult<ResolvedMedia> {
        val videoId = YouTubeParser.extractVideoId(sourceUrl)
            ?: return EngineResult.Failure(EngineError.InvalidRequest("Invalid YouTube URL or video ID"))

        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val response = try {
            httpClient.get(
                ManifestHttpRequest(
                    url = watchUrl,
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
                EngineError.ProviderFailure("HTTP_${response.statusCode}", "YouTube request failed with status ${response.statusCode}")
            )
        }

        val parseResult = YouTubeParser.parsePlayerResponse(response.body, sourceUrl)
        return parseResult.fold(
            onSuccess = { EngineResult.Success(it) },
            onFailure = { EngineResult.Failure(EngineError.ProviderFailure("PARSE_ERROR", it.message ?: "Failed to parse YouTube player response")) }
        )
    }
}
