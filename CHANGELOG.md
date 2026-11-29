# Changelog

All notable changes to Lynox Engine will be documented here.

## Unreleased

- Corrected and aligned the README, API, architecture, LynoxMusic integration, platform support, and sample documentation with the implemented Android YouTube extraction path.
- Clarified that Lynox Engine is independent and does not bundle NewPipe Extractor; LynoxMusic consumes the engine through its published Gradle/JitPack dependency.
- Documented Android YouTube search, metadata, player-script transformation, stream resolution, and the consuming app's separate Media3 playback responsibility.
- Clarified that iOS XCFramework and JVM artifacts build in CI, while ready-to-use YouTube player-script runtimes and end-to-end app playback remain pending on those platforms.
- Kept the public API pre-1.0 and did not create or imply a stable release tag.
