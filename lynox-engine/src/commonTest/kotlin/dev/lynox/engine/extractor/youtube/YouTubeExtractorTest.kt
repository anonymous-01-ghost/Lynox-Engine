package dev.lynox.engine.extractor.youtube

import dev.lynox.engine.extractor.ManifestHttpClient
import dev.lynox.engine.extractor.ManifestHttpRequest
import dev.lynox.engine.extractor.ManifestHttpResponse
import dev.lynox.engine.model.EngineResult
import dev.lynox.engine.model.SearchRequest
import dev.lynox.engine.extractor.MediaStreamKind
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeExtractorTest {

    @Test
    fun testExtractVideoId() {
        assertEquals("dQw4w9WgXcQ", YouTubeParser.extractVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeParser.extractVideoId("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeParser.extractVideoId("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeParser.extractVideoId("dQw4w9WgXcQ"))
    }

    @Test
    fun testParsePlayerResponse() {
        val sampleJson = """
            {
                "videoDetails": {
                    "videoId": "dQw4w9WgXcQ",
                    "title": "Never Gonna Give You Up",
                    "lengthSeconds": "212",
                    "author": "Rick Astley"
                },
                "streamingData": {
                    "formats": [
                        {
                            "url": "https://example.com/stream1.mp4",
                            "mimeType": "video/mp4; codecs=\"avc1.64001F, mp4a.40.2\"",
                            "bitrate": 500000
                        }
                    ],
                    "adaptiveFormats": [
                        {
                            "url": "https://example.com/audio1.m4a",
                            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                            "bitrate": 128000
                        }
                    ]
                }
            }
        """.trimIndent()

        val result = YouTubeParser.parsePlayerResponse(sampleJson, "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertTrue(result.isSuccess)
        val resolved = result.getOrThrow()
        assertEquals("Never Gonna Give You Up", resolved.title)
        assertEquals(212L, resolved.durationSeconds)
        assertEquals(2, resolved.streams.size)
        assertEquals("audio/mp4", resolved.streams[1].mimeType)
        assertEquals(
            "https://www.youtube.com/",
            resolved.streams[1].httpHeaders["Referer"]
        )
        assertEquals(YOUTUBE_STREAM_USER_AGENT, resolved.streams[1].httpHeaders["User-Agent"])
    }

    @Test
    fun testParsePlayerResponseEmbeddedInHtml() {
        val html = """
            <html><script>
              var ytInitialPlayerResponse = {
                "videoDetails": {
                  "videoId": "dQw4w9WgXcQ",
                  "title": "Embedded response",
                  "lengthSeconds": "42"
                },
                "streamingData": {
                  "adaptiveFormats": [{
                    "url": "https://example.com/audio.m4a",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 128000
                  }]
                }
              };
            </script></html>
        """.trimIndent()

        val result = YouTubeParser.parsePlayerResponse(
            html,
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        )
        assertTrue(result.isSuccess)
        assertEquals("Embedded response", result.getOrThrow().title)
        assertEquals(1, result.getOrThrow().streams.size)
        assertEquals(MediaStreamKind.AUDIO, result.getOrThrow().streams.single().kind)
    }

    @Test
    fun testParsePrecomputedSignatureCipher() {
        val response = """
            {
              "videoDetails": {"title": "Cipher URL"},
              "streamingData": {
                "adaptiveFormats": [{
                  "signatureCipher": "url=https%3A%2F%2Fexample.com%2Faudio.m4a%3Fsource%3Dyt&sp=sig&sig=abc%2F123%3D",
                  "mimeType": "audio/mp4",
                  "bitrate": 128000
                }]
              }
            }
        """.trimIndent()

        val result = YouTubeParser.parsePlayerResponse(
            response,
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        )

        assertTrue(result.isSuccess)
        assertEquals(
            "https://example.com/audio.m4a?source=yt&sig=abc%2F123%3D",
            result.getOrThrow().streams.single().url
        )
    }

    @Test
    fun testEncryptedSignatureCipherIsNotReturnedAsPlayableUrl() {
        val response = """
            {
              "videoDetails": {"title": "Encrypted signature"},
              "streamingData": {
                "adaptiveFormats": [{
                  "signatureCipher": "url=https%3A%2F%2Fexample.com%2Faudio.m4a&sp=sig&s=encrypted-value",
                  "mimeType": "audio/mp4",
                  "bitrate": 128000
                }]
              }
            }
        """.trimIndent()

        val result = YouTubeParser.parsePlayerResponse(
            response,
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        )

        assertTrue(result.isFailure)
    }

    @Test
    fun playerScriptParserFindsPlayerVersionAndTransformFunction() {
        val iframeApi = """var api = "https://www.youtube.com/s/player/abcd1234/player_ias.vflset/en_GB/base.js";"""
        val escapedIframeApi = "var api = \"https:\\/\\/www.youtube.com\\/s\\/player\\/abcd1234\\/player_ias.vflset\\/en_US\\/base.js\";"
        assertEquals("abcd1234", YouTubePlayerScriptParser.extractPlayerId(iframeApi))
        assertEquals("abcd1234", YouTubePlayerScriptParser.extractPlayerId(escapedIframeApi))

        val playerScript = """
            var _yt_player={};(function(g){
              var window=this;
              var transform=function(a,b=void 0,c=void 0){
                var parsed = new URL(a);
                parsed.set("alr","yes");
                return parsed;
              };
              var signatureTimestamp=123456;
            })(_yt_player);
        """.trimIndent()

        assertEquals(123456L, YouTubePlayerScriptParser.signatureTimestamp(playerScript))
        assertEquals("transform", YouTubePlayerScriptParser.transformFunctionName(playerScript))
        val bridged = YouTubePlayerScriptParser.addTransformBridge(playerScript, "transform")
        assertTrue(bridged.contains("window.__lynoxTransform"))
        assertTrue(bridged.contains("YouTube signature deobfuscation function was not found"))
        assertTrue(bridged.contains("window.__lynoxTransformThrottling"))
        assertTrue(bridged.contains("playerUrl[method]();"))
        assertTrue(bridged.contains("return originalUrl.toString();"))
        assertTrue(bridged.indexOf("window.__lynoxTransform") < bridged.indexOf("})(_yt_player)"))
    }

    @Test
    fun playerScriptParserFindsLegacySignatureHelperByUrlMarker() {
        val playerScript = """
            var _yt_player={};(function(g){
              var window=this;
              var QO=function(a){
                var parsed = new URL(a);
                parsed.searchParams.set("sig", "decoded");
                parsed.set("alr","yes");
                g&&parsed.toString();
                return parsed.toString();
              };
              var signatureTimestamp=654321;
            })(_yt_player);
        """.trimIndent()

        val extracted = YouTubePlayerScriptParser.signatureFunction(playerScript)
        assertNotNull(extracted)
        assertEquals("QO", extracted.name)
        val bridged = YouTubePlayerScriptParser.addTransformBridge(playerScript, extracted, "QO")
        assertTrue(bridged.contains("QO(encryptedSignature)"))
        assertTrue(bridged.contains("String(decodedValue)"))
    }
    @Test
    fun playerScriptParserFindsUrlHelperWithoutNativeUrlConstructor() {
        val playerScript = """
            var _yt_player={};(function(g){
              var QO=function(a,b,c){
                var bracePattern = /\{[^}]+\}/g;
                var result = createPlayerUrl(a,b,c);
                result.set("alr","yes");
                g&&result.toString();
                return result;
              };
              var signatureTimestamp=654321;
            })(_yt_player);
        """.trimIndent()

        assertEquals("QO", YouTubePlayerScriptParser.transformFunctionName(playerScript))
        assertEquals(654321L, YouTubePlayerScriptParser.signatureTimestamp(playerScript))
    }

    @Test
    fun playerScriptParserExtractsExactScriptUrlFromEmbedFallback() {
        val embedPage = """
            <html><script>
              var ytcfg = {"jsUrl":"/s/player/abcd1234/player_ias.vflset/en_GB/base.js"};
            </script></html>
        """.trimIndent()

        assertEquals(
            "https://www.youtube.com/s/player/abcd1234/player_ias.vflset/en_GB/base.js",
            YouTubePlayerScriptParser.extractPlayerScriptUrl(embedPage)
        )
        assertEquals(
            "abcd1234",
            YouTubePlayerScriptParser.playerIdFromScriptUrl(
                "https://www.youtube.com/s/player/abcd1234/player_ias.vflset/en_GB/base.js"
            )
        )
    }

    @Test
    fun playerScriptInvocationEscapesJsonAndJavaScriptStrings() {
        val signatureInvocation = YouTubePlayerScriptParser.signatureInvocation(
            url = "https://example.com/audio?a=1&b=two\\value",
            signatureParameter = "sig",
            encryptedSignature = "quoted\"signature"
        )
        val throttlingInvocation = YouTubePlayerScriptParser.throttlingInvocation(
            "https://example.com/audio?n=encoded"
        )
        assertTrue(signatureInvocation.contains("\\\\value"))
        assertTrue(signatureInvocation.contains("quoted"))
        assertTrue(signatureInvocation.startsWith("JSON.stringify(window.__lynoxTransformSignature("))
        assertTrue(throttlingInvocation.startsWith("JSON.stringify(window.__lynoxTransformThrottling("))
    }

    @Test
    fun parserAppliesEncryptedSignatureAndThrottlingTransformBeforeReturningStream() = runTest {
        val response = """
            {
              "videoDetails": {"title": "Transformed audio", "lengthSeconds": "91"},
              "streamingData": {
                "adaptiveFormats": [{
                  "signatureCipher": "url=https%3A%2F%2Fexample.com%2Faudio.m4a%3Ffoo%3D1%26n%3Dobfuscated&sp=sig&s=encrypted-signature",
                  "mimeType": "audio/mp4",
                  "bitrate": 128000
                }]
              }
            }
        """.trimIndent()

        val seen = mutableListOf<Triple<String, String?, String?>>()
        val result = YouTubeParser.parsePlayerResponseWithTransform(
            response,
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        ) { url, parameter, signature ->
            seen += Triple(url, parameter, signature)
            url.replace("n=obfuscated", "n=decoded") + "&sig=decoded-signature"
        }

        assertTrue(result.isSuccess)
        assertEquals(1, seen.size)
        assertTrue(seen.single().first.contains("n=obfuscated"))
        assertEquals("sig", seen.single().second)
        assertEquals("encrypted-signature", seen.single().third)
        assertEquals(
            "https://example.com/audio.m4a?foo=1&n=decoded&sig=decoded-signature",
            result.getOrThrow().streams.single().url
        )
    }

    @Test
    fun parserResolvesSignatureAndThrottlingInSeparateSteps() = runTest {
        val response = """
            {
              "videoDetails": {"title": "Independent transforms"},
              "streamingData": {
                "adaptiveFormats": [{
                  "signatureCipher": "url=https%3A%2F%2Fexample.com%2Faudio.m4a%3Fn%3Dencrypted-n&sp=sig&s=encrypted-s",
                  "mimeType": "audio/mp4",
                  "bitrate": 128000
                }]
              }
            }
        """.trimIndent()

        val operations = mutableListOf<String>()
        val result = YouTubeParser.parsePlayerResponseWithTransforms(
            response,
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            transformSignatureUrl = { url, parameter, encrypted ->
                operations += "signature"
                assertTrue(url.contains("n=encrypted-n"))
                assertEquals("sig", parameter)
                assertEquals("encrypted-s", encrypted)
                url + "&sig=decrypted-s"
            },
            transformThrottlingUrl = { url ->
                operations += "throttling"
                assertTrue(url.contains("sig=decrypted-s"))
                url.replace("n=encrypted-n", "n=decrypted-n")
            }
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf("signature", "throttling"), operations)
        assertEquals(
            "https://example.com/audio.m4a?n=decrypted-n&sig=decrypted-s",
            result.getOrThrow().streams.single().url
        )
    }

    @Test
    fun parserDoesNotReturnDirectUrlWithUnprocessedNParameter() {
        val response = """
            {
              "streamingData": {
                "adaptiveFormats": [{
                  "url": "https://example.com/audio.m4a?n=not-decoded",
                  "mimeType": "audio/mp4",
                  "bitrate": 128000
                }]
              }
            }
        """.trimIndent()

        val result = YouTubeParser.parsePlayerResponse(
            response,
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        )
        assertTrue(result.isFailure)
    }

    @Test
    fun playerScriptParserFindsSignatureAndThrottlingFunctionsIndependently() {
        val playerScript = """
            var _yt_player={};(function(g){
              var window=this;
              var decode=function(a){a=a.split("");a.reverse();return a.join("");};
              var QO=function(a,b,c){
                var result=createPlayerUrl(a,b,c);
                result.set("alr","yes");
                g&&result.toString();
                return result;
              };
              var signatureTimestamp=654321;
              m=decode(decodeURIComponent(h.s));
            })(_yt_player);
        """.trimIndent()

        assertEquals("decode", YouTubePlayerScriptParser.signatureFunction(playerScript)?.name)
        assertEquals("QO", YouTubePlayerScriptParser.transformFunctionName(playerScript))
        val bridged = YouTubePlayerScriptParser.addTransformBridge(
            playerScript,
            "decode",
            "",
            "QO"
        )
        assertTrue(bridged.contains("window.__lynoxTransformSignature"))
        assertTrue(bridged.contains("window.__lynoxTransformThrottling"))
        assertTrue(bridged.contains("decode(encryptedSignature)"))
        assertTrue(bridged.contains("QO("))
    }

    @Test
    fun signatureExtractionIncludesGlobalArrayHelperObjectAndFunctionBody() {
        val playerScript = """
            var _yt_player={};(function(g){
              var U='x;y;z'.split(";");
              var Hh={0:function(a){a.reverse();}};
              var DE=function(dummy,a){a=a.split("");Hh[0](a);return a.join("");};
              var signatureTimestamp=987654;
              x&&(y=DE(2,decodeURIComponent(h.s)));
            })(_yt_player);
        """.trimIndent()

        val extracted = YouTubePlayerScriptParser.signatureFunction(playerScript)
        assertNotNull(extracted)
        assertEquals("DE", extracted.name)
        assertEquals("2,", extracted.prefix)
        assertTrue(extracted.functionSource.contains("DE=function"))
        assertTrue(extracted.dependenciesSource.contains("var U="))
        assertTrue(extracted.dependenciesSource.contains("var Hh="))

        val bridged = YouTubePlayerScriptParser.addTransformBridge(
            playerScript,
            extracted,
            "QO"
        )
        assertTrue(bridged.contains("var U="))
        assertTrue(bridged.contains("var Hh="))
        assertTrue(bridged.contains("var DE=function"))
        assertTrue(bridged.contains("DE(2,encryptedSignature)"))
    }

    @Test
    fun parserSkipsAnUnsupportedFormatAndKeepsOtherPlayableFormats() = runTest {
        val response = """
            {
              "videoDetails": {"title": "Partial formats"},
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "signatureCipher": "url=https%3A%2F%2Fexample.com%2Fbad.m4a&sp=sig&s=bad-signature",
                    "mimeType": "audio/mp4",
                    "bitrate": 64000
                  },
                  {
                    "url": "https://example.com/good.m4a",
                    "mimeType": "audio/mp4",
                    "bitrate": 128000
                  }
                ]
              }
            }
        """.trimIndent()

        val result = YouTubeParser.parsePlayerResponseWithTransform(
            response,
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        ) { _, _, _ -> error("Unsupported signature transform") }

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().streams.size)
        assertTrue(result.getOrThrow().streams.single().url.endsWith("/good.m4a"))
    }

    @Test
    fun testYouTubeMediaResolverWithVisionOsClientAndVisitorData() = runTest {
        val requests = mutableListOf<ManifestHttpRequest>()
        val mockClient = object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest): ManifestHttpResponse {
                requests += request
                return when {
                    request.url.contains("/visitor_id?") -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """{"responseContext":{"visitorData":"visitor-token"}}"""
                    )
                    request.url.contains("/youtubei/v1/player?") -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """
                            {
                              "videoDetails": {
                                "videoId": "dQw4w9WgXcQ",
                                "title": "Test Video",
                                "lengthSeconds": "100"
                              },
                              "streamingData": {
                                "adaptiveFormats": [{
                                  "url": "https://example.com/audio.m4a",
                                  "mimeType": "audio/mp4",
                                  "bitrate": 128000
                                }]
                              }
                            }
                        """.trimIndent()
                    )
                    else -> ManifestHttpResponse(statusCode = 404, body = "")
                }
            }
        }

        val resolver = YouTubeMediaResolver(mockClient)
        val result = resolver.resolve("https://www.youtube.com/watch?v=dQw4w9WgXcQ")

        assertTrue(result is EngineResult.Success)
        assertEquals("Test Video", result.value.title)
        assertEquals(1, result.value.streams.size)
        assertTrue(Regex("[?&]cpn=[A-Za-z0-9_-]{16}").containsMatchIn(result.value.streams.single().url))

        val visitorRequest = requests.single { it.url.contains("/visitor_id?") }
        assertEquals("POST", visitorRequest.method)
        assertTrue(visitorRequest.body.orEmpty().contains("VISIONOS"))
        assertTrue(visitorRequest.body.orEmpty().contains("RealityDevice17,1"))

        val playerRequest = requests.single { it.url.contains("/youtubei/v1/player?") }
        assertTrue(playerRequest.url.startsWith("https://youtubei.googleapis.com/"))
        assertTrue(playerRequest.url.contains("&t="))
        assertTrue(playerRequest.body.orEmpty().contains(""""visitorData": "visitor-token""""))
        assertTrue(playerRequest.body.orEmpty().contains(""""contentCheckOk": true"""))
        assertTrue(playerRequest.body.orEmpty().contains(""""racyCheckOk": true"""))
        assertTrue(Regex(""""cpn": "[A-Za-z0-9_-]{16}"""").containsMatchIn(playerRequest.body.orEmpty()))
    }

    @Test
    fun resolverLoadsPlayerScriptOnlyWhenSignatureAndThrottlingTransformsAreRequired() = runTest {
        val requests = mutableListOf<ManifestHttpRequest>()
        val mockClient = object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest): ManifestHttpResponse {
                requests += request
                return when {
                    request.url.contains("/visitor_id?") -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """{"responseContext":{"visitorData":"visitor-token"}}"""
                    )
                    request.url == "https://www.youtube.com/iframe_api" -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """var player = "https://www.youtube.com/s/player/abcd1234/iframe_api.js";"""
                    )
                    request.url.endsWith("/player_ias.vflset/en_GB/base.js") -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """
                            var _yt_player={};(function(g){
                              var window=this;
                              var decode=function(a){a=a.split("");a.reverse();return a.join("");};
                              var QO=function(a,b,c){
                                var parsed = new URL(a);
                                parsed.set("alr","yes");
                                g&&parsed.toString();
                                return parsed;
                              };
                              var signatureTimestamp=987654;
                              m=decode(decodeURIComponent(h.s));
                            })(_yt_player);
                        """.trimIndent()
                    )
                    request.url.contains("/youtubei/v1/player?") -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """
                            {
                              "videoDetails": {"title": "Resolved audio"},
                              "streamingData": {
                                "adaptiveFormats": [{
                                  "signatureCipher": "url=https%3A%2F%2Fexample.com%2Faudio.m4a%3Fn%3Dobfuscated&sp=sig&s=encrypted-signature",
                                  "mimeType": "audio/mp4",
                                  "bitrate": 128000
                                }]
                              }
                            }
                        """.trimIndent()
                    )
                    else -> ManifestHttpResponse(statusCode = 404, body = "")
                }
            }
        }
        val executedExpressions = mutableListOf<String>()
        val executor = object : YouTubePlayerScriptExecutor {
            override suspend fun execute(playerScript: String, expression: String): String {
                assertTrue(playerScript.contains("window.__lynoxTransformSignature"))
                assertTrue(playerScript.contains("window.__lynoxTransformThrottling"))
                executedExpressions += expression
                return when {
                    expression.contains("__lynoxTransformSignature") -> {
                        assertTrue(expression.contains("encrypted-signature"))
                        "https://example.com/audio.m4a?n=obfuscated&sig=decoded-signature"
                    }
                    expression.contains("__lynoxTransformThrottling") ->
                        "https://example.com/audio.m4a?n=decoded&sig=decoded-signature"
                    else -> error("Unexpected player transform invocation: $expression")
                }
            }
        }

        val resolver = YouTubeMediaResolver(
            httpClient = mockClient,
            playerScriptExecutor = executor
        )
        val result = resolver.resolve("https://www.youtube.com/watch?v=dQw4w9WgXcQ")

        assertTrue(result is EngineResult.Success)
        val streamUrl = result.value.streams.single().url
        assertTrue(streamUrl.startsWith("https://example.com/audio.m4a?n=decoded&sig=decoded-signature"))
        assertTrue(Regex("[?&]cpn=[A-Za-z0-9_-]{16}").containsMatchIn(streamUrl))
        assertEquals(2, executedExpressions.size)
        assertTrue(executedExpressions[0].contains("__lynoxTransformSignature"))
        assertTrue(executedExpressions[1].contains("__lynoxTransformThrottling"))

        val playerRequest = requests.single { it.url.contains("/youtubei/v1/player?") }
        assertTrue(playerRequest.body.orEmpty().contains("visitor-token"))
        assertTrue(playerRequest.body.orEmpty().contains("987654").not())
    }

    @Test
    fun resolverFallsBackToEmbedPageWhenIframePlayerScriptIsIncompatible() = runTest {
        val requests = mutableListOf<ManifestHttpRequest>()
        val mockClient = object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest): ManifestHttpResponse {
                requests += request
                return when {
                    request.url.contains("/visitor_id?") -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """{"responseContext":{"visitorData":"visitor-token"}}"""
                    )
                    request.url == "https://www.youtube.com/iframe_api" -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """var player = "https://www.youtube.com/s/player/abcd1234/iframe_api.js";"""
                    )
                    request.url == "https://www.youtube.com/s/player/abcd1234/player_ias.vflset/en_GB/base.js" ->
                        ManifestHttpResponse(
                            statusCode = 200,
                            body = "HTTP 200 but this player build has no recognized transform helper"
                        )
                    request.url == "https://www.youtube.com/embed/dQw4w9WgXcQ" -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """<script>var ytcfg={"jsUrl":"/s/player/efgh5678/player_ias.vflset/en_GB/base.js"};</script>"""
                    )
                    request.url == "https://www.youtube.com/s/player/efgh5678/player_ias.vflset/en_GB/base.js" ->
                        ManifestHttpResponse(
                            statusCode = 200,
                            body = """
                                var _yt_player={};(function(g){
                                  var window=this;
                                  var QO=function(a,b,c){
                                    var result=createPlayerUrl(a,b,c);
                                    result.set("alr","yes");
                                    g&&result.toString();
                                    return result;
                                  };
                                  var signatureTimestamp=123987;
                                })(_yt_player);
                            """.trimIndent()
                        )
                    request.url.contains("/youtubei/v1/player?") -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """
                            {
                              "videoDetails": {"title": "Embed fallback audio"},
                              "streamingData": {
                                "adaptiveFormats": [{
                                  "url": "https://example.com/audio.m4a?n=encrypted",
                                  "mimeType": "audio/mp4",
                                  "bitrate": 128000
                                }]
                              }
                            }
                        """.trimIndent()
                    )
                    else -> ManifestHttpResponse(statusCode = 404, body = "")
                }
            }
        }
        val executor = object : YouTubePlayerScriptExecutor {
            override suspend fun execute(playerScript: String, expression: String): String {
                assertTrue(expression.contains("__lynoxTransformThrottling"))
                return "https://example.com/audio.m4a?n=decoded"
            }
        }

        val result = YouTubeMediaResolver(mockClient, playerScriptExecutor = executor)
            .resolve("https://www.youtube.com/watch?v=dQw4w9WgXcQ")

        assertTrue(result is EngineResult.Success)
        assertEquals("Embed fallback audio", result.value.title)
        assertTrue(requests.any { it.url == "https://www.youtube.com/embed/dQw4w9WgXcQ" })
        assertTrue(
            requests.any {
                it.url == "https://www.youtube.com/s/player/efgh5678/player_ias.vflset/en_GB/base.js"
            }
        )
        assertTrue(result.value.streams.single().url.contains("n=decoded"))
        assertTrue(result.value.streams.single().url.contains("cpn="))
    }

    @Test
    fun testYouTubeSearchProviderWithMockClient() = runTest {
        val mockClient = object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest): ManifestHttpResponse {
                return ManifestHttpResponse(
                    statusCode = 200,
                    body = """
                        {
                          "contents": {
                            "videoRenderer": {
                              "videoId": "dQw4w9WgXcQ",
                              "title": { "runs": [{ "text": "Never Gonna Give You Up" }] },
                              "ownerText": { "runs": [{ "text": "Rick Astley" }] },
                              "lengthText": { "simpleText": "3:33" },
                              "thumbnail": { "thumbnails": [
                                { "url": "https://img.example/low.jpg" },
                                { "url": "https://img.example/high.jpg" }
                              ]}
                            }
                          }
                        }
                    """.trimIndent()
                )
            }
        }

        val searchProvider = YouTubeSearchProvider(mockClient)
        val result = searchProvider.search(SearchRequest(query = "Rick Astley"))
        assertTrue(result is EngineResult.Success)
        assertEquals(1, result.value.items.size)
        assertEquals("dQw4w9WgXcQ", result.value.items[0].id)
        assertEquals("Never Gonna Give You Up", result.value.items[0].title)
        assertEquals("Rick Astley", result.value.items[0].channelTitle)
        assertEquals(213L, result.value.items[0].durationSeconds)
        assertEquals("https://img.example/high.jpg", result.value.items[0].thumbnailUrl)
    }

    @Test
    fun testYouTubeSearchProviderFollowsContinuationPages() = runTest {
        val initialHtml = """
            <html><script>
            var ytInitialData = {
              "contents": {
                "twoColumnSearchResultsRenderer": {
                  "primaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {"itemSectionRenderer": {"contents": [
                          {"videoRenderer": {
                            "videoId": "aaaaaaaaaaa",
                            "title": {"runs": [{"text": "First"}]},
                            "ownerText": {"runs": [{"text": "Channel A"}]}
                          }}
                        ]}},
                        {"videoRenderer": {
                          "videoId": "bbbbbbbbbbb",
                          "title": {"runs": [{"text": "Second"}]},
                          "ownerText": {"runs": [{"text": "Channel B"}]}
                        }},
                        {"continuationItemRenderer": {"continuationEndpoint": {
                          "continuationCommand": {"token": "initial-continuation"}
                        }}}
                      ]
                    }
                  }
                }
              }
            };
            var config = {
              "INNERTUBE_API_KEY": "test-key",
              "INNERTUBE_CLIENT_VERSION": "2.test"
            };
            </script></html>
        """.trimIndent()
        val secondPage = """
            {
              "onResponseReceivedCommands": [{
                "appendContinuationItemsAction": {
                  "continuationItems": [
                    {"videoRenderer": {
                      "videoId": "ccccccccccc",
                      "title": {"runs": [{"text": "Third"}]},
                      "ownerText": {"runs": [{"text": "Channel C"}]}
                    }},
                    {"continuationItemRenderer": {"continuationEndpoint": {
                      "continuationCommand": {"token": "second-continuation"}
                    }}}
                  ]
                }
              }]
            }
        """.trimIndent()
        val thirdPage = """
            {
              "onResponseReceivedCommands": [{
                "appendContinuationItemsAction": {
                  "continuationItems": [
                    {"videoRenderer": {
                      "videoId": "ddddddddddd",
                      "title": {"runs": [{"text": "Fourth"}]},
                      "ownerText": {"runs": [{"text": "Channel D"}]}
                    }}
                  ]
                }
              }]
            }
        """.trimIndent()
        val requests = mutableListOf<ManifestHttpRequest>()
        val mockClient = object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest): ManifestHttpResponse {
                requests += request
                if (request.method == "GET") {
                    return ManifestHttpResponse(200, initialHtml, "text/html")
                }
                val body = request.body.orEmpty()
                return ManifestHttpResponse(
                    200,
                    if (body.contains("\"second-continuation\"")) thirdPage else secondPage,
                    "application/json"
                )
            }
        }

        val searchProvider = YouTubeSearchProvider(mockClient)
        val first = searchProvider.search(SearchRequest(query = "rick astley", pageSize = 20))
        assertTrue(first is EngineResult.Success)
        assertEquals(2, first.value.items.size)
        assertEquals("First", first.value.items[0].title)
        val firstToken = assertNotNull(first.value.nextPageToken)
        assertEquals("GET", requests[0].method)
        assertEquals("https://www.youtube.com/results?search_query=rick+astley", requests[0].url)

        val second = searchProvider.search(
            SearchRequest(query = "rick astley", pageToken = firstToken, pageSize = 20)
        )
        assertTrue(second is EngineResult.Success)
        assertEquals(1, second.value.items.size)
        assertEquals("Third", second.value.items[0].title)
        val secondToken = assertNotNull(second.value.nextPageToken)
        assertEquals("POST", requests[1].method)
        assertEquals(
            "https://www.youtube.com/youtubei/v1/search?prettyPrint=false&key=test-key",
            requests[1].url
        )
        assertEquals("1", requests[1].headers["X-Youtube-Client-Name"])
        assertEquals("2.test", requests[1].headers["X-Youtube-Client-Version"])
        assertEquals("application/json", requests[1].headers["Content-Type"])
        val continuationBody = assertNotNull(requests[1].body)
        assertTrue(continuationBody.contains("\"continuation\":\"initial-continuation\""))
        assertTrue(continuationBody.contains("\"clientName\":\"WEB\""))
        assertTrue(continuationBody.contains("\"clientVersion\":\"2.test\""))

        val third = searchProvider.search(
            SearchRequest(query = "rick astley", pageToken = secondToken, pageSize = 20)
        )
        assertTrue(third is EngineResult.Success)
        assertEquals(1, third.value.items.size)
        assertEquals("Fourth", third.value.items[0].title)
        assertNull(third.value.nextPageToken)
        assertEquals(3, requests.size)
        assertTrue(requests[2].body.orEmpty().contains("\"continuation\":\"second-continuation\""))
    }


    @Test
    fun parserExtractsStreamExpiryFromSignedUrl() = runTest {
        val response = """
            {
              "videoDetails": {"title": "Expiring audio"},
              "streamingData": {
                "adaptiveFormats": [{
                  "url": "https://example.com/audio.m4a?expire=1893456000&source=youtube",
                  "mimeType": "audio/mp4",
                  "bitrate": 128000
                }]
              }
            }
        """.trimIndent()

        val result = YouTubeParser.parsePlayerResponse(
            response,
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        )

        assertTrue(result.isSuccess)
        assertEquals(1_893_456_000L, result.getOrThrow().expiresAtEpochSeconds)
    }

    @Test
    fun resolverReturnsTypedFailureForRejectedPlayerResponse() = runTest {
        val mockClient = object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest): ManifestHttpResponse =
                when {
                    request.url.contains("/visitor_id?") -> ManifestHttpResponse(
                        statusCode = 200,
                        body = """{"responseContext":{"visitorData":"visitor-token"}}"""
                    )
                    request.url.contains("/youtubei/v1/player?") ->
                        ManifestHttpResponse(statusCode = 403, body = "Forbidden")
                    else -> ManifestHttpResponse(statusCode = 404, body = "")
                }
        }

        val result = YouTubeMediaResolver(mockClient)
            .resolve("https://www.youtube.com/watch?v=dQw4w9WgXcQ")

        assertTrue(result is EngineResult.Failure)
    }

}
