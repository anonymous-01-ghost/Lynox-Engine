# Testing strategy

## Common tests

Test validation, model mapping, pagination, error conversion, cache policy and source-adapter behavior without live network access.

## YouTube adapter coverage

The common YouTube extractor tests use recorded JSON/HTML fixtures and mock HTTP transports. They cover:

- Video ID extraction and player-response parsing.
- Direct formats, adaptive formats and signatureCipher handling.
- Signature and throttling transform separation, including unsupported-format fallback.
- Player script discovery and embed-page fallback.
- InnerTube visitorData and VISIONOS client request construction.
- Stream expiry extraction from signed URLs.
- Rejected player HTTP responses.

Continue adding fixtures for transient HTTP failures, malformed/incomplete responses, cancellation and player-script changes. Tests must not depend on a live YouTube request.

## Provider contract tests

Use recorded, sanitized fixtures and mock transports. Fixtures must not contain personal data, credentials or restricted content.

## Platform tests

Run common/JVM tests and Android checks on Linux CI. Run iOS framework builds and platform tests on macOS with Xcode. A successful framework build is not proof of runtime playback.

## Live integration checks

Keep live provider checks opt-in and isolated from pull-request CI. Use dedicated development credentials stored as CI secrets and enforce low request volumes.
