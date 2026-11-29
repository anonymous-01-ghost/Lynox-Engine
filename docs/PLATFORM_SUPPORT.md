# Platform support

| Target | Intended artifact | Build verification | Runtime/playback verification |
|---|---|---|---|
| Android | AAR | Android library assembly and Maven publication validated in CI | YouTube search and playback through LynoxMusic confirmed by the user on a compiled APK |
| iOS device | XCFramework slice (iosArm64) | XCFramework build validated in macOS CI | AVPlayer integration and on-device playback pending |
| iOS simulator (Apple Silicon) | XCFramework slice (iosSimulatorArm64) | XCFramework build validated in macOS CI | Playback integration pending |
| iOS simulator (Intel) | XCFramework slice (iosX64) | XCFramework build validated in macOS CI | Playback integration pending |
| JVM desktop | JAR | JVM compilation and Maven publication validated in CI | Player integration and playback validation pending |

Build success does not establish production playback compatibility for every source adapter. Each adapter must publish its own platform compatibility matrix.

## Build the iOS XCFramework

On macOS with Xcode installed:

    ./gradlew :lynox-engine:assembleLynoxEngineReleaseXCFramework

Expected output: lynox-engine/build/XCFrameworks/release/LynoxEngine.xcframework.

GitHub Actions builds this bundle and uploads it as a workflow artifact. Confirm the latest workflow run and artifact before distribution.

Do not advertise a target or adapter as production-ready until its build, relevant tests, and playback integration pass on the appropriate platform.
