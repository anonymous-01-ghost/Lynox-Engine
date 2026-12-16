# Playback recovery and resume

Lynox Engine now exposes a provider-neutral recovery contract. It does not own a
Media3/ExoPlayer instance and does not persist app data itself; the consuming
application owns the player and durable storage.

## 1. Save a checkpoint

Save the original source/page URL and the current playback position. Never save
a signed CDN/stream URL as the track identifier.

```kotlin
val checkpoint = PlaybackResumeState(
    sourceUrl = currentTrack.sourceUrl,
    positionMs = player.currentPosition.coerceAtLeast(0L),
    wasPlaying = player.isPlaying,
    savedAtEpochMillis = clock.millis()
)
resumeStore.save(checkpoint) // DataStore, Room, or the app's existing store
```

Persist checkpoints when playback position changes (throttled, for example
every few seconds), and immediately on pause, stop, track change, and app
backgrounding. Keep the queue and selected track in the app's existing queue
persistence; this checkpoint identifies the current source and seek position.

## 2. Recover an expired or rejected stream

When Media3 reports a source/HTTP failure that indicates the stream URL is no
longer usable (for example HTTP 401, 403, or 410 from the media origin), load
the saved checkpoint and ask Lynox Engine to resolve the original source again:

```kotlin
when (val recovery = engine.recoverPlayback(checkpoint)) {
    is EngineResult.Success -> {
        val freshMedia = recovery.value.media
        val stream = freshMedia.streams.first() // apply the app's normal stream selector here
        val item = MediaItem.Builder()
            .setUri(stream.url)
            .setMimeType(stream.mimeType)
            .build()

        player.setMediaItem(item)
        player.prepare()
        player.seekTo(recovery.value.resumePositionMs)
        if (checkpoint.wasPlaying) player.play()
    }
    is EngineResult.Failure -> {
        // Keep the checkpoint; show/retry the source error through the app UI.
    }
}
```

Use the same request headers returned by the selected `MediaStream` when
building the Media3 media source. Avoid retry loops: attempt one fresh
resolution for a playback failure, then surface the new failure if recovery
also fails. Do not automatically re-resolve for unrelated errors such as
unsupported codecs or a user-initiated stop.

## 3. Restore after app/process restart

Load the last `PlaybackResumeState` from the app's durable store and call
`engine.recoverPlayback(checkpoint)` before preparing the player. This always
obtains a fresh stream URL; it does not reuse the previous signed URL. The
returned `resumePositionMs` is preserved and clamped to the last valid
millisecond when the new media duration is known.

## API contract

- `PlaybackResumeState` is serializable and safe to store in DataStore/Room.
- `sourceUrl` is the canonical source/page URL, not a temporary media URL.
- `positionMs` is the saved playback position in milliseconds.
- `wasPlaying` lets the app decide whether to resume automatically or remain
  paused.
- `LynoxEngine.recoverPlayback(state)` performs a fresh resolution and returns
  the new `ResolvedMedia` plus the seek position.
- The app must install the fresh stream, pass its HTTP headers, prepare the
  player, seek, and optionally resume. Lynox Engine does not control the player
  or write to the app's storage.

The recovery API is provider-neutral: it calls the configured
`MediaResolver`, so the same contract works with any resolver that can
re-resolve its original source URL.
