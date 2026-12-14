# Public API

This document describes the current pre-1.0 API. Names and signatures may change before version 1.0.

## Media extraction

LynoxEngine accepts a source-specific MediaResolver:

    val engine = LynoxEngine(mediaResolver = mySourceResolver)
    val result = engine.resolveMedia("https://media.example/source/item")

The resolver contract:

    interface MediaResolver {
        suspend fun resolve(sourceUrl: String): EngineResult<ResolvedMedia>
    }

The core validates that the source URL uses HTTP or HTTPS, normalizes surrounding whitespace, and delegates resolution. Resolved stream URLs are deliberately not cached because they may be signed or short-lived.

ResolvedMedia contains the source URL, optional title/duration, a non-empty list of MediaStream renditions, and optional expiry time. Each MediaStream can describe audio, video, or combined media with MIME type, codecs, bitrate, dimensions, frame rate and content length. HLS alternate-audio renditions additionally expose `language` (BCP 47 tag when supplied), `label` (the HLS NAME), `isDefault` and `isAutoselect`.

## Implemented source adapters

### YouTube — Android

The repository includes its own YouTube implementation for search, metadata, and stream resolution.

- `YouTubeSearchProvider` implements YouTube search using the engine's HTTP abstraction.
- `YouTubeMetadataProvider` implements YouTube metadata retrieval.
- `YouTubeMediaResolver` parses YouTube player responses and resolves stream renditions. It can load and transform the player script when signature or throttling transformations are required.
- `AndroidYouTubeMediaResolver` is the ready-to-use Android adapter. It supplies the Android HTTP client and Android JavaScript player-script executor required by the resolver.

The common YouTube resolver accepts an injected `ManifestHttpClient` and optional `YouTubePlayerScriptExecutor`. When a response requires JavaScript transformations, a compatible executor must be supplied. The Android adapter supplies this runtime; the iOS and JVM targets do not currently provide equivalent ready-to-use YouTube player-script adapters.

The consuming application remains responsible for playback. On Android, pass the resolved stream URL and applicable request headers to the app's playback stack (for example, Media3). If a stream URL expires or becomes unusable, resolve the source URL again to obtain a fresh result; do not persist a signed stream URL as a permanent track identifier.

### Direct-file adapter

DirectUrlMediaResolver handles direct HTTP(S) media-file URLs with recognized extensions (MP3, M4A, AAC, OGG, OPUS, WAV, FLAC, MP4, WEBM, MOV, MKV and related variants). It does not make a network request; it classifies the supplied file URL and returns it as a single rendition.

Example:

    val engine = LynoxEngine(mediaResolver = DirectUrlMediaResolver())
    val result = engine.resolveMedia("https://cdn.example.test/audio/song.m4a")

This adapter does not search websites, parse watch pages, enumerate playlists, or extract media from third-party services. A recognized extension does not guarantee that the remote server will serve a playable file; the playback client must handle HTTP and codec errors.

### HLS contracts

HlsMasterPlaylistParser parses a caller-supplied HLS master manifest. HlsManifestResolver obtains a manifest through an injected bounded HTTP client and passes it to the common parser. These components parse manifests; they are not general-purpose website extractors and do not download media segments.

## Rendition selection

MediaStreamSelector selects one rendition from metadata already returned by a resolver. MediaSelectionRequest controls the requested media kind (audio, video, or either), ranking strategy (best quality, lowest bandwidth, or prefer default), and optional bitrate/dimension limits. For audio selection, `preferredLanguage` ranks an exact language match first and then a matching primary language subtag (for example, `es` matches `es-MX`); if no match exists, selection falls back to the other compatible renditions. `preferAutoselect` optionally ranks HLS renditions marked AUTOSELECT=YES higher. When a limit is set, a rendition with a missing value for that limit is excluded because compliance cannot be verified. The selector does not probe or download remote URLs.

## Search and catalog contracts

SearchProvider, MetadataProvider and CatalogProvider provide provider-neutral extension points and normalized results. YouTube search and metadata implementations are included in the engine. Catalog contracts do not imply that every source supports channel or playlist enumeration.

`YouTubeSearchProvider` follows the provider's continuation pages and returns `nextPageToken`. Pass that token back unchanged through `SearchRequest.pageToken` to request the next page.

## Results and errors

Operations use EngineResult.Success or EngineResult.Failure. Expected operational errors are represented by EngineError.

## Playback-client capabilities

`MediaPlaybackCapabilities` lets an application describe the formats and limits accepted by its actual playback client. It can declare supported MIME types (including major-type wildcards such as `video/*`), codec identifiers, audio/video support, bitrate ceilings and maximum dimensions. Pass it through `MediaSelectionRequest.capabilities`; the selector removes renditions that cannot be verified as compatible before ranking them.

An empty MIME or codec set means that capability is unrestricted by the declaration. If a non-empty codec set is supplied, a rendition with missing codec metadata is excluded. Platform-specific modules should populate this model from the real player/device capability APIs. The common module does not claim that Android, iOS or JVM supports any particular codec by default, and it does not itself decode or play media.

### Capability providers

Applications can supply a `MediaPlaybackCapabilityProvider` that reports the active playback client's current capabilities. `StaticMediaPlaybackCapabilityProvider` is included for fixed profiles and tests. Platform-specific providers must query the actual playback stack and return a `MediaPlaybackCapabilities` value; the core intentionally does not guess codec support from the operating-system name.

Example:

    val provider = StaticMediaPlaybackCapabilityProvider(
        MediaPlaybackCapabilities(
            supportedMimeTypes = setOf("audio/mp4"),
            supportedCodecs = setOf("mp4a.40.2"),
            maxAudioBitrate = 256_000
        )
    )
    val capabilities = provider.getCapabilities()
    val selection = selector.select(
        resolvedMedia.streams,
        MediaSelectionRequest(capabilities = capabilities)
    )

The static provider is not a substitute for querying dynamic device/player capabilities.

## Stability and testing

The API is pre-1.0. Source adapters should include parser fixtures, failure cases, URL-expiry handling, and platform integration tests. The Android YouTube path has JVM unit coverage and has also been exercised by the consuming LynoxMusic Android app; iOS and desktop YouTube runtime/playback validation remain pending.
