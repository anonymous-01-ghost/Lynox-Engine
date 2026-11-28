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
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "en-US,en;q=0.9",
        "Content-Type" to "application/json"
    )

    override suspend fun resolve(sourceUrl: String): EngineResult<ResolvedMedia> {
        val videoId = YouTubeParser.extractVideoId(sourceUrl)
            ?: return EngineResult.Failure(EngineError.InvalidRequest("Invalid YouTube URL or video ID"))

        val playerApiUrl = "https://www.youtube.com/youtubei/v1/player"
        val requestBody = """
            {
                "context": {
                    "client": {
                        "clientName": "WEB",
                        "clientVersion": "2.20240101.01.00",
                        "hl": "en",
                        "gl": "US"
                    }
                },
                "videoId": "$videoId"
            }
        """.trimIndent()

        val response = try {
            httpClient.get(
                ManifestHttpRequest(
                    url = playerApiUrl,
                    maxResponseChars = maxResponseChars,
                    timeoutMillis = timeoutMillis,
                    headers = defaultHeaders,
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
                EngineError.ProviderFailure("HTTP_${response.statusCode}", "YouTube player API request failed with status ${response.statusCode}")
            )
        }

        val parseResult = YouTubeParser.parsePlayerResponse(response.body, sourceUrl)
        return parseResult.fold(
            onSuccess = { EngineResult.Success(it) },
            onFailure = { EngineResult.Failure(EngineError.ProviderFailure("PARSE_ERROR", it.message ?: "Failed to parse YouTube player response")) }
        )
    }
}
