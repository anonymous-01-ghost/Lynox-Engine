package dev.lynox.engine.extractor.youtube

import dev.lynox.engine.extractor.ManifestHttpClient
import dev.lynox.engine.extractor.ManifestHttpRequest
import dev.lynox.engine.extractor.MediaResolver
import dev.lynox.engine.extractor.ResolvedMedia
import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Lynox Engine's YouTube playback resolver: the VisionOS InnerTube player
 * response first, then on-demand signature and n-parameter deobfuscation using
 * the player base.js, all resolved by this library's own parser and bridge.
 */
class YouTubeMediaResolver(
    private val httpClient: ManifestHttpClient,
    private val maxResponseChars: Int = 2_000_000,
    private val timeoutMillis: Long = 15_000L,
    private val playerScriptExecutor: YouTubePlayerScriptExecutor? = null
) : MediaResolver {

    private val visionOsUserAgent =
        "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; US)"
    private val visionOsHeaders = mapOf(
        "User-Agent" to visionOsUserAgent,
        "X-Goog-Api-Format-Version" to "2",
        "Accept" to "application/json",
        "Content-Type" to "application/json"
    )

    private val playerScriptHeaders = mapOf(
        "User-Agent" to YOUTUBE_STREAM_USER_AGENT,
        "Accept" to "*/*",
        "Accept-Language" to "en-US,en;q=0.9"
    )

    private var cachedPlayerScript: YouTubePlayerScript? = null
    private val cachedThrottlingParameters = mutableMapOf<String, String>()

    override suspend fun resolve(sourceUrl: String): EngineResult<ResolvedMedia> {
        val videoId = YouTubeParser.extractVideoId(sourceUrl)
            ?: return EngineResult.Failure(EngineError.InvalidRequest("Invalid YouTube URL or video ID"))

        val contentPlaybackNonce = randomToken(16)
        val visitorData = try {
            loadVisionOsVisitorData()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return EngineResult.Failure(
                EngineError.ProviderFailure(
                    "VISITOR_DATA_ERROR",
                    error.message ?: "Could not obtain YouTube visitorData"
                )
            )
        }

        val playerResponse = try {
            httpClient.get(
                ManifestHttpRequest(
                    url = "https://youtubei.googleapis.com/youtubei/v1/player" +
                        "?prettyPrint=false&t=${randomToken(12)}&id=${videoId}",
                    maxResponseChars = maxResponseChars,
                    timeoutMillis = timeoutMillis,
                    headers = visionOsHeaders,
                    method = "POST",
                    body = buildVisionOsPlayerRequestBody(videoId, visitorData, contentPlaybackNonce)
                )
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return EngineResult.Failure(EngineError.Network(error.message))
        }

        if (playerResponse.statusCode != 200) {
            return EngineResult.Failure(
                EngineError.ProviderFailure(
                    "HTTP_${playerResponse.statusCode}",
                    "YouTube VisionOS player request failed with status ${playerResponse.statusCode}"
                )
            )
        }

        var scriptForResponse: YouTubePlayerScript? = null
        suspend fun playerScript(): YouTubePlayerScript {
            scriptForResponse?.let { return it }
            val loaded = loadPlayerScript(videoId)
            scriptForResponse = loaded
            return loaded
        }

        val parseResult = YouTubeParser.parsePlayerResponseWithTransforms(
            playerResponse.body,
            sourceUrl,
            transformSignatureUrl = { url, parameter, encryptedSignature ->
                val executor = playerScriptExecutor
                    ?: throw IllegalStateException("A JavaScript runtime is required to decode YouTube signatures")
                val script = playerScript()
                if (script.signatureFunction == null) {
                    throw IllegalStateException("YouTube signature deobfuscation function was not found")
                }
                executor.execute(
                    script.executableSource,
                    YouTubePlayerScriptParser.signatureInvocation(url, parameter, encryptedSignature)
                ).takeIf(String::isNotBlank)
            },
            transformThrottlingUrl = transform@ { url ->
                val nMatch = Regex("[?&]n=([^&]+)").find(url) ?: return@transform url
                val encryptedN = nMatch.groupValues[1]
                val cachedN = cachedThrottlingParameters[encryptedN]
                if (cachedN != null) {
                    url.replaceRange(
                        nMatch.range,
                        nMatch.value.substringBefore("n=") + "n=" + cachedN
                    )
                } else {
                    val executor = playerScriptExecutor
                        ?: throw IllegalStateException("A JavaScript runtime is required to decode YouTube throttling parameters")
                    val script = playerScript()
                    val transformed = executor.execute(
                        script.executableSource,
                        YouTubePlayerScriptParser.throttlingInvocation(url)
                    ).takeIf(String::isNotBlank)
                        ?: throw IllegalStateException("YouTube throttling transform returned an empty URL")
                    val decodedN = Regex("[?&]n=([^&]+)").find(transformed)?.groupValues?.get(1)
                        ?: throw IllegalStateException("YouTube throttling transform removed the n parameter")
                    if (decodedN == encryptedN) {
                        throw IllegalStateException("YouTube throttling parameter was not transformed")
                    }
                    cachedThrottlingParameters[encryptedN] = decodedN
                    transformed
                }
            },
            contentPlaybackNonce = contentPlaybackNonce
        )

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

    private suspend fun loadVisionOsVisitorData(): String {
        val response = httpClient.get(
            ManifestHttpRequest(
                url = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false",
                maxResponseChars = maxResponseChars,
                timeoutMillis = timeoutMillis,
                headers = visionOsHeaders,
                method = "POST",
                body = buildVisionOsContext(visitorData = null)
            )
        )
        if (response.statusCode !in 200..299) {
            throw IllegalStateException("YouTube visitor_id request returned HTTP ${response.statusCode}")
        }

        return runCatching {
            Json.parseToJsonElement(response.body)
                .jsonObject["responseContext"]!!.jsonObject["visitorData"]!!.jsonPrimitive.content
        }.getOrNull()?.takeIf(String::isNotBlank)
            ?: throw IllegalStateException("YouTube visitor_id response did not contain visitorData")
    }

    private fun buildVisionOsPlayerRequestBody(
        videoId: String,
        visitorData: String,
        contentPlaybackNonce: String
    ): String {
        val context = buildVisionOsContext(visitorData)
        return context.dropLast(1) + """,
            "videoId": "${jsonEscape(videoId)}",
            "cpn": "${jsonEscape(contentPlaybackNonce)}",
            "contentCheckOk": true,
            "racyCheckOk": true
        }"""
    }

    private fun buildVisionOsContext(visitorData: String?): String {
        val visitorField = visitorData?.let {
            ",\n                  \"visitorData\": \"${jsonEscape(it)}\""
        }.orEmpty()
        return """
            {
              "context": {
                "client": {
                  "clientName": "VISIONOS",
                  "clientVersion": "1.04",
                  "clientScreen": "WATCH",
                  "platform": "MOBILE"${visitorField},
                  "deviceMake": "Apple",
                  "deviceModel": "RealityDevice17,1",
                  "osName": "visionOS",
                  "osVersion": "26.6.0.23O770",
                  "hl": "en",
                  "gl": "US",
                  "utcOffsetMinutes": 0
                },
                "request": {
                  "internalExperimentFlags": [],
                  "useSsl": true
                },
                "user": {
                  "lockedSafetyMode": false
                }
              }
            }
        """.trimIndent()
    }

    private fun jsonEscape(value: String): String = buildString(value.length) {
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char.code < 0x20) {
                    append("\\u")
                    append(char.code.toString(16).padStart(4, '0'))
                } else append(char)
            }
        }
    }

    private fun randomToken(length: Int): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        return buildString(length) {
            repeat(length) { append(alphabet[kotlin.random.Random.nextInt(alphabet.length)]) }
        }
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
                    headers = playerScriptHeaders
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
                    headers = playerScriptHeaders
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
                    headers = playerScriptHeaders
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
            val signatureFunction = YouTubePlayerScriptParser.signatureFunction(response.body)
            if (throttlingFunctionName == null && signatureFunction == null) {
                return null to response.statusCode
            }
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


}
