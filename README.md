# Lynox Engine

Lynox Engine is an independent Kotlin Multiplatform library for media search, metadata, catalogs, and media-source resolution. It targets Android, iOS, and JVM desktop.

## Project status

The multiplatform library and its provider-neutral API are implemented. The Android library, JVM target, and iOS XCFramework are built independently by GitHub Actions.

**Source integrations are separate from the engine core.** The core does not include NewPipe, YouTube scraping, a hosted backend, Google Cloud credentials, a YouTube Data API key, or AI tokens. Search, metadata, catalog, and source-resolution behavior is supplied through injected provider interfaces. A configured interface is not itself a working provider: each source integration must be implemented and validated separately.

LynoxMusic currently supplies its YouTube search and metadata provider through NewPipe Extractor. Therefore, the app's YouTube integration has not yet been replaced by an independent Lynox source adapter. Do not remove that working adapter until a permitted replacement and playback path have been implemented and tested.

## Architecture

- **Core API:** provider-neutral models, typed results, request validation, and in-memory caching.
- **Search and metadata:** injected `SearchProvider` and `MetadataProvider` contracts.
- **Catalog:** injected channel and playlist provider contract.
- **Media resolution:** injected `MediaResolver`, normalized media/rendition models, and stream selection.
- **Platform clients:** platform-specific networking and media capabilities kept outside the common core.

`DirectUrlMediaResolver` recognizes publicly accessible direct media-file URLs with supported extensions. It does not crawl service pages, discover hidden stream URLs, or bypass access controls. A service-specific adapter is required for service pages and catalogs.

The project does not implement DRM circumvention, authentication or paywall bypass, private credential use, or evasion of service restrictions. Use source integrations and playback methods permitted by each service.

## Supported targets

- Android library (Kotlin Multiplatform Android target; minimum SDK 23).
- iOS device and simulator XCFramework targets.
- JVM desktop.

The iOS framework is named `LynoxEngine`.

## Build

Use the committed Gradle Wrapper and a compatible JDK. Android builds require the Android SDK. iOS framework builds require macOS and Xcode.

From the repository root:

```bash
./gradlew :lynox-engine:jvmTest
./gradlew :lynox-engine:assemble
./gradlew :lynox-engine:compileKotlinJvm
./gradlew :lynox-engine:publishAllPublicationsToBuildDirectoryRepository -PVERSION_NAME=0.1.0-validation
```

On macOS:

```bash
./gradlew :lynox-engine:assembleLynoxEngineReleaseXCFramework
```

GitHub Actions runs the JVM tests, Android assembly, desktop JVM compilation, Maven publication validation, and iOS XCFramework assembly. A configured workflow or queued run is not evidence of success; check the completed run and each job.

## Documentation

- `docs/ARCHITECTURE.md` — architecture and module boundaries.
- `docs/API.md` — public API.
- `docs/INTEGRATION.md` — application integration.
- `docs/LYNOXMUSIC_MIGRATION.md` — migration plan for LynoxMusic.
- `docs/PLATFORM_SUPPORT.md` — platform support.
- `docs/COMPLIANCE.md` — source and access constraints.
- `docs/PUBLISHING.md` — publication workflow.
