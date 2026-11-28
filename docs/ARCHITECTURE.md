# Architecture

Lynox Engine is an in-process Kotlin Multiplatform library. The core owns normalized models, validation, typed results and public contracts. Applications inject provider implementations and platform networking.

## Dependency direction

    Consuming application
             |
      Lynox public API
             |
     Core models + results
             |
    Provider / MediaResolver contracts
             |
       Source adapter module
             |
    Permitted source access methods

The core does not require a Lynox backend, Google Cloud project, YouTube Data API key, AI service, Ktor runtime or NewPipe runtime dependency.

## Implemented contracts

- SearchProvider, MetadataProvider and CatalogProvider supply normalized search, metadata and catalog results.
- MediaResolver.resolve(sourceUrl) returns normalized ResolvedMedia.
- MediaStream represents audio, video or combined renditions with optional MIME, codec, bitrate, resolution, frame rate and language metadata.
- LynoxEngine.resolveMedia() validates absolute HTTP(S) URLs and delegates to the injected resolver.
- Successful search, metadata and catalog responses use an in-memory LRU/TTL cache. Temporary resolved stream URLs are deliberately not cached.
- Provider implementations must propagate coroutine cancellation.

## Current resolver implementations

- DirectUrlMediaResolver classifies direct HTTP(S) media-file URLs with recognized extensions. It does not fetch pages, inspect service APIs or discover stream URLs.
- HlsMasterPlaylistParser parses a caller-supplied HLS master manifest, including variants, audio renditions and referenced subtitle renditions.
- HlsManifestResolver obtains a manifest through an injected bounded HTTP client and passes it to the common parser.
- Android, JVM and iOS provide native HTTP clients for the HLS manifest contract.

The HLS parser is not a service extractor, does not download media segments and does not implement DRM. The direct-file resolver is not a page extractor.

## Source sets

- commonMain: API contracts, models, validation, cache, selector and HLS parsing.
- androidMain: Android HTTP and codec capability integrations.
- iosMain: URLSession HTTP and AVFoundation capability integrations.
- jvmMain: JVM HTTP integration.
- commonTest: platform-neutral behavior tests.
- jvmTest: local HTTP integration tests.

## Required boundary for future adapters

Each source adapter must declare supported URLs, access method, required headers or authentication, permitted use, supported platforms, error mapping and expiration behavior. Keep source-specific parsing and networking outside the core.

Adapters must use access methods permitted for their source. The project must not bypass DRM, authentication, paywalls or other access controls. A contract or parser alone is not a completed source adapter.

## Remaining product work

A production source adapter, real-device playback validation, Media3 renderer integration, iOS Swift/AVPlayer integration, desktop player integration and consumer samples remain outstanding. LynoxMusic must retain its current NewPipe integration until a permitted replacement has demonstrated functional parity.