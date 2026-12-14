# Changelog

All notable changes to Lynox Engine will be documented here.

## Unreleased

- `YouTubeSearchProvider` now follows provider continuation pages and returns `nextPageToken`, so search results are no longer capped at the first page.
- Reimplemented the player-script reader as a Lynox-owned structural analyzer: the signature helper is resolved from its `decodeURIComponent` call site and the throttling helper from the URL marker, replacing the inherited pattern table.
- Removed every third-party extractor reference from code, tests and documentation; the library keeps zero extractor dependencies.
- Corrected and aligned the README, API, architecture, LynoxMusic integration, platform support, and sample documentation with the implemented Android YouTube extraction path.
- Clarified that LynoxMusic consumes the independent Lynox Engine through its published Gradle/JitPack dependency.
- Documented Android YouTube search, metadata, player-script transformation, stream resolution, and the consuming app's separate Media3 playback responsibility.
- Clarified that iOS XCFramework and JVM artifacts build in CI, while ready-to-use YouTube player-script runtimes and end-to-end app playback remain pending on those platforms.
- Kept the public API pre-1.0 and did not create or imply a stable release tag.
