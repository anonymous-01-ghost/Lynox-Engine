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
    private val timeoutMillis: Long = 15_000L,
    private val playerScriptExecutor: YouTubePlayerScriptExecutor? = null
) : MediaResolver {

    private val defaultHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36",
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "en-US,en;q=0.9",
        "Content-Type" to "application/json"
    )
    private val playerHeaders = defaultHeaders - "Content-Type"
    private var cachedPlayerScript: YouTubePlayerScript? = null
    private var cachedClientVersion: String? = null
    // NewPipe-style per-player n cache: identical throttling tokens are decoded once.
    private val cachedThrottlingParameters = mutableMapOf<String, String>()

    override suspend fun resolve(sourceUrl: String): EngineResult<ResolvedMedia> {
        val videoId = YouTubeParser.extractVideoId(sourceUrl)
            ?: return EngineResult.Failure(EngineError.InvalidRequest("Invalid YouTube URL or video ID"))

        val script = if (playerScriptExecutor != null) {
            try {
                loadPlayerScript(videoId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return EngineResult.Failure(
                    EngineError.ProviderFailure(
                        "PLAYER_SCRIPT_ERROR",
                        error.message ?: "Could not prepare YouTube player transforms"
                    )
                )
            }
        } else {
            null
        }

        val clientVersion = if (script != null) {
            try {
                loadClientVersion()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return EngineResult.Failure(
                    EngineError.ProviderFailure(
                        "CLIENT_CONFIG_ERROR",
                        error.message ?: "Could not load YouTube's current client version"
                    )
                )
            }
        } else {
            DEFAULT_CLIENT_VERSION
        }
        val requestBody = buildPlayerRequestBody(videoId, script?.signatureTimestamp, clientVersion)
        val response = try {
            httpClient.get(
                ManifestHttpRequest(
                    url = "https://www.youtube.com/youtubei/v1/player",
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
                EngineError.ProviderFailure(
                    "HTTP_" + response.statusCode,
                    "YouTube player API request failed with status " + response.statusCode
                )
            )
        }

        val parseResult = if (script != null && playerScriptExecutor != null) {
            YouTubeParser.parsePlayerResponseWithTransforms(
                response.body,
                sourceUrl,
                transformSignatureUrl = { url, parameter, signature ->
                    playerScriptExecutor.execute(
                        script.executableSource,
                        YouTubePlayerScriptParser.signatureInvocation(url, parameter, signature)
                    ).takeIf(String::isNotBlank)
                },
                transformThrottlingUrl = { url ->
                    val nMatch = Regex("[?&]n=([^&]+)").find(url)
                    if (nMatch == null) {
                        url
                    } else {
                        val obfuscatedN = nMatch.groupValues[1]
                        val cachedN = cachedThrottlingParameters[obfuscatedN]
                        if (cachedN != null) {
                            url.replaceRange(
                                nMatch.range,
                                nMatch.value.substringBefore("n=") + "n=" + cachedN
                            )
                        } else {
                            val transformed = playerScriptExecutor.execute(
                                script.executableSource,
                                YouTubePlayerScriptParser.throttlingInvocation(url)
                            ).takeIf(String::isNotBlank)
                                ?: throw IllegalStateException("YouTube throttling transform returned an empty URL")
                            val decodedN = Regex("[?&]n=([^&]+)").find(transformed)?.groupValues?.get(1)
                                ?: throw IllegalStateException("YouTube throttling transform removed the n parameter")
                            if (decodedN == obfuscatedN) {
                                throw IllegalStateException("YouTube throttling parameter was not transformed")
                            }
                            cachedThrottlingParameters[obfuscatedN] = decodedN
                            transformed
                        }
                    }
                }
            )
        } else {
            YouTubeParser.parsePlayerResponse(response.body, sourceUrl)
        }

        return parseResult.fold(
            onSuccess = { EngineResult.Success(it) },
            onFailure = {
                EngineResult.Failure(
                    EngineError.ProviderFailure(
                        "PARSE_ERROR",
                        it.message ?: "Failed to parse YouTube player response"
                    )
                )
            }
        )
    }

    private suspend fun loadClientVersion(): String {
        cachedClientVersion?.let { return it }

        val response = httpClient.get(
            ManifestHttpRequest(
                url = "https://www.youtube.com/",
                maxResponseChars = maxResponseChars,
                timeoutMillis = timeoutMillis,
                headers = playerHeaders
            )
        )
        if (response.statusCode !in 200..299) {
            throw IllegalStateException("YouTube home page returned HTTP " + response.statusCode)
        }

        val version = Regex(
            """INNERTUBE_CLIENT_VERSION["']?\s*:\s*["']([^"']+)["']"""
        ).find(response.body)?.groupValues?.get(1)
            ?: throw IllegalStateException("YouTube did not expose INNERTUBE_CLIENT_VERSION")

        cachedClientVersion = version
        return version
    }

    private suspend fun loadPlayerScript(videoId: String): YouTubePlayerScript {
        cachedPlayerScript?.takeIf { it.playerId != "unknown" }?.let { return it }
        if (cachedPlayerScript != null) {
            cachedThrottlingParameters.clear()
            cachedPlayerScript = null
        }

        var lastStatus = 0
        var iframePlayerId: String? = null

        // Primary discovery path: YouTube's IFrame API.
        try {
            val iframeResponse = httpClient.get(
                ManifestHttpRequest(
                    url = "https://www.youtube.com/iframe_api",
                    maxResponseChars = maxResponseChars,
                    timeoutMillis = timeoutMillis,
                    headers = playerHeaders
                )
            )
            lastStatus = iframeResponse.statusCode
            if (iframeResponse.statusCode in 200..299) {
                iframePlayerId = YouTubePlayerScriptParser.extractPlayerId(iframeResponse.body)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The embedded watch page below is the supported discovery fallback.
        }

        if (iframePlayerId != null) {
            for (playerUrl in YouTubePlayerScriptParser.playerScriptUrls(iframePlayerId)) {
                val (loaded, status) = downloadCompatiblePlayerScript(playerUrl, iframePlayerId)
                lastStatus = status
                if (loaded != null) {
                    cachedPlayerScript = loaded
                    return loaded
                }
            }
        }

        // Fallback discovery path: extract the exact base.js URL from /embed/{videoId}.
        val embedResponse = try {
            httpClient.get(
                ManifestHttpRequest(
                    url = "https://www.youtube.com/embed/$videoId",
                    maxResponseChars = maxResponseChars,
                    timeoutMillis = timeoutMillis,
                    headers = playerHeaders
                )
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw IllegalStateException(
                "Could not discover YouTube player through IFrame API or embedded watch page",
                error
            )
        }
        lastStatus = embedResponse.statusCode

        if (embedResponse.statusCode in 200..299) {
            val playerUrl = YouTubePlayerScriptParser.extractPlayerScriptUrl(embedResponse.body)
            if (playerUrl != null) {
                val playerId = YouTubePlayerScriptParser.playerIdFromScriptUrl(playerUrl)
                    ?: iframePlayerId
                    ?: "unknown"
                val (loaded, status) = downloadCompatiblePlayerScript(playerUrl, playerId)
                lastStatus = status
                if (loaded != null) {
                    cachedPlayerScript = loaded
                    return loaded
                }
            }
        }

        throw IllegalStateException(
            "Could not load a compatible YouTube player transform script (last HTTP status: " +
                lastStatus + ")"
        )
    }

    private suspend fun downloadCompatiblePlayerScript(
        playerUrl: String,
        playerId: String
    ): Pair<YouTubePlayerScript?, Int> {
        val response = try {
            httpClient.get(
                ManifestHttpRequest(
                    url = playerUrl,
                    maxResponseChars = maxResponseChars,
                    timeoutMillis = timeoutMillis,
                    headers = playerHeaders
                )
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A stale IFrame player path must not prevent the embed-page fallback.
            return null to 0
        }
        if (response.statusCode !in 200..299) return null to response.statusCode

        return try {
            val throttlingFunctionName = YouTubePlayerScriptParser.transformFunctionName(response.body)
                ?: return null to response.statusCode
            val signatureFunction = YouTubePlayerScriptParser.signatureFunction(response.body)
            val timestamp = YouTubePlayerScriptParser.signatureTimestamp(response.body)
            YouTubePlayerScript(
                playerId = playerId,
                url = playerUrl,
                signatureTimestamp = timestamp,
                signatureFunction = signatureFunction,
                throttlingFunctionName = throttlingFunctionName,
                executableSource = YouTubePlayerScriptParser.addTransformBridge(
                    response.body,
                    signatureFunction,
                    throttlingFunctionName
                )
            ) to response.statusCode
        } catch (_: Exception) {
            null to response.statusCode
        }
    }

    private fun buildPlayerRequestBody(
        videoId: String,
        signatureTimestamp: Long?,
        clientVersion: String
    ): String {
        val playbackContext = signatureTimestamp?.let {
            """,
                "playbackContext": {
                    "contentPlaybackContext": {
                        "signatureTimestamp": $it
                    }
                }"""
        }.orEmpty()

        return """
            {
                "context": {
                    "client": {
                        "clientName": "WEB",
                        "clientVersion": "$clientVersion",
                        "hl": "en",
                        "gl": "US"
                    }
                },
                "videoId": "$videoId"$playbackContext
            }
        """.trimIndent()
    }

    private companion object {
        const val DEFAULT_CLIENT_VERSION = "2.20240101.01.00"
    }
}
