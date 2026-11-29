# Architecture

Lynox Engine is an in-process Kotlin Multiplatform library. The core owns normalized models, validation, typed results and public contracts. Source integrations live inside the engine and use injected transport/runtime interfaces where platform-specific capabilities are required.

## Dependency direction

    Consuming application
             |
      Lynox public API
             |
     Core models + results
             |
    Provider / MediaResolver contracts
             |
       Engine-owned source adapters
             |
    Platform transport / script runtime
             |
      Permitted source access methods

The engine does not require a Lynox backend, Google Cloud project, YouTube Data API key, AI service, or NewPipe runtime dependency.

## Implemented capabilities

- SearchProvider, MetadataProvider and CatalogProvider expose normalized search, metadata and catalog contracts.
- Engine-owned YouTube search and metadata providers are included.
- MediaResolver.resolve(sourceUrl) returns normalized ResolvedMedia.
- MediaStream represents audio, video or combined renditions with optional MIME, codec, bitrate, resolution, frame rate and language metadata.
- LynoxEngine.resolveMedia() validates absolute HTTP(S) URLs and delegates to the injected resolver.
- Successful search, metadata and catalog responses use an in-memory LRU/TTL cache. Temporary resolved stream URLs are deliberately not cached.
- Provider implementations must propagate coroutine cancellation.

## Current source and resolver implementations

- `YouTubeMediaResolver` parses YouTube player responses and resolves stream renditions. It loads the player script only when signature or throttling transforms are needed and delegates JavaScript execution through `YouTubePlayerScriptExecutor`.
- `AndroidYouTubeMediaResolver` is the ready-to-use Android integration. It supplies the Android HTTP transport and Android JavaScript player-script executor.
- The YouTube resolver's request profile currently identifies as the YouTube VISIONOS InnerTube client. This is a YouTube client profile string; it is not an Apple Vision Pro application target and is not a NewPipe dependency.
- `DirectUrlMediaResolver` classifies direct HTTP(S) media-file URLs with recognized extensions. It does not fetch pages or discover stream URLs.
- `HlsMasterPlaylistParser` parses a caller-supplied HLS master manifest, including variants, audio renditions and referenced subtitle renditions.
- `HlsManifestResolver` obtains a manifest through an injected bounded HTTP client and passes it to the common parser.
- Android, JVM and iOS provide native HTTP clients for the HLS manifest contract.

The HLS parser is not a service extractor, does not download media segments and does not implement DRM. The direct-file resolver is not a page extractor.

## Source sets and platform boundary

- `commonMain`: API contracts, models, validation, cache, selectors, HLS parsing, and shared YouTube parsing/resolution logic.
- `androidMain`: Android HTTP and codec capability integrations, Android JavaScript player-script executor, and ready-to-use Android YouTube resolver.
- `iosMain`: URLSession HTTP and AVFoundation capability integrations. A ready-to-use YouTube JavaScript runtime/resolver integration is not currently provided.
- `jvmMain`: JVM HTTP integration. A ready-to-use YouTube JavaScript runtime/resolver integration is not currently provided.
- `commonTest`: platform-neutral behavior and YouTube parser/resolver tests.
- `jvmTest`: local HTTP integration tests.

The iOS XCFramework and JVM artifact are build targets; that does not mean the Android YouTube adapter is automatically available on those platforms.

## LynoxMusic integration

LynoxMusic consumes the published Lynox Engine Android library through Gradle/JitPack. The engine performs search, metadata and stream resolution; LynoxMusic's Android Media3 player performs playback. The engine is not included as a local composite build and does not depend on NewPipe Extractor.

## Boundaries and remaining platform work

Each source adapter must declare supported URLs, access method, required headers or authentication, permitted use, supported platforms, error mapping and expiration behavior. Use access methods permitted for the source. The project must not bypass DRM, authentication, paywalls or other access controls.

Android YouTube extraction and LynoxMusic playback have been exercised by the user. iOS YouTube runtime and app playback integration, and desktop YouTube runtime and player integration, remain pending. Generic library builds and HLS/HTTP contracts on those targets must not be represented as completed end-to-end YouTube playback.
