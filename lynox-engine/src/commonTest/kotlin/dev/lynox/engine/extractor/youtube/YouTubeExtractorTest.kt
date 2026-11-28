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
    fun testYouTubeMediaResolverWithMockClient() = runTest {
        val mockClient = object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest): ManifestHttpResponse {
                return ManifestHttpResponse(
                    statusCode = 200,
                    body = """
                        {
                            "videoDetails": {
                                "videoId": "dQw4w9WgXcQ",
                                "title": "Test Video",
                                "lengthSeconds": "100"
                            },
                            "streamingData": {
                                "formats": [
                                    {
                                        "url": "https://example.com/video.mp4",
                                        "mimeType": "video/mp4",
                                        "bitrate": 100000
                                    }
                                ]
                            }
                        }
                    """.trimIndent()
                )
            }
        }

        val resolver = YouTubeMediaResolver(mockClient)
        val result = resolver.resolve("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertTrue(result is EngineResult.Success)
        assertEquals("Test Video", result.value.title)
        assertEquals(1, result.value.streams.size)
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
}
