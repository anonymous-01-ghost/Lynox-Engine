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
    val signatureTimestamp: Long?,
    val signatureFunction: YouTubePlayerScriptParser.SignatureFunction?,
    val throttlingFunctionName: String?,
    val executableSource: String
)

internal object YouTubePlayerScriptParser {
    private val playerIdRegex = Regex("""player/([A-Za-z0-9_-]{6,})/""")
    private val timestampRegex = Regex("""signatureTimestamp\s*[:=]\s*(\d+)""")
    // Identify the URL/signature helper by its player-specific marker, not its
    // parameter count or use of the native URL constructor.
    // Current player builds may wrap URL handling in their own URL-like object.
    private val transformFunctionRegex = Regex(
        """(?:function\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*\([^)]*\)\s*\{|(?:var\s+|let\s+|const\s+)?([A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*(?:async\s*)?function\s*\([^)]*\)\s*\{|(?:var\s+|let\s+|const\s+)?([A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*(?:async\s*)?(?:\([^)]*\)|[A-Za-z_$][A-Za-z0-9_$]*)\s*=>\s*\{)"""
    )
    // Signature deobfuscation and n throttling use different player functions.
    // These patterns follow NewPipe's independent signature-function discovery.
    private val signatureFunctionPatterns = listOf(
        // Legacy URL/signature helper marker also supported by NewPipe.
        Regex("""(\w*)=function[\s\S]*?\{[\s\S]*?set\(["']alr["'],["']yes["']\);\w&&"""),
        Regex("""\b[A-Za-z0-9_$]+&&\([A-Za-z0-9_$]+=([A-Za-z0-9_$]{2,})\((\d+,)decodeURIComponent\([A-Za-z0-9_$.]+\)\)"""),
        Regex("""\b[A-Za-z0-9_$]+&&\([A-Za-z0-9_$]+=([A-Za-z0-9_$]{2,})\(decodeURIComponent\([A-Za-z0-9_$.]+\)\)"""),
        Regex("""\bm=([A-Za-z0-9_$]{2,})\(decodeURIComponent\(h\.s\)\)"""),
        Regex("""\bc&&\(c=([A-Za-z0-9_$]{2,})\(decodeURIComponent\(c\)\)"""),
        Regex("""(?:\b|[^A-Za-z0-9$])([A-Za-z0-9_$]{2,})\s*=\s*function\(\s*a\s*\)\s*\{\s*a\s*=\s*a\.split\(\s*""\s*\)"""),
        Regex("""([A-Za-z0-9_$]+)\s*=\s*function\((\w+)\)\{\s*\2=\s*\2\.split\(\s*""\s*\)\s*;"""),

    )
    private val globalSignatureArrayRegex = Regex(
        """(var [A-z]+=['"][\s\S]*['"].split\("[;{]"\))"""
    )
    private val signatureHelperObjectNameRegex = Regex("""[;,]([A-Za-z0-9_$]{2,})\[..""")
    private val markerRegex = Regex("""\.set\s*\(\s*["']alr["']\s*,\s*["']yes["']\s*\)""")
    private val wrapperEndRegex = Regex("""\}\s*\)\s*\(\s*_yt_player\s*\)\s*;?""")

    fun extractPlayerId(iframeApi: String): String? {
        val normalized = iframeApi
            .replace("\\/", "/")
            .replace("\\u002F", "/")
            .replace("\\u002f", "/")
        return playerIdRegex.find(normalized)?.groups?.get(1)?.value
    }

    fun playerScriptUrls(playerId: String): List<String> {
        require(playerId.matches(Regex("[A-Za-z0-9_-]{6,}"))) { "Invalid YouTube player id" }
        // NewPipe's primary IFrame route resolves the player hash to this exact base.js path.
        return listOf("https://www.youtube.com/s/player/$playerId/player_ias.vflset/en_GB/base.js")
    }

