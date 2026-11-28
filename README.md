# Lynox Engine

Lynox Engine is an independent Kotlin Multiplatform library for media search, metadata, catalogs, and media-source resolution. It targets Android, iOS, and JVM desktop.

## Project status

Lynox Engine contains its own YouTube integration and player-script extraction flow. LisomPlay consumes the engine as a library; Android Media3 remains responsible for audio playback after the engine resolves a playable stream URL.

The engine does not depend on NewPipe Extractor, does not require a NewPipe runtime, and does not require LisomPlay to keep a second local Git checkout beside its project. The Android library is distributed as a Maven artifact through JitPack. The app downloads the artifact during Gradle dependency resolution.

## Architecture

- **Core API:** provider-neutral models, typed results, request validation, and in-memory caching.
- **YouTube integration:** search, metadata, player-response parsing, player-script transforms, and audio stream resolution implemented inside Lynox Engine.
- **Catalog:** channel and playlist provider contracts.
- **Media resolution:** normalized media/rendition models and stream selection.
- **Platform clients:** platform-specific networking and media capabilities kept outside the common core.
- **Playback:** the consuming app passes the resolved audio URL and request headers to its platform player, such as Android Media3.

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

GitHub Actions validates the JVM tests, Android assembly, desktop JVM compilation, Maven publication, and iOS XCFramework assembly. A queued workflow is not evidence of success; check the completed run and each job.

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

`main-SNAPSHOT` follows the latest commit on the engine's `main` branch. Use a Git tag instead of the snapshot when an application needs to pin a reproducible release. See [docs/PUBLISHING.md](docs/PUBLISHING.md) and [docs/INTEGRATION.md](docs/INTEGRATION.md).

## Documentation

- `docs/ARCHITECTURE.md` — architecture and module boundaries.
- `docs/API.md` — public API.
- `docs/INTEGRATION.md` — application integration.
- `docs/LYNOXMUSIC_MIGRATION.md` — migration notes for LynoxMusic.
- `docs/PLATFORM_SUPPORT.md` — platform support.
- `docs/COMPLIANCE.md` — source and access constraints.
- `docs/PUBLISHING.md` — publication workflow.
