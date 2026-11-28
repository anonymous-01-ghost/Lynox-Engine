# Consuming Lynox Engine

Lynox Engine is an in-process Kotlin Multiplatform library. LisomPlay consumes the Android library artifact through Gradle and does not need a second Lynox Engine Git checkout beside the app repository.

The engine's YouTube extraction and stream-resolution implementation lives in Lynox Engine. LisomPlay passes the resolved audio URL and request headers to Android Media3, which performs playback. No NewPipe Extractor dependency is required by this integration.

## 1. Add JitPack

In the consuming project's `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
```

## 2. Declare the engine dependency

In the app module's version catalog:

```toml
[versions]
lynoxEngine = "main-SNAPSHOT"

[libraries]
lynox-engine = { module = "com.github.anonymous-01-ghost.Lynox-Engine:lynox-engine", version.ref = "lynoxEngine" }
```

Then in the app module:

```kotlin
dependencies {
    implementation(libs.lynox.engine)
}
```

For a reproducible application release, replace `main-SNAPSHOT` with a Lynox Engine Git tag such as `v0.1.0`.

## 3. Snapshot updates

JitPack resolves `main-SNAPSHOT` from the latest commit on the engine's `main` branch. Gradle may cache changing modules, so configure:

```kotlin
configurations.configureEach {
    resolutionStrategy.cacheChangingModulesFor(0, "seconds")
}
```

After a new engine commit is pushed, the next Gradle sync/build can retrieve the new artifact without changing LisomPlay's dependency declaration.

## 4. Platform artifacts

- Android: Maven AAR through JitPack.
- JVM desktop: Kotlin/JVM publication can be built by the engine's Gradle publication tasks.
- iOS: static `LynoxEngine.xcframework`, built on macOS with Xcode.

The consuming app does not compile the engine's source as a composite Gradle build. The engine is resolved as a compiled library dependency.
