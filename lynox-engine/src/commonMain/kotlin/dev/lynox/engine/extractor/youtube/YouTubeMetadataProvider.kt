package dev.lynox.engine.extractor.youtube

import dev.lynox.engine.MetadataProvider
import dev.lynox.engine.extractor.ManifestHttpClient
import dev.lynox.engine.extractor.ManifestHttpRequest
import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult
import dev.lynox.engine.model.MediaItem

class YouTubeMetadataProvider(
    private val httpClient: ManifestHttpClient,
    private val maxResponseChars: Int = 2_000_000,
    private val timeoutMillis: Long = 15_000L
) : MetadataProvider {

    override suspend fun getMediaInfo(mediaId: String): EngineResult<MediaItem> {
        val videoId = YouTubeParser.extractVideoId(mediaId) ?: mediaId.trim()
        if (videoId.isBlank()) {
            return EngineResult.Failure(EngineError.InvalidRequest("Media ID cannot be blank"))
        }

        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val response = try {
            httpClient.get(
                ManifestHttpRequest(
                    url = watchUrl,
                    maxResponseChars = maxResponseChars,
                    timeoutMillis = timeoutMillis
                )
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return EngineResult.Failure(EngineError.Network(e.message))
        }

        if (response.statusCode != 200) {
            return EngineResult.Failure(
                EngineError.ProviderFailure("HTTP_${response.statusCode}", "YouTube metadata request failed with status ${response.statusCode}")
            )
        }

        val parseResult = YouTubeParser.parseMediaItem(response.body, watchUrl)
        return parseResult.fold(
            onSuccess = { EngineResult.Success(it) },
            onFailure = { EngineResult.Failure(EngineError.ProviderFailure("PARSE_ERROR", it.message ?: "Failed to parse YouTube metadata")) }
        )
    }
}
