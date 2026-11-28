package dev.lynox.engine

import dev.lynox.engine.extractor.ManifestHttpClient
import dev.lynox.engine.extractor.ManifestHttpRequest
import dev.lynox.engine.extractor.ManifestHttpResponse
import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult
import dev.lynox.engine.provider.JsonApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class JsonApiClientTest {
    @Serializable
    private data class ApiPayload(val id: String, val title: String)

    @Test
    fun decodesJsonThroughInjectedTransport() = runTest {
        var received: ManifestHttpRequest? = null
        val client = JsonApiClient(object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest): ManifestHttpResponse {
                received = request
                return ManifestHttpResponse(
                    statusCode = 200,
                    body = """{"id":"track-1","title":"Example","ignored":true}""",
                    contentType = "application/json; charset=utf-8"
                )
            }
        })

        val result = assertIs<EngineResult.Success<ApiPayload>>(
            client.get("  https://api.example.test/items/1  ", ApiPayload.serializer())
        )

        assertEquals(ApiPayload("track-1", "Example"), result.value)
        assertEquals("https://api.example.test/items/1", received?.url)
        assertEquals(1_000_000, received?.maxResponseChars)
        assertEquals(15_000L, received?.timeoutMillis)
    }

    @Test
    fun acceptsVendorJsonContentType() = runTest {
        val client = JsonApiClient(object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest) =
                ManifestHttpResponse(200, """{"id":"1","title":"A"}""", "application/vnd.example+json")
        })
        assertIs<EngineResult.Success<ApiPayload>>(
            client.get("https://api.example.test/item", ApiPayload.serializer())
        )
    }

    @Test
    fun rejectsInvalidUrlWithoutCallingTransport() = runTest {
        var called = false
        val client = JsonApiClient(object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest): ManifestHttpResponse {
                called = true
                return ManifestHttpResponse(200, """{"id":"1","title":"A"}""")
            }
        })
        val result = assertIs<EngineResult.Failure>(
            client.get("file:///tmp/item.json", ApiPayload.serializer())
        )
        assertIs<EngineError.InvalidRequest>(result.error)
        assertEquals(false, called)
    }

    @Test
    fun mapsUnauthorizedAndQuotaResponses() = runTest {
        val unauthorized = JsonApiClient(object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest) =
                ManifestHttpResponse(401, "{}")
        }).get("https://api.example.test/item", ApiPayload.serializer())
        assertIs<EngineError.Unauthorized>(assertIs<EngineResult.Failure>(unauthorized).error)

        val quota = JsonApiClient(object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest) =
                ManifestHttpResponse(429, "{}")
        }).get("https://api.example.test/item", ApiPayload.serializer())
        assertIs<EngineError.QuotaExceeded>(assertIs<EngineResult.Failure>(quota).error)
    }

    @Test
    fun mapsServerFailuresToNetworkErrors() = runTest {
        val result = JsonApiClient(object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest) =
                ManifestHttpResponse(503, "{}")
        }).get("https://api.example.test/item", ApiPayload.serializer())
        assertIs<EngineError.Network>(assertIs<EngineResult.Failure>(result).error)
    }

    @Test
    fun rejectsNonJsonContentType() = runTest {
        val result = JsonApiClient(object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest) =
                ManifestHttpResponse(200, "<html/>", "text/html")
        }).get("https://api.example.test/item", ApiPayload.serializer())
        assertIs<EngineError.InvalidRequest>(assertIs<EngineResult.Failure>(result).error)
    }

    @Test
    fun reportsMalformedJsonAsProviderFailure() = runTest {
        val result = JsonApiClient(object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest) =
                ManifestHttpResponse(200, """{"id":""", "application/json")
        }).get("https://api.example.test/item", ApiPayload.serializer())
        val error = assertIs<EngineError.ProviderFailure>(
            assertIs<EngineResult.Failure>(result).error
        )
        assertEquals("INVALID_JSON", error.code)
    }

    @Test
    fun rejectsOversizedResponse() = runTest {
        val result = JsonApiClient(
            httpClient = object : ManifestHttpClient {
                override suspend fun get(request: ManifestHttpRequest) =
                    ManifestHttpResponse(200, " ".repeat(101), "application/json")
            },
            maxResponseChars = 100
        ).get("https://api.example.test/item", ApiPayload.serializer())
        assertIs<EngineError.InvalidRequest>(assertIs<EngineResult.Failure>(result).error)
    }

    @Test
    fun propagatesCancellation() = runTest {
        val client = JsonApiClient(object : ManifestHttpClient {
            override suspend fun get(request: ManifestHttpRequest): ManifestHttpResponse {
                throw CancellationException("cancelled")
            }
        })
        assertFailsWith<CancellationException> {
            client.get("https://api.example.test/item", ApiPayload.serializer())
        }
    }
}