    /**
     * NewPipe-compatible discovery fallback: the embedded watch page may expose the
     * exact player script URL even when the IFrame API URL cannot be parsed.
     */
    fun extractPlayerScriptUrl(embedHtml: String): String? {
        val jsonUrl = Regex("""["']jsUrl["']\s*:\s*["']([^"']+base\.js[^"']*)["']""")
            .find(embedHtml)?.groups?.get(1)?.value
        val scriptUrl = jsonUrl ?: Regex(
            """<script\b[^>]*\bsrc\s*=\s*["']([^"']*base\.js[^"']*)["']""",
            RegexOption.IGNORE_CASE
        ).find(embedHtml)?.groups?.get(1)?.value ?: return null

        val normalized = scriptUrl
            .replace("\\/", "/")
            .replace("\\u002F", "/")
            .replace("\\u002f", "/")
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
            .find(scriptUrl)?.groups?.get(1)?.value

    fun signatureTimestamp(playerScript: String): Long? =
        timestampRegex.find(playerScript)?.groups?.get(1)?.value?.toLongOrNull()

    data class SignatureFunction(
        val name: String,
        val prefix: String,
        val functionSource: String,
        val dependenciesSource: String
    )

    /**
     * Extract the signature function and the small set of dependencies it uses.
     * This mirrors NewPipe's strategy: identify the call site, get the function
     * body, then include its global split array and helper object when present.
     */
    fun signatureFunction(playerScript: String): SignatureFunction? {

        for (pattern in signatureFunctionPatterns.drop(1)) {
            val match = pattern.find(playerScript) ?: continue
            val name = match.groups.get(1)?.value.orEmpty()
            if (!name.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*"))) continue
            val capturedPrefix = if (match.groups.size > 2) match.groups.get(2)?.value.orEmpty() else ""
            // Only call-site captures such as "2," are extra arguments. A
            // formal parameter list from the legacy marker pattern is not one.
            val prefix = capturedPrefix.takeIf { it.matches(Regex("\\d+,")) }.orEmpty()
            val functionSource = extractAssignedFunction(playerScript, name) ?: continue
            val helperName = signatureHelperObjectNameRegex.find(functionSource)?.groups?.get(1)?.value
            val helperSource = helperName?.let { extractAssignedObject(playerScript, it) }
            if (helperName != null && helperSource == null) continue
            val globalArray = globalSignatureArrayRegex.find(playerScript)?.groups?.get(1)?.value
            val dependencies = listOfNotNull(globalArray, helperSource)
                .distinct()
                .joinToString("\n")
            return SignatureFunction(name, prefix, functionSource, dependencies)
        }
        // NewPipe's legacy player layout identifies the URL/signature helper by
        // the alr marker inside its own balanced function body. Do not use a
        // dot-all regex here: it can cross function boundaries and capture the
        // wrong assignment on minified player builds.
        for (candidate in transformFunctionRegex.findAll(playerScript)) {
            val name = (1..3).asSequence()
                .map { candidate.groups[it]?.value.orEmpty() }
                .firstOrNull(String::isNotBlank) ?: continue
            val body = extractBalancedBlock(playerScript, candidate.range.last) ?: continue
            if (!markerRegex.containsMatchIn(body)) continue
            val functionSource = extractAssignedFunction(playerScript, name) ?: continue
            return SignatureFunction(name, "", functionSource, "")
        }

        return null
    }

    private fun extractAssignedFunction(source: String, name: String): String? {
        val escapedName = Regex.escape(name)
        // NewPipe extracts the exact function selected by the player call site.
        // Support function expressions, block-bodied arrows and declarations,
        // including let/const bindings used by newer minified player builds.
        val declarationPatterns = listOf(
            Regex("""(?:var\s+|let\s+|const\s+)?@@NAME@@\s*=\s*(?:async\s*)?function\s*\([^)]*\)\s*\{""".replace("@@NAME@@", escapedName)),
            Regex("""(?:var\s+|let\s+|const\s+)?@@NAME@@\s*=\s*(?:async\s*)?(?:\([^)]*\)|[A-Za-z_$][A-Za-z0-9_$]*)\s*=>\s*\{""".replace("@@NAME@@", escapedName)),
            Regex("""function\s+@@NAME@@\s*\([^)]*\)\s*\{""".replace("@@NAME@@", escapedName))
        )
        val declaration = declarationPatterns
            .mapNotNull { it.find(source) }
            .minByOrNull { it.range.first } ?: return null
        val openingBrace = declaration.range.last
        val body = extractBalancedBlock(source, openingBrace) ?: return null
        val endExclusive = openingBrace + body.length
        return source.substring(declaration.range.first, endExclusive).trimEnd() + ";"
    }

    private fun extractAssignedObject(source: String, name: String): String? {
        val declaration = Regex(
            """(?:var\s+|let\s+|const\s+)?@@NAME@@\s*=\s*\{""".replace("@@NAME@@", Regex.escape(name))
        ).find(source) ?: return null
        val openingBrace = declaration.range.last
        val body = extractBalancedBlock(source, openingBrace) ?: return null
        val endExclusive = openingBrace + body.length
        return source.substring(declaration.range.first, endExclusive).trimEnd() + ";"
    }

    fun transformFunctionName(playerScript: String): String? {
        for (candidate in transformFunctionRegex.findAll(playerScript)) {
            val openingBrace = candidate.range.last
            val body = extractBalancedBlock(playerScript, openingBrace) ?: continue
            val name = (1..3).asSequence()
                .map { candidate.groups[it]?.value.orEmpty() }
                .firstOrNull(String::isNotBlank) ?: continue
            // NewPipe's current matcher keys off this marker because the player
            // helper is not required to call the native URL constructor.
            if (markerRegex.containsMatchIn(body)) {
                return name
            }
        }
        return null
    }

    fun addTransformBridge(
        playerScript: String,
        signatureFunction: SignatureFunction?,
        throttlingFunctionName: String?
    ): String {
        require(
            throttlingFunctionName == null ||
                throttlingFunctionName.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*"))
        ) { "Invalid player throttling function name" }
        val closing = wrapperEndRegex.findAll(playerScript).lastOrNull()
            ?: throw IllegalArgumentException("YouTube player script wrapper was not recognized")
        val signatureCallArguments = signatureFunction?.prefix.orEmpty() + "encryptedSignature"
        val signatureBridge = if (signatureFunction != null) """
            window.__lynoxTransformSignature = function(streamUrl, signatureParameter, encryptedSignature) {
                const decodedValue = ${signatureFunction.name}($signatureCallArguments);
                const decoded = decodedValue == null ? "" : String(decodedValue);
                if (!decoded) {
                    throw new Error("YouTube signature function returned an empty value");
                }
                const target = new URL(streamUrl);
                target.searchParams.set(signatureParameter || "signature", decoded);
                return target.toString();
            };
        """.trimIndent() else """
            window.__lynoxTransformSignature = function() {
                throw new Error("YouTube signature deobfuscation function was not found");
            };
        """.trimIndent()
        val throttlingBridge = throttlingFunctionName?.let { helperName ->
            """
                window.__lynoxTransformThrottling = function(streamUrl) {
                    const originalUrl = new URL(streamUrl);
                    const encryptedN = originalUrl.searchParams.get("n");
                    if (!encryptedN) return originalUrl.toString();
                    const playerUrl = ${helperName}("https://www.youtube.com/", "s", undefined);
                    if (!playerUrl || typeof playerUrl.set !== "function" ||
                        typeof playerUrl.get !== "function") {
                        throw new Error("YouTube throttling helper did not return a URL-like object");
                    }
                    playerUrl.set("n", encryptedN);
                    const prototype = Object.getPrototypeOf(playerUrl);
                    const methods = Object.keys(prototype).concat(Object.getOwnPropertyNames(prototype));
                    const ignored = ["constructor", "clone", "set", "get"];
                    let invoked = false;
                    for (let index = 0; index < methods.length; index++) {
                        const method = methods[index];
                        if (ignored.indexOf(method) !== -1) continue;
                        if (typeof playerUrl[method] === "function") {
                            playerUrl[method]();
                            invoked = true;
                            break;
                        }
                    }
                    if (!invoked) {
                        throw new Error("YouTube throttling transform method was not found");
                    }
                    const decodedN = playerUrl.get("n");
                    if (!decodedN || decodedN === encryptedN) {
                        throw new Error("YouTube throttling parameter was not transformed");
                    }
                    originalUrl.searchParams.set("n", decodedN);
                    return originalUrl.toString();
                };
            """.trimIndent()
        } ?: """
            window.__lynoxTransformThrottling = function() {
                throw new Error("YouTube throttling deobfuscation function was not found");
            };
        """.trimIndent()
        val bridge = """
            // The full player script is already in this IIFE scope. Do not redeclare
            // extracted let/const helpers: NewPipe's standalone snippets need copies,
            // but this in-scope bridge can call the original declarations directly.
            $signatureBridge
            $throttlingBridge
        """.trimIndent()
        return buildString(playerScript.length + bridge.length + 2) {
            append(playerScript, 0, closing.range.first)
            append('\n')
            append(bridge)
            append('\n')
            append(playerScript.substring(closing.range.first))
        }
    }

    /** Compatibility overload for callers that provide only a player URL helper. */
    fun addTransformBridge(
        playerScript: String,
        signatureFunctionName: String?,
        signatureFunctionPrefix: String,
        throttlingFunctionName: String
    ): String {
        val legacySignature = signatureFunctionName?.let {
            SignatureFunction(it, signatureFunctionPrefix, "", "")
        }
        return addTransformBridge(playerScript, legacySignature, throttlingFunctionName)
    }

    /** Backwards-compatible test/helper overload. */
    fun addTransformBridge(playerScript: String, functionName: String): String =
        addTransformBridge(playerScript, null, functionName)

    fun signatureInvocation(url: String, signatureParameter: String, encryptedSignature: String): String =
        "JSON.stringify(window.__lynoxTransformSignature(" +
            "${javascriptString(url)}," +
            "${javascriptString(signatureParameter)}," +
            "${javascriptString(encryptedSignature)}))"

    fun throttlingInvocation(url: String): String =
        "JSON.stringify(window.__lynoxTransformThrottling(${javascriptString(url)}))"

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
                    current == '/' && isRegexLiteralStart(source, index) -> {
                        index = skipRegexLiteral(source, index)
                        continue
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

    /**
     * Distinguish a JavaScript regular-expression literal from division by checking
     * the preceding token. This prevents braces inside regexes from terminating a
     * function body scan early.
     */
    private fun isRegexLiteralStart(source: String, slashIndex: Int): Boolean {
        var previous = slashIndex - 1
        while (previous >= 0 && source[previous].isWhitespace()) previous--
        if (previous < 0) return true

        val char = source[previous]
        if (char in "([{=,:;!?&|+-*%^~<>") return true
        if (char.isLetterOrDigit() || char == '_' || char == '$') {
            var start = previous
            while (start > 0 &&
                (source[start - 1].isLetterOrDigit() || source[start - 1] == '_' || source[start - 1] == '$')
            ) {
                start--
            }
            return source.substring(start, previous + 1) in setOf(
                "return", "case", "throw", "typeof", "void", "delete",
                "in", "of", "yield", "await", "else", "do"
            )
        }
        return false
    }

    /** Returns the first index after a regular-expression literal and its flags. */
    private fun skipRegexLiteral(source: String, slashIndex: Int): Int {
        var index = slashIndex + 1
        var escaped = false
        var inCharacterClass = false
        while (index < source.length) {
            val char = source[index]
            if (escaped) {
                escaped = false
            } else {
                when {
                    char == '\\' -> escaped = true
                    char == '[' -> inCharacterClass = true
                    char == ']' -> inCharacterClass = false
                    char == '/' && !inCharacterClass -> {
                        index++
                        while (index < source.length && source[index].isLetter()) index++
                        return index
                    }
                    char == '\n' || char == '\r' -> return index
                }
            }
            index++
        }
        return index
    }
}
