# Publishing Lynox Engine

## Android artifact distribution

The Android KMP library is published through JitPack from the public GitHub repository. The repository uses the Gradle `maven-publish` plugin, and `jitpack.yml` selects the KMP metadata and Android publication tasks. The JitPack build uses the repository's committed Gradle Wrapper.

The artifact coordinates for the Android module are:

- Group: `com.github.anonymous-01-ghost.Lynox-Engine`
- Module: `lynox-engine`
- Development version: `main-SNAPSHOT`

JitPack builds the requested Git revision and serves the resulting Maven artifact. It does not require a separately maintained Maven server or credentials in the repository.

## Development consumption

Use the moving branch snapshot while developing Lynox Engine and LisomPlay:

```kotlin
repositories {
    maven { url = uri("https://jitpack.io") }
}

dependencies {
    implementation("com.github.anonymous-01-ghost.Lynox-Engine:lynox-engine:main-SNAPSHOT")
}
```

JitPack snapshots can be cached by Gradle. LisomPlay sets the changing-module cache to zero seconds so the next Gradle sync/build can resolve the latest published commit on `main`. A new Lynox Engine commit does not require a matching dependency-version edit in LisomPlay.

The first request for a commit may trigger a JitPack build. Check the JitPack build log if the artifact is not available yet.

## Reproducible releases

For a pinned app release, create a Git tag in Lynox Engine, for example `v0.1.0`, and use that exact tag in the consuming application's dependency declaration:

```kotlin
implementation("com.github.anonymous-01-ghost.Lynox-Engine:lynox-engine:v0.1.0")
```

Only change the app's dependency version when intentionally moving it to a different pinned engine release. Keep `main-SNAPSHOT` for continuous development.

## iOS framework

The iOS XCFramework remains a separate macOS build output. Build it with:

```bash
./gradlew :lynox-engine:assembleLynoxEngineReleaseXCFramework
```

GitHub Actions uploads the XCFramework as a workflow artifact after a successful macOS build. The JitPack Android publication does not replace that iOS distribution step.

## Local validation

The project can still publish all platform publications to a local repository for validation:

```bash
./gradlew :lynox-engine:publishAllPublicationsToBuildDirectoryRepository -PVERSION_NAME=0.1.0-validation
```

The generated Maven repository is written under `lynox-engine/build/repository/`. This local validation path is not required by LisomPlay.
