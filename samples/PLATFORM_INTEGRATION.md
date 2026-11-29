# Platform integration status

Lynox Engine is linked directly into the consuming application. There is no mandatory Lynox server, Google Cloud account, API key, or AI token.

The consuming app delegates source resolution to Lynox Engine and passes the resolved, authorized rendition to its platform playback component.

## Android

The Android library is distributed through JitPack. The engine includes the YouTube search, metadata, and media-resolution implementation, including `AndroidYouTubeMediaResolver` and its player-script runtime. The consuming Android app supplies its playback integration (LynoxMusic uses AndroidX Media3). This path has been exercised in the LynoxMusic APK.

## iOS

The `LynoxEngine.xcframework` build is available and validated in macOS CI. The generic API and platform HTTP/capability integrations are present, but a ready-to-use YouTube player-script runtime and end-to-end AVPlayer application integration are not yet supplied.

## Desktop JVM

The JVM library compiles and publishes in CI. The generic API and platform HTTP integration are present, but a ready-to-use YouTube player-script runtime and end-to-end desktop player integration are not yet supplied.

## Status

These are platform integration boundaries, not complete runnable sample apps. Android YouTube extraction and LynoxMusic playback are exercised. iOS and desktop source-runtime and player integrations remain pending.
