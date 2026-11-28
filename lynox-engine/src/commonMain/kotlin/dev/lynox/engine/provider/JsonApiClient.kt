package dev.lynox.engine.provider

import dev.lynox.engine.extractor.ManifestHttpClient
import dev.lynox.engine.extractor.ManifestHttpRequest
import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Small provider-facing JSON GET client built on the platform HTTP transport.
 *
 * It deliberately owns no sockets and adds no HTTP dependency: applications
 * inject the same native transport used by the engine's manifest resolver.
 */
class JsonApiClient(
    private val httpClient: ManifestHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val maxResponseChars: Int = DEFAULT_MAX_RESPONSE_CHARS,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS
) {
    init {
        require(maxResponseChars in 1..MAX_ALLOWED_RESPONSE_CHARS) {
            "maxResponseChars must be between 1 and $MAX_ALLOWED_RESPONSE_CHARS"
        }
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }
    }

    suspend fun <T> get(
        url: String,
        deserializer: DeserializationStrategy<T>
    ): EngineResult<T> {
        val normalizedUrl = url.trim()
        if (!isHttpUrl(normalizedUrl)) {
            return EngineResult.Failure(
                EngineError.InvalidRequest("url must be an absolute HTTP or HTTPS URL")
            )
        }

        val response = try {
            httpClient.get(
                ManifestHttpRequest(
                    url = normalizedUrl,
                    maxResponseChars = maxResponseChars,
                    timeoutMillis = timeoutMillis
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return EngineResult.Failure(EngineError.Network(failure.message))
        }

        if (response.body.length > maxResponseChars) {
            return EngineResult.Failure(
                EngineError.InvalidRequest("JSON response exceeds the configured response limit")
            )
        }

        when (response.statusCode) {
            in 200..299 -> Unit
            401, 403 -> return EngineResult.Failure(
                EngineError.Unauthorized("API request was not authorized")
            )
            429 -> return EngineResult.Failure(EngineError.QuotaExceeded())
            in 500..599 -> return EngineResult.Failure(
                EngineError.Network("API server returned HTTP ${response.statusCode}")
            )
            else -> return EngineResult.Failure(
                EngineError.ProviderFailure(
                    code = "HTTP_${response.statusCode}",
                    message = "API request failed"
                )
            )
        }

        val contentType = response.contentType?.substringBefore(';')?.trim()?.lowercase()
        if (!contentType.isNullOrEmpty() &&
            contentType != "application/json" &&
            !contentType.endsWith("+json")
        ) {
            return EngineResult.Failure(
                EngineError.InvalidRequest("Response content type is not JSON")
            )
        }

        val finalUrl = response.finalUrl?.trim()
        if (finalUrl != null && !isHttpUrl(finalUrl)) {
            return EngineResult.Failure(
                EngineError.InvalidRequest(
                    "API redirect destination must be an absolute HTTP or HTTPS URL"
                )
            )
        }

        return try {
            EngineResult.Success(json.decodeFromString(deserializer, response.body))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SerializationException) {
            EngineResult.Failure(
                EngineError.ProviderFailure("INVALID_JSON", failure.message)
            )
        } catch (failure: IllegalArgumentException) {
            EngineResult.Failure(
                EngineError.ProviderFailure("INVALID_JSON", failure.message)
            )
        }
    }

    private fun isHttpUrl(value: String): Boolean {
        val hasHttpScheme = value.startsWith("http://", true) ||
            value.startsWith("https://", true)
        if (!hasHttpScheme) return false
        val authority = value.substringAfter("://", "")
            .substringBefore('/').substringBefore('?').substringBefore('#')
        return authority.isNotBlank() && !authority.any(Char::isWhitespace)
    }

    private companion object {
        const val DEFAULT_MAX_RESPONSE_CHARS = 1_000_000
        const val MAX_ALLOWED_RESPONSE_CHARS = 5_000_000
        const val DEFAULT_TIMEOUT_MILLIS = 15_000L
    }
}
