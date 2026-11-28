package dev.lynox.engine.extractor

import dev.lynox.engine.model.EngineError
import dev.lynox.engine.model.EngineResult

/**
 * Resolves a publicly accessible direct media-file URL without a server or
 * network request. This adapter does not discover pages, playlists, or streams
 * inside third-party services.
 *
 * Only extensions with an unambiguous or broadly supported media type are
 * accepted. HLS/DASH manifests and service watch-page URLs are intentionally
 * not treated as direct media files.
 */
class DirectUrlMediaResolver : MediaResolver {

    override suspend fun resolve(sourceUrl: String): EngineResult<ResolvedMedia> {
        val url = sourceUrl.trim()
        if (!isHttpUrl(url)) {
            return EngineResult.Failure(
                EngineError.InvalidRequest("sourceUrl must be an absolute HTTP or HTTPS URL")
            )
        }

        val path = url.substringBefore('#').substringBefore('?')
        val fileName = path.substringAfterLast('/')
        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase()

        val mediaType = MEDIA_TYPES[extension]
            ?: return EngineResult.Failure(
                EngineError.InvalidRequest("URL does not identify a supported direct media file")
            )

        return EngineResult.Success(
            ResolvedMedia(
                sourceUrl = url,
                streams = listOf(
                    MediaStream(
                        url = url,
                        kind = mediaType.kind,
                        mimeType = mediaType.mimeType,
                        isDefault = true
                    )
                )
            )
        )
    }

    private fun isHttpUrl(url: String): Boolean {
        val isHttp = url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("http://", ignoreCase = true)
        if (!isHttp) return false
        val authority = url.substringAfter("://", "")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        return isValidAuthority(authority)
    }

    private fun isValidAuthority(authority: String): Boolean {
        if (authority.isBlank() || authority.any { it.isWhitespace() || it == '@' || it == '\\\\' }) {
            return false
        }

        val host: String
        val port: String?
        if (authority.startsWith("[")) {
            val closingBracket = authority.indexOf(']')
            if (closingBracket <= 1) return false
            host = authority.substring(1, closingBracket)
            val suffix = authority.substring(closingBracket + 1)
            if (suffix.isNotEmpty() && !suffix.startsWith(":")) return false
            port = suffix.takeIf { it.isNotEmpty() }?.drop(1)
            if (host.count { it == ':' } < 2 ||
                host.any { !(it.isDigit() || it.lowercaseChar() in 'a'..'f' || it == ':' || it == '.') }
            ) return false
        } else {
            val separator = authority.lastIndexOf(':')
            if (separator >= 0 && authority.indexOf(':') != separator) return false
            host = if (separator >= 0) authority.substring(0, separator) else authority
            port = if (separator >= 0) authority.substring(separator + 1) else null
            if (host.isBlank() || host.startsWith('.') || host.endsWith('.') || ".." in host ||
                host.any { !(it.isLetterOrDigit() || it == '-' || it == '.') }
            ) return false
            if (host.split('.').any { label ->
                    label.isEmpty() || label.startsWith('-') || label.endsWith('-')
                }
            ) return false
        }

        if (port != null) {
            val number = port.toIntOrNull() ?: return false
            if (number !in 1..65535) return false
        }
        return host.isNotBlank()
    }

    private data class MediaType(
        val mimeType: String,
        val kind: MediaStreamKind
    )

    private companion object {
        val AUDIO = MediaStreamKind.AUDIO
        val AUDIO_VIDEO = MediaStreamKind.AUDIO_VIDEO

        val MEDIA_TYPES = mapOf(
            "mp3" to MediaType("audio/mpeg", AUDIO),
            "m4a" to MediaType("audio/mp4", AUDIO),
            "aac" to MediaType("audio/aac", AUDIO),
            "ogg" to MediaType("audio/ogg", AUDIO),
            "oga" to MediaType("audio/ogg", AUDIO),
            "opus" to MediaType("audio/opus", AUDIO),
            "wav" to MediaType("audio/wav", AUDIO),
            "flac" to MediaType("audio/flac", AUDIO),
            "mp4" to MediaType("video/mp4", AUDIO_VIDEO),
            "m4v" to MediaType("video/x-m4v", AUDIO_VIDEO),
            "webm" to MediaType("video/webm", AUDIO_VIDEO),
            "mov" to MediaType("video/quicktime", AUDIO_VIDEO),
            "mkv" to MediaType("video/x-matroska", AUDIO_VIDEO)
        )
    }
}
