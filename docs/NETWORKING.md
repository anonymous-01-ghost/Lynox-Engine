# Networking boundary

The Lynox Engine core is transport-neutral. It does not bundle Ktor, an HTTP engine, a hosted backend, or a source API client.

Each source adapter chooses and owns the networking implementation appropriate for its platform and source. It must document:
- redirect and request-header behavior;
- connection/request timeouts;
- bounded retry policy for transient failures;
- cancellation propagation;
- parser and malformed-response handling;
- stream URL expiration and refresh;
- sensitive-data redaction in logs.

Do not log authorization headers, cookies, tokens, or signed media URLs. Do not cache temporary stream URLs as ordinary metadata.

A consuming application may use Ktor, OkHttp, URLSession, or another suitable client in its source adapter. The core public contract does not force one networking stack.

## Shared JSON API client

The common module exposes `JsonApiClient` for source adapters that consume JSON GET endpoints. It accepts the existing injected `ManifestHttpClient` transport, so the Android, iOS and JVM native transports can be reused without adding Ktor or creating a backend.

```kotlin
val api = JsonApiClient(httpClient = platformHttpClient)
val result = api.get(
    "https://api.example.test/v1/items/42",
    ItemDto.serializer()
)
```

The client validates absolute HTTP(S) URLs, applies a configurable response-size ceiling and timeout through the transport request, validates JSON media types when supplied, and decodes with an injectable `kotlinx.serialization.json.Json` instance. It maps HTTP 401/403 to `Unauthorized`, 429 to `QuotaExceeded`, 5xx and transport exceptions to `Network`, and malformed JSON to `ProviderFailure(INVALID_JSON)`. Coroutine cancellation propagates.

This is a transport/decoding utility, not a source adapter: it does not invent endpoints, authentication, pagination semantics or media-stream URLs. Provider implementations remain responsible for source-specific request construction and permitted access methods. The transport must enforce the response-size limit while reading, not only after buffering.
