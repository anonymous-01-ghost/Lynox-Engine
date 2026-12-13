# Source access and compliance boundary

Lynox Engine is designed as a client-side library, not a hosted API. The core must not require Google Cloud, YouTube Data API credentials, a Lynox backend, or AI tokens.

## Source adapters

Each source adapter must document:
- the source and supported URL types;
- the access method and its applicable terms;
- authentication and permission requirements;
- whether direct media resolution is permitted;
- stream URL expiration and refresh behavior;
- supported platforms and playback constraints.

Use only media that the application is authorized to access and resolve. Do not bypass DRM, authentication, paywalls, private access controls, or service restrictions. Do not misrepresent an official metadata API as a media extractor.

## YouTube-specific boundary

The official YouTube Data API supports search and public metadata; it does not provide raw audio/video streams. The YouTube Data API adapter has been removed from this core project because it is not the extractor being built.

For YouTube playback, use supported YouTube playback integrations and current developer policies. This repository does not claim that its generic resolver contract authorizes direct extraction of YouTube media streams.

## Provenance

Every extractor implementation in this repository is written for Lynox Engine and belongs to the project. The library declares no extractor dependency, and its player-script reader is a structural scanner over the JavaScript that YouTube itself serves: it resolves the helper called at the `decodeURIComponent(...)` site, the helper that marks the URL object, the character table and the helper object by reading their declarations.

The code base does not copy extractors from other projects. When the behavior of a third-party player script must be understood, the reference is the artifact published by the service at request time, never the source of another extractor.

## Credential handling

Never commit credentials. The core extraction contract does not require a Google API key. If a future optional provider uses credentials, document their scope and the risk of embedding client-side keys.

This document is an engineering boundary, not legal advice. Review the source's current terms and applicable law before shipping an adapter.
