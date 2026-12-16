package dev.lynox.engine

import dev.lynox.engine.extractor.MediaResolver
import dev.lynox.engine.extractor.MediaStream
import dev.lynox.engine.extractor.MediaStreamKind
import dev.lynox.engine.extractor.ResolvedMedia
import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest

class PlaybackRecoveryTest {
    @Test
    fun recoveryResolvesSourceAgainAndPreservesSavedPosition() = runTest {
        val resolvedUrls = mutableListOf<String>()
        var resolutionCount = 0
        val resolver = object : MediaResolver {
            override suspend fun resolve(sourceUrl: String): EngineResult<ResolvedMedia> {
                resolvedUrls += sourceUrl
                resolutionCount++
                return EngineResult.Success(
                    ResolvedMedia(
                        sourceUrl = sourceUrl,
                        title = "Recovered track",
                        durationSeconds = 240L,
                        streams = listOf(
                            MediaStream(
                                url = "https://cdn.example.test/fresh-$resolutionCount.m4a",
                                kind = MediaStreamKind.AUDIO,
                                mimeType = "audio/mp4"
                            )
                        )
                    )
                )
            }
        }
        val engine = LynoxEngine(mediaResolver = resolver)
        val source = "https://www.youtube.com/watch?v=abcdefghijk"

        // Initial resolution and recovery must be two independent resolver calls.
        engine.resolveMedia(source)
        val recovered = assertIs<EngineResult.Success<PlaybackRecovery>>(
            engine.recoverPlayback(
                PlaybackResumeState(
                    sourceUrl = source,
                    positionMs = 73_500L,
                    wasPlaying = true
                )
            )
        )

        assertEquals(2, resolutionCount)
        assertEquals(listOf(source, source), resolvedUrls)
        assertEquals("https://cdn.example.test/fresh-2.m4a", recovered.value.media.streams.single().url)
        assertEquals(73_500L, recovered.value.resumePositionMs)
    }

    @Test
    fun recoveryClampsPositionToTheEndOfFreshMedia() = runTest {
        val engine = LynoxEngine(mediaResolver = object : MediaResolver {
            override suspend fun resolve(sourceUrl: String) = EngineResult.Success(
                ResolvedMedia(
                    sourceUrl = sourceUrl,
                    durationSeconds = 60L,
                    streams = listOf(
                        MediaStream(
                            url = "https://cdn.example.test/fresh.m4a",
                            kind = MediaStreamKind.AUDIO,
                            mimeType = "audio/mp4"
                        )
                    )
                )
            )
        })

        val recovered = assertIs<EngineResult.Success<PlaybackRecovery>>(
            engine.recoverPlayback(
                PlaybackResumeState(
                    sourceUrl = "https://media.example.test/source",
                    positionMs = 90_000L
                )
            )
        )

        assertEquals(59_999L, recovered.value.resumePositionMs)
    }

    @Test
    fun recoveryPropagatesResolverFailure() = runTest {
        val engine = LynoxEngine(mediaResolver = object : MediaResolver {
            override suspend fun resolve(sourceUrl: String) =
                EngineResult.Failure(EngineError.Network("offline"))
        })

        val result = assertIs<EngineResult.Failure>(
            engine.recoverPlayback(
                PlaybackResumeState(
                    sourceUrl = "https://media.example.test/source",
                    positionMs = 10_000L
                )
            )
        )

        assertIs<EngineError.Network>(result.error)
    }

    @Test
    fun resumeStateRejectsNegativePositionAndBlankSource() {
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            PlaybackResumeState(
                sourceUrl = "https://media.example.test/source",
                positionMs = -1L
            )
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            PlaybackResumeState(sourceUrl = " ", positionMs = 0L)
        }
    }
}
