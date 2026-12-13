# Platform support

This matrix separates library build support from source-specific extraction and end-to-end playback support.

| Target | Artifact/build status | Source-specific YouTube status | App playback status |
|---|---|---|---|
| Android | AAR assembly and Maven/JitPack publication validated in CI | Engine-owned search, metadata and extraction path implemented; AndroidYouTubeMediaResolver supplies HTTP and JavaScript runtime | LynoxMusic + AndroidX Media3 search/playback, resume and URL refresh exercised by the user on a compiled APK |
| iOS device | XCFramework device slice (iosArm64) built in macOS CI | Shared parser/resolver code exists, but ready-to-use iOS player-script runtime/adapter is not provided | AVPlayer app integration and device playback pending |
| iOS simulator (Apple Silicon) | XCFramework simulator slice (iosSimulatorArm64) built in macOS CI | Same limitation as iOS device | Playback integration pending |
| iOS simulator (Intel) | XCFramework simulator slice (iosX64) built in macOS CI | Same limitation as iOS device | Playback integration pending |
| JVM desktop | JVM artifact compilation/publication validated in CI | Shared code exists, but ready-to-use JVM player-script runtime/adapter is not provided | Desktop player integration and playback validation pending |

## Build the iOS XCFramework

On macOS with Xcode installed:

    ./gradlew :lynox-engine:assembleLynoxEngineReleaseXCFramework

Expected output: lynox-engine/build/XCFrameworks/release/LynoxEngine.xcframework.

GitHub Actions builds this bundle and uploads it as a workflow artifact. Confirm the latest workflow run and artifact before distribution.

## Verification boundary

A successful library build does not establish that a source-specific adapter or consuming player works on that platform. Do not advertise iOS or desktop YouTube playback as complete until the platform runtime, source extraction, error handling, refresh behavior, and actual app playback have been validated.
