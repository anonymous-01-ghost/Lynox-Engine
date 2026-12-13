package dev.lynox.engine.extractor.youtube

import android.content.Context
import dev.lynox.engine.extractor.AndroidManifestHttpClient
import dev.lynox.engine.extractor.ManifestHttpClient
import dev.lynox.engine.extractor.MediaResolver
import dev.lynox.engine.extractor.ResolvedMedia
import dev.lynox.engine.model.EngineResult

/**
 * Ready-to-use Android YouTube resolver.
 *
 * Lynox Engine owns the player-script runtime as well as all extraction logic;
 * callers provide only the engine's HTTP transport.
 */
class AndroidYouTubeMediaResolver(
    context: Context,
    httpClient: ManifestHttpClient = AndroidManifestHttpClient(),
    maxResponseChars: Int = 2_000_000,
    timeoutMillis: Long = 15_000L
) : MediaResolver, AutoCloseable {

    private val scriptExecutor = AndroidYouTubePlayerScriptExecutor(context)
    private val delegate = YouTubeMediaResolver(
        httpClient = httpClient,
        maxResponseChars = maxResponseChars,
        timeoutMillis = timeoutMillis,
        playerScriptExecutor = scriptExecutor
    )

    override suspend fun resolve(sourceUrl: String): EngineResult<ResolvedMedia> =
        delegate.resolve(sourceUrl)

    override fun close() {
        scriptExecutor.close()
    }
}
