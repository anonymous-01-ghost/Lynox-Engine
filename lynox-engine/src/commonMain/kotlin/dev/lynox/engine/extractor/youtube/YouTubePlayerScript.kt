package dev.lynox.engine.extractor.youtube

/**
 * Platform bridge for executing YouTube's current player JavaScript.
 *
 * The extraction and request logic remains in Lynox Engine. Android supplies a
 * JavaScript runtime through this interface; no extractor library is required.
 */
interface YouTubePlayerScriptExecutor {
    suspend fun execute(playerScript: String, expression: String): String
}

internal data class YouTubePlayerScript(
    val playerId: String,
    val url: String,
    val signatureTimestamp: Long,
    val functionName: String,
    val executableSource: String
)

internal object YouTubePlayerScriptParser {
    private val playerIdRegex = Regex("""player/([A-Za-z0-9_-]{6,})/""")
    private val timestampRegex = Regex("""signatureTimestamp\s*[:=]\s*(\d+)""")
    // Identify the URL/signature helper by its player-specific marker, not its
    // parameter count or use of the native URL constructor.
    // Current player builds may wrap URL handling in their own URL-like object.
    private val transformFunctionRegex = Regex(
        """(?:function\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*\([^)]*\)\s*\{|(?:var\s+|let\s+|const\s+)?([A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*(?:async\s*)?function\s*\([^)]*\)\s*\{|(?:var\s+|let\s+|const\s+)?([A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*(?:async\s*)?\([^)]*\)\s*=>\s*\{)"""
    )
    private val markerRegex = Regex("""\.set\s*\(\s*["']alr["']\s*,\s*["']yes["']\s*\)""")
    private val wrapperEndRegex = Regex("""\}\s*\)\s*\(\s*_yt_player\s*\)\s*;?""")

    fun extractPlayerId(iframeApi: String): String? {
        val normalized = iframeApi
            .replace("\\/", "/")
            .replace("\\u002F", "/")
            .replace("\\u002f", "/")
        return playerIdRegex.find(normalized)?.groupValues?.get(1)
    }

    fun playerScriptUrls(playerId: String): List<String> {
        require(playerId.matches(Regex("[A-Za-z0-9_-]{6,}"))) { "Invalid YouTube player id" }
        return listOf(
            "https://www.youtube.com/s/player/$playerId/player_ias.vflset/en_US/base.js",
            "https://www.youtube.com/s/player/$playerId/player_es6.vflset/en_US/base.js"
        )
    }

    /**
     * NewPipe-compatible discovery fallback: the embedded watch page may expose the
     * exact player script URL even when the IFrame API URL cannot be parsed.
     */
    fun extractPlayerScriptUrl(embedHtml: String): String? {
        val jsonUrl = Regex("""["']jsUrl["']\\s*:\\s*["']([^"']+base\\.js[^"']*)["']""")
            .find(embedHtml)?.groupValues?.get(1)
        val scriptUrl = jsonUrl ?: Regex(
            """<script\\b[^>]*\\bsrc\\s*=\\s*["']([^"']*base\\.js[^"']*)["']""",
            RegexOption.IGNORE_CASE
        ).find(embedHtml)?.groupValues?.get(1) ?: return null

        val normalized = scriptUrl
            .replace("\\\\/", "/")
            .replace("\\\\u002F", "/")
            .replace("\\\\u002f", "/")
            .replace("&amp;", "&")
        val absolute = when {
            normalized.startsWith("https://", ignoreCase = true) -> normalized
            normalized.startsWith("//") -> "https:$normalized"
            normalized.startsWith("/") -> "https://www.youtube.com$normalized"
            else -> return null
        }
        return absolute.takeIf {
            it.startsWith("https://www.youtube.com/") &&
                it.contains("/s/player/") && it.endsWith("base.js")
        }
    }

    fun playerIdFromScriptUrl(scriptUrl: String): String? =
        Regex("""/s/player/([A-Za-z0-9_-]{6,})/""")
            .find(scriptUrl)?.groupValues?.get(1)

    fun signatureTimestamp(playerScript: String): Long =
        timestampRegex.find(playerScript)?.groupValues?.get(1)?.toLongOrNull()
            ?: throw IllegalArgumentException("YouTube player script did not expose signatureTimestamp")

