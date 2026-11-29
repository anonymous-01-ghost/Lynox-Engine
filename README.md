# Lynox Engine

Lynox Engine is an independent Kotlin Multiplatform library for media search, metadata, catalog contracts, and media-source resolution.

## Project status

The engine contains its own YouTube search, metadata, player-response parsing, player-script transformation, and stream-resolution implementation. The ready-to-use YouTube resolver with its JavaScript player-script runtime is currently provided for **Android**. LynoxMusic consumes Lynox Engine as a compiled Maven/JitPack dependency; AndroidX Media3 remains responsible for audio playback.

Lynox Engine does not include NewPipe Extractor and does not require a NewPipe runtime or a second local Git checkout beside LynoxMusic. The Android app resolves the published engine artifact through Gradle/JitPack.

## Architecture

- **Core API:** provider-neutral models, typed results, request validation, and in-memory caching.
- **YouTube integration:** engine-owned search and metadata providers, player-response parsing, player-script transforms, and audio stream resolution.
- **Android adapter:** `AndroidYouTubeMediaResolver` supplies the Android JavaScript runtime and HTTP transport required by the YouTube resolver.
- **Media resolution:** normalized media/rendition models and stream selection. Resolved stream URLs are not cached as durable media identifiers.
- **Other platforms:** iOS and JVM targets provide the multiplatform library/framework builds and generic resolver/networking contracts. A ready-to-use YouTube player-script runtime and end-to-end YouTube playback integration for iOS and desktop are not yet delivered.
- **Playback:** the consuming app passes the resolved audio URL and required request headers to its platform player, such as Android Media3.

The project does not implement DRM circumvention, authentication or paywall bypass, private credential use, or evasion of service restrictions. Use source integrations and playback methods permitted by each service.

## Supported targets

- Android library (Kotlin Multiplatform Android target; minimum SDK 23). YouTube extraction integration is currently implemented and validated on Android.
- iOS device and simulator XCFramework targets. Framework build is CI-validated; source-specific YouTube runtime and app playback integration remain pending.
- JVM desktop. JVM compilation/publication are CI-validated; source-specific YouTube runtime and app playback integration remain pending.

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

GitHub Actions validates JVM tests, Android assembly, desktop JVM compilation, Maven publication, and iOS XCFramework assembly. Build success does not by itself establish source-specific runtime or playback support on every target. Check the completed workflow and its jobs.

## Distribution

The Android artifact is available through JitPack:

```kotlin
repositories {
    maven { url = uri("https://jitpack.io") }
}

dependencies {
    implementation("com.github.anonymous-01-ghost.Lynox-Engine:lynox-engine:main-SNAPSHOT")
}
```

`main-SNAPSHOT` follows the latest commit on the engine's `main` branch. Use a Git tag when an application needs to pin a reproducible release. No stable release tag is declared by this documentation update. See [docs/PUBLISHING.md](docs/PUBLISHING.md) and [docs/INTEGRATION.md](docs/INTEGRATION.md).

## Documentation

- `docs/ARCHITECTURE.md` — architecture and module boundaries.
- `docs/API.md` — public API and current platform-specific adapters.
- `docs/INTEGRATION.md` — application integration.
- `docs/LYNOXMUSIC_MIGRATION.md` — current LynoxMusic integration status.
- `docs/PLATFORM_SUPPORT.md` — platform support and verification boundaries.
- `docs/COMPLIANCE.md` — source and access constraints.
- `docs/PUBLISHING.md` — publication workflow.
