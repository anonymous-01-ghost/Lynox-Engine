# LynoxMusic integration status

This document records the current integration between Lynox Engine and LynoxMusic. It is not a plan to add NewPipe as an engine dependency.

## Current Android integration

LynoxMusic consumes Lynox Engine as a compiled Android library dependency through Gradle/JitPack. The engine is an independent repository and is not included as a local composite build or Git submodule.

The YouTube search, metadata, and stream-resolution implementation lives in Lynox Engine. LynoxMusic passes the resolved audio URL and applicable request headers to AndroidX Media3; Media3 owns playback. NewPipe Extractor is not a Lynox Engine dependency and is not part of the intended LynoxMusic-to-Engine integration.

The user has confirmed on a compiled Android APK that search and playback work, that playback can resume after closing and reopening the app, and that a failed/expired stream URL can be resolved again to obtain a fresh URL and continue playback.

## Implemented capability mapping

| App operation | Engine/app responsibility | Status |
|---|---|---|
| YouTube search | Engine YouTubeSearchProvider | Implemented and exercised on Android |
| Track metadata | Engine YouTubeMetadataProvider | Implemented |
| Resolve audio stream | AndroidYouTubeMediaResolver / YouTubeMediaResolver | Implemented and exercised on Android |
| Decode player-script transforms | AndroidYouTubePlayerScriptExecutor | Implemented in engine |
| Audio playback | LynoxMusic AndroidX Media3 | App responsibility; exercised on Android |
| Refresh an unusable/expired stream URL | Resolve the original source URL again through Lynox Engine | User-confirmed in Android app |
| Persist track identity | LynoxMusic stores the source/video identifier, not a signed stream URL | App responsibility |

## Dependency and release behavior

The app consumes the engine artifact from JitPack. The dependency is resolved through Gradle; LynoxMusic does not compile a second local copy of the engine source. Updating the engine repository does not inherently require changing the app's dependency declaration when the app tracks `main-SNAPSHOT`. A pinned Git tag should be used when a reproducible engine release is intentionally selected.

## Platforms outside this integration

The Android integration does not establish completed iOS or desktop playback. iOS requires its own source-compatible player-script runtime and AVPlayer integration. Desktop requires its own runtime and player integration. Those platforms remain out of the current Android delivery scope.
