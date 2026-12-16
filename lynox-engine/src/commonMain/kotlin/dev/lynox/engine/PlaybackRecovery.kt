package dev.lynox.engine

import dev.lynox.engine.extractor.ResolvedMedia
import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult
import kotlinx.serialization.Serializable

/**
 * Durable, provider-independent playback checkpoint.
 *
 * Persist this value in the consuming app (for example, DataStore or Room).
 * [sourceUrl] must be the original page/source URL, never a signed stream URL.
 */
@Serializable
data class PlaybackResumeState(
    val sourceUrl: String,
    val positionMs: Long,
    val wasPlaying: Boolean = false,
    val savedAtEpochMillis: Long? = null
) {
    init {
        require(sourceUrl.isNotBlank()) { "sourceUrl cannot be blank" }
        require(positionMs >= 0L) { "positionMs cannot be negative" }
        require(savedAtEpochMillis == null || savedAtEpochMillis >= 0L) {
            "savedAtEpochMillis cannot be negative"
        }
    }
}

/** Freshly resolved media together with the position the playback client should seek to. */
data class PlaybackRecovery(
    val media: ResolvedMedia,
    val resumePositionMs: Long
)

/**
 * Obtains fresh stream URLs for a previously saved playback checkpoint.
 *
 * Call this when the player reports an expired/invalid stream, or when restoring
 * playback after the app/process has been restarted. The returned URL must be
 * installed in the playback client before seeking to [PlaybackRecovery.resumePositionMs].
 *
 * This deliberately performs a new source resolution and never reuses the old
 * signed stream URL. Playback itself and durable checkpoint storage remain the
 * responsibility of the consuming application.
 */
suspend fun LynoxEngine.recoverPlayback(
    state: PlaybackResumeState
): EngineResult<PlaybackRecovery> {
    if (state.sourceUrl.isBlank() || state.positionMs < 0L) {
        return EngineResult.Failure(
            EngineError.InvalidRequest("Playback resume state contains an invalid source URL or position")
        )
    }

    return when (val result = resolveMedia(state.sourceUrl)) {
        is EngineResult.Success -> {
            val durationMs = result.value.durationSeconds
                ?.takeIf { it > 0L }
                ?.let { seconds ->
                    if (seconds > Long.MAX_VALUE / 1_000L) Long.MAX_VALUE
                    else seconds * 1_000L
                }
            val safePosition = durationMs?.let { state.positionMs.coerceAtMost((it - 1L).coerceAtLeast(0L)) }
                ?: state.positionMs
            EngineResult.Success(
                PlaybackRecovery(
                    media = result.value,
                    resumePositionMs = safePosition
                )
            )
        }
        is EngineResult.Failure -> result
    }
}