    fun transformFunctionName(playerScript: String): String? {
        for (candidate in transformFunctionRegex.findAll(playerScript)) {
            val openingBrace = candidate.range.last
            val body = extractBalancedBlock(playerScript, openingBrace) ?: continue
            val name = (1..3).asSequence()
                .map { candidate.groupValues[it] }
                .firstOrNull(String::isNotBlank) ?: continue
            // NewPipe's current matcher keys off this marker because the player
            // helper is not required to call the native URL constructor.
            if (markerRegex.containsMatchIn(body)) {
                return name
            }
        }
        return null
    }

    fun addTransformBridge(playerScript: String, functionName: String): String {
        require(functionName.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*"))) {
            "Invalid player transform function name"
        }
        val closing = wrapperEndRegex.findAll(playerScript).lastOrNull()
            ?: throw IllegalArgumentException("YouTube player script wrapper was not recognized")

        val bridge = """
            window.__lynoxTransform = function(streamUrl, signatureParameter, encryptedSignature) {
                const transformed = $functionName(
                    streamUrl,
                    signatureParameter || "s",
                    encryptedSignature || undefined
                );
                if (!transformed) {
                    throw new Error("YouTube player transform returned no URL");
                }
                const prototype = Object.getPrototypeOf(transformed);
                const methods = Object.getOwnPropertyNames(prototype);
                const ignored = ["constructor", "clone", "set", "get"];
                let transformInvoked = false;
                for (let index = 0; index < methods.length; index++) {
                    const method = methods[index];
                    if (ignored.indexOf(method) !== -1) continue;
                    if (typeof transformed[method] === "function") {
                        transformed[method]();
                        transformInvoked = true;
                        break;
                    }
                }
                if (!transformInvoked) {
                    throw new Error("YouTube player transform method was not found");
                }
                const signature = signatureParameter
                    ? transformed.get(signatureParameter)
                    : null;
                const throttling = transformed.get("n");
                return {
                    url: transformed.toString(),
                    signature: signature ? decodeURIComponent(signature) : null,
                    n: throttling ? decodeURIComponent(throttling) : null
                };
            };
        """.trimIndent()

        return buildString(playerScript.length + bridge.length + 2) {
            append(playerScript, 0, closing.range.first)
            append('\n')
            append(bridge)
            append('\n')
            append(playerScript.substring(closing.range.first))
        }
    }

    fun invocation(url: String, signatureParameter: String?, encryptedSignature: String?): String {
        return "JSON.stringify(window.__lynoxTransform(" +
            "${javascriptString(url)}," +
            "${signatureParameter?.let(::javascriptString) ?: "null"}," +
            "${encryptedSignature?.let(::javascriptString) ?: "null"}))"
    }

    private fun javascriptString(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\u0008' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (char.code < 0x20) {
                    append("\\u")
                    append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
        append('"')
    }

    /**
     * Finds a JavaScript block while ignoring braces inside strings and comments.
     * This is deliberately a small structural scanner, not a JavaScript interpreter.
     */
    private fun extractBalancedBlock(source: String, openingBrace: Int): String? {
        if (openingBrace !in source.indices || source[openingBrace] != '{') return null
        var depth = 0
        var quote: Char? = null
        var escaped = false
        var lineComment = false
        var blockComment = false
        var index = openingBrace

        while (index < source.length) {
            val current = source[index]
            val next = source.getOrNull(index + 1)

            if (lineComment) {
                if (current == '\n') lineComment = false
            } else if (blockComment) {
                if (current == '*' && next == '/') {
                    blockComment = false
                    index++
                }
            } else if (quote != null) {
                if (escaped) {
                    escaped = false
                } else if (current == '\\') {
                    escaped = true
                } else if (current == quote) {
                    quote = null
                }
            } else {
                when {
                    current == '/' && next == '/' -> {
                        lineComment = true
                        index++
                    }
                    current == '/' && next == '*' -> {
                        blockComment = true
                        index++
                    }
                    current == '"' || current == '\'' || current.code == 96 -> quote = current
                    current == '{' -> depth++
                    current == '}' -> {
                        depth--
                        if (depth == 0) return source.substring(openingBrace, index + 1)
                    }
                }
            }
            index++
        }
        return null
    }
}
