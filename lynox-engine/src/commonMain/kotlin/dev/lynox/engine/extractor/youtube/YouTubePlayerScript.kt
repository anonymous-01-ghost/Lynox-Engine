package dev.lynox.engine.extractor.youtube

/**
 * Platform bridge for executing YouTube's player JavaScript.
 *
 * Every discovery step is implemented in Lynox Engine: the player script is
 * inspected locally by the structural scanner below, and the injected bridge
 * exposes only two entry points inside the page. Android supplies the
 * JavaScript runtime through this interface; no extractor library is used.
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

/**
 * Structural reader for YouTube's minified player script.
 *
 * The player bundles every helper as a plain function expression or arrow
 * function. Instead of guessing with a list of textual patterns, this reader
 * resolves the exact declaration that the player itself uses:
 *
 *  - the signature helper is the function invoked with the value that is
 *    wrapped in `decodeURIComponent(...)`, and its body splits and joins the
 *    signature string;
 *  - the throttling helper is the function that marks the resolved URL object
 *    with `set("alr","yes")`;
 *  - the signature table and the helper object are the declarations that the
 *    resolved helper actually references.
 */
internal object YouTubePlayerScriptParser {

    private val playerPathRegex = Regex("""player/([A-Za-z0-9_-]{6,})/""")
    private val scriptSourceRegex = Regex(
        """<script\b[^>]*\bsrc\s*=\s*["']([^"']*base\.js[^"']*)["']""",
        RegexOption.IGNORE_CASE
    )
    private val jsUrlRegex = Regex("""["']jsUrl["']\s*:\s*["']([^"']+base\.js[^"']*)["']""")
    private val wrapperEndRegex = Regex("""\}\s*\)\s*\(\s*_yt_player\s*\)\s*;?""")

    // ---------------------------------------------------------------------
    // Player location
    // ---------------------------------------------------------------------

    fun extractPlayerId(iframeApi: String): String? =
        playerPathRegex.find(normalizeSlashes(iframeApi))?.groupValues?.get(1)

    fun playerScriptUrls(playerId: String): List<String> {
        require(playerId.matches(Regex("[A-Za-z0-9_-]{6,}"))) { "Invalid YouTube player id" }
        return listOf("https://www.youtube.com/s/player/$playerId/player_ias.vflset/en_GB/base.js")
    }

    fun extractPlayerScriptUrl(embedHtml: String): String? {
        val raw = jsUrlRegex.find(embedHtml)?.groupValues?.get(1)
            ?: scriptSourceRegex.find(embedHtml)?.groupValues?.get(1)
            ?: return null
        val normalized = normalizeSlashes(raw).replace("&amp;", "&")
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
        Regex("""/s/player/([A-Za-z0-9_-]{6,})/""").find(scriptUrl)?.groupValues?.get(1)

    fun signatureTimestamp(playerScript: String): Long? {
        val key = "signatureTimestamp"
        var index = playerScript.indexOf(key)
        while (index >= 0) {
            var cursor = nextNonSpace(playerScript, index + key.length)
            if (cursor < playerScript.length &&
                (playerScript[cursor] == ':' || playerScript[cursor] == '=')
            ) {
                cursor = nextNonSpace(playerScript, cursor + 1)
                val start = cursor
                while (cursor < playerScript.length && playerScript[cursor].isDigit()) cursor++
                if (cursor > start) {
                    playerScript.substring(start, cursor).toLongOrNull()?.let { return it }
                }
            }
            index = playerScript.indexOf(key, index + key.length)
        }
        return null
    }

    // ---------------------------------------------------------------------
    // Signature deobfuscation
    // ---------------------------------------------------------------------

    data class SignatureFunction(
        val name: String,
        val prefix: String,
        val functionSource: String,
        val dependenciesSource: String
    )

    fun signatureFunction(playerScript: String): SignatureFunction? {
        for (site in decodeCallSites(playerScript)) {
            val definition = definitionForName(playerScript, site.name) ?: continue
            if (!isSignatureBody(definition.body)) continue
            return SignatureFunction(
                name = definition.name,
                prefix = site.prefix,
                functionSource = definition.source,
                dependenciesSource = dependenciesFor(playerScript, definition)
            )
        }
        // Older player layouts handle the signature and the URL in a single
        // helper, so no decode call site exists. That helper is still identified
        // by the marker it writes on the URL object.
        val helper = throttlingHelper(playerScript) ?: return null
        return SignatureFunction(helper.name, "", helper.source, "")
    }

    fun transformFunctionName(playerScript: String): String? =
        throttlingHelper(playerScript)?.name

    // ---------------------------------------------------------------------
    // Transform bridge
    // ---------------------------------------------------------------------

    fun addTransformBridge(
        playerScript: String,
        signatureFunction: SignatureFunction?,
        throttlingFunctionName: String?
    ): String {
        require(
            throttlingFunctionName == null ||
                throttlingFunctionName.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*"))
        ) { "Invalid player throttling function name" }
        require(
            signatureFunction == null ||
                signatureFunction.name.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*"))
        ) { "Invalid player signature function name" }

        val closing = wrapperEndRegex.findAll(playerScript).lastOrNull()
            ?: throw IllegalArgumentException("YouTube player script wrapper was not recognized")
        val signatureArguments = signatureFunction?.prefix.orEmpty() + "encryptedSignature"
        val signatureBridge = if (signatureFunction != null) """
            window.__lynoxTransformSignature = function(streamUrl, signatureParameter, encryptedSignature) {
                const decodedValue = ${signatureFunction.name}($signatureArguments);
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
                    const playerUrl = $helperName("https://www.youtube.com/", "s", undefined);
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
            // The player declarations are already in this scope, so the bridge
            // calls the original helpers directly instead of re-declaring them.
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

    // ---------------------------------------------------------------------
    // Signature call sites
    // ---------------------------------------------------------------------

    private class SignatureCallSite(val name: String, val prefix: String)

    private fun decodeCallSites(source: String): List<SignatureCallSite> {
        val sites = mutableListOf<SignatureCallSite>()
        val marker = "decodeURIComponent"
        var index = source.indexOf(marker)
        while (index >= 0) {
            callSiteBefore(source, index)?.let { sites += it }
            index = source.indexOf(marker, index + marker.length)
        }
        return sites
    }

    /**
     * Resolves `HELPER(decodeURIComponent(value))` and
     * `HELPER(2,decodeURIComponent(value))` shapes into the helper name and the
     * extra argument prefix that the call site uses.
     */
    private fun callSiteBefore(source: String, calleeIndex: Int): SignatureCallSite? {
        var cursor = previousNonSpace(source, calleeIndex)
        var prefix = ""
        if (cursor >= 0 && source[cursor] == ',') {
            val digitsEnd = previousNonSpace(source, cursor) + 1
            var digitsStart = digitsEnd
            while (digitsStart > 0 && source[digitsStart - 1].isDigit()) digitsStart--
            val digits = if (digitsStart < digitsEnd) source.substring(digitsStart, digitsEnd) else ""
            if (digits.isEmpty() || digits.length > 3) return null
            prefix = "$digits,"
            cursor = previousNonSpace(source, digitsStart)
        }
        if (cursor < 0 || source[cursor] != '(') return null
        cursor = previousNonSpace(source, cursor)
        if (cursor < 0 || !isIdentifierPart(source[cursor])) return null
        val nameEnd = cursor + 1
        var nameStart = nameEnd
        while (nameStart > 0 && isIdentifierPart(source[nameStart - 1])) nameStart--
        val name = source.substring(nameStart, nameEnd)
        if (!isIdentifierStart(name.first())) return null
        return SignatureCallSite(name, prefix)
    }

    private fun isSignatureBody(body: String): Boolean {
        val splitsCharacters = body.contains("split(\"\")") || body.contains("split('')")
        val joinsCharacters = body.contains("join(\"\")") || body.contains("join('')")
        return splitsCharacters && joinsCharacters && body.length < 6_000
    }

    // ---------------------------------------------------------------------
    // Helper declarations
    // ---------------------------------------------------------------------

    private class Definition(
        val name: String,
        val parameters: String,
        val body: String,
        val source: String,
        val sourceStart: Int,
        val bodyStart: Int,
        val bodyEnd: Int
    )

    private fun definitionForName(source: String, name: String): Definition? {
        var search = 0
        while (true) {
            val index = source.indexOf(name, search)
            if (index < 0) break
            search = index + name.length
            if (!isWordAt(source, index, name)) continue
            var cursor = nextNonSpace(source, index + name.length)
            if (cursor >= source.length || source[cursor] != '=') continue
            cursor = nextNonSpace(source, cursor + 1)
            val definition = definitionAfterAssignment(source, cursor, name, index)
            if (definition != null) return definition
        }
        // Declaration form: `function name(...)`.
        var keyword = source.indexOf("function")
        while (keyword >= 0) {
            val nameStart = nextNonSpace(source, keyword + "function".length)
            if (source.startsWith(name, nameStart) &&
                isIdentifierBoundary(source, nameStart + name.length)
            ) {
                val afterName = nextNonSpace(source, nameStart + name.length)
                if (afterName < source.length && source[afterName] == '(') {
                    parseFunctionDefinition(source, keyword)?.let { return it }
                }
            }
            keyword = source.indexOf("function", keyword + "function".length)
        }
        return null
    }

    private fun definitionAfterAssignment(
        source: String,
        cursor: Int,
        name: String,
        nameStart: Int
    ): Definition? {
        var start = cursor
        if (startsWithWord(source, start, "async")) {
            start = nextNonSpace(source, start + "async".length)
        }
        if (startsWithWord(source, start, "function")) {
            return parseFunctionDefinition(source, start, name, nameStart)
        }
        if (start < source.length && (source[start] == '(' || isIdentifierPart(source[start]))) {
            return parseArrowDefinition(source, start, name, nameStart)
        }
        return null
    }

    private fun parseFunctionDefinition(
        source: String,
        functionIndex: Int,
        fallbackName: String? = null,
        fallbackNameStart: Int = functionIndex,
        containPosition: Int = -1
    ): Definition? {
        var cursor = nextNonSpace(source, functionIndex + "function".length)
        if (cursor < source.length && source[cursor] == '*') {
            cursor = nextNonSpace(source, cursor + 1)
        }
        val declaredStart = cursor
        while (cursor < source.length && isIdentifierPart(source[cursor])) cursor++
        val declaredName = source.substring(declaredStart, cursor)
        cursor = nextNonSpace(source, cursor)
        if (cursor >= source.length || source[cursor] != '(') return null
        val paramsClose = scanBalanced(source, cursor, '(', ')', regexLiterals = false) ?: return null
        val bodyOpen = nextNonSpace(source, paramsClose + 1)
        if (bodyOpen >= source.length || source[bodyOpen] != '{') return null
        if (containPosition >= 0 && bodyOpen > containPosition) return null
        val bodyClose = scanBalanced(source, bodyOpen, '{', '}', regexLiterals = true) ?: return null
        val name = declaredName.ifBlank { fallbackName ?: return null }
        val start = if (declaredName.isNotBlank()) functionIndex else fallbackNameStart
        return Definition(
            name = name,
            parameters = source.substring(cursor + 1, paramsClose),
            body = source.substring(bodyOpen + 1, bodyClose),
            source = source.substring(start, bodyClose + 1),
            sourceStart = start,
            bodyStart = bodyOpen,
            bodyEnd = bodyClose
        )
    }

    private fun parseArrowDefinition(
        source: String,
        paramsStart: Int,
        name: String,
        nameStart: Int
    ): Definition? {
        var parameters: String
        var afterParams: Int
        if (source[paramsStart] == '(') {
            val paramsClose = scanBalanced(source, paramsStart, '(', ')', regexLiterals = false)
                ?: return null
            parameters = source.substring(paramsStart + 1, paramsClose)
            afterParams = paramsClose + 1
        } else {
            var cursor = paramsStart
            while (cursor < source.length && isIdentifierPart(source[cursor])) cursor++
            if (cursor == paramsStart) return null
            parameters = source.substring(paramsStart, cursor)
            afterParams = cursor
        }
        val arrow = nextNonSpace(source, afterParams)
        if (arrow + 1 >= source.length || source[arrow] != '=' || source[arrow + 1] != '>') return null
        val bodyOpen = nextNonSpace(source, arrow + 2)
        if (bodyOpen >= source.length || source[bodyOpen] != '{') return null
        val bodyClose = scanBalanced(source, bodyOpen, '{', '}', regexLiterals = true) ?: return null
        return Definition(
            name = name,
            parameters = parameters,
            body = source.substring(bodyOpen + 1, bodyClose),
            source = source.substring(nameStart, bodyClose + 1),
            sourceStart = nameStart,
            bodyStart = bodyOpen,
            bodyEnd = bodyClose
        )
    }

    /** Innermost declaration whose body contains [position]. */
    private fun enclosingDefinition(source: String, position: Int): Definition? {
        var best: Definition? = null
        var keyword = source.lastIndexOf("function", position)
        var inspected = 0
        while (keyword >= 0 && inspected < 48) {
            inspected++
            val named = assignedNameBefore(source, keyword)
            val candidate = parseFunctionDefinition(
                source,
                keyword,
                named?.first,
                named?.second ?: keyword,
                containPosition = position
            )
            if (candidate != null && position in candidate.bodyStart..candidate.bodyEnd) {
                if (best == null || candidate.bodyStart > best.bodyStart) best = candidate
            }
            keyword = source.lastIndexOf("function", keyword - 1)
        }
        var arrow = source.lastIndexOf("=>", position)
        inspected = 0
        while (arrow >= 0 && inspected < 24) {
            inspected++
            val candidate = arrowDefinitionAt(source, arrow)
            if (candidate != null && position in candidate.bodyStart..candidate.bodyEnd) {
                if (best == null || candidate.bodyStart > best.bodyStart) best = candidate
            }
            arrow = source.lastIndexOf("=>", arrow - 1)
        }
        return best
    }

    private fun arrowDefinitionAt(source: String, arrowIndex: Int): Definition? {
        val statement = statementStart(source, arrowIndex)
        var cursor = nextNonSpace(source, statement)
        for (keyword in listOf("var", "let", "const")) {
            if (startsWithWord(source, cursor, keyword)) {
                cursor = nextNonSpace(source, cursor + keyword.length)
                break
            }
        }
        if (cursor >= source.length || !isIdentifierStart(source[cursor])) return null
        val nameStart = cursor
        while (cursor < source.length && isIdentifierPart(source[cursor])) cursor++
        val name = source.substring(nameStart, cursor)
        cursor = nextNonSpace(source, cursor)
        if (cursor >= source.length || source[cursor] != '=') return null
        cursor = nextNonSpace(source, cursor + 1)
        if (startsWithWord(source, cursor, "async")) cursor = nextNonSpace(source, cursor + "async".length)
        return parseArrowDefinition(source, cursor, name, nameStart)
    }

    /**
     * Finds the URL helper: the declaration whose body writes the `alr=yes`
     * marker that the player uses to flag an already-rewritten URL.
     */
    private fun throttlingHelper(source: String): Definition? {
        var best: Definition? = null
        for (position in alrMarkerPositions(source)) {
            val receiver = alrReceiver(source, position) ?: continue
            val candidate = enclosingDefinition(source, position) ?: continue
            if (!isUrlHelper(candidate, receiver)) continue
            if (best == null || candidate.bodyStart > best.bodyStart) best = candidate
        }
        return best
    }

    /**
     * A URL helper builds a URL-like value from its own arguments and returns
     * that same value. Constructors that only mutate `this`, and wrappers that
     * return an unrelated object, are not usable as helpers.
     */
    private fun isUrlHelper(definition: Definition, receiver: String): Boolean {
        if (definition.body.length > 8_000) return false
        if (definition.body.contains("this.")) return false
        val returned = Regex("""\breturn\s+""" + Regex.escape(receiver) + """\b""")
        return returned.containsMatchIn(definition.body)
    }

    /** Identifier that receives `.set("alr","yes")`. */
    private fun alrReceiver(source: String, alrIndex: Int): String? {
        var cursor = previousNonSpace(source, alrIndex)
        if (cursor < 0) return null
        cursor = previousNonSpace(source, cursor)
        if (cursor < 0 || source[cursor] != '(') return null
        cursor = previousNonSpace(source, cursor)
        val setEnd = cursor + 1
        var setStart = setEnd
        while (setStart > 0 && isIdentifierPart(source[setStart - 1])) setStart--
        cursor = previousNonSpace(source, setStart)
        if (cursor < 0 || source[cursor] != '.') return null
        cursor = previousNonSpace(source, cursor)
        if (cursor < 0 || !isIdentifierPart(source[cursor])) return null
        val receiverEnd = cursor + 1
        var receiverStart = receiverEnd
        while (receiverStart > 0 && isIdentifierPart(source[receiverStart - 1])) receiverStart--
        return source.substring(receiverStart, receiverEnd)
    }

    private fun alrMarkerPositions(source: String): List<Int> {
        val positions = mutableListOf<Int>()
        var index = source.indexOf("alr")
        while (index >= 0) {
            if (isAlrMarker(source, index)) positions += index
            index = source.indexOf("alr", index + "alr".length)
        }
        return positions
    }

    private fun isAlrMarker(source: String, index: Int): Boolean {
        val quoteBefore = previousNonSpace(source, index)
        val quoteAfter = nextNonSpace(source, index + "alr".length)
        if (quoteBefore < 0 || quoteAfter >= source.length) return false
        if (!isQuote(source[quoteBefore]) || !isQuote(source[quoteAfter])) return false

        var cursor = previousNonSpace(source, quoteBefore)
        if (cursor < 0 || source[cursor] != '(') return false
        cursor = previousNonSpace(source, cursor)
        if (cursor < 0 || !isIdentifierPart(source[cursor])) return false
        val setNameEnd = cursor + 1
        var setNameStart = setNameEnd
        while (setNameStart > 0 && isIdentifierPart(source[setNameStart - 1])) setNameStart--
        if (source.substring(setNameStart, setNameEnd) != "set") return false

        cursor = nextNonSpace(source, quoteAfter + 1)
        if (cursor >= source.length || source[cursor] != ',') return false
        cursor = nextNonSpace(source, cursor + 1)
        if (cursor >= source.length || !isQuote(source[cursor])) return false
        cursor = nextNonSpace(source, cursor + 1)
        return source.startsWith("yes", cursor)
    }

    // ---------------------------------------------------------------------
    // Dependencies referenced by the resolved helper
    // ---------------------------------------------------------------------

    private fun dependenciesFor(source: String, definition: Definition): String {
        val dependencies = mutableListOf<String>()
        dependencies += signatureTableStatements(source)
        dependencies += helperObjectStatements(source, definition)
        return dependencies.distinct().joinToString("\n")
    }

    /** Global character table: `var NAME=[...].split(";")`. */
    private fun signatureTableStatements(source: String): List<String> {
        val statements = mutableListOf<String>()
        val marker = ".split("
        var index = source.indexOf(marker)
        while (index >= 0) {
            val argumentStart = nextNonSpace(source, index + marker.length)
            val argument = stringArgumentAt(source, argumentStart)
            if (argument != null && (argument.contains(';') || argument.contains('{'))) {
                var end = skipStringLiteral(source, argumentStart)
                var cursor = nextNonSpace(source, end)
                if (cursor < source.length && source[cursor] == ')') {
                    cursor = nextNonSpace(source, cursor + 1)
                    end = if (cursor < source.length && source[cursor] == ';') cursor + 1 else cursor
                    val statement = source.substring(statementStart(source, index), end).trim()
                    if (startsWithDeclaration(statement)) statements += statement
                }
            }
            index = source.indexOf(marker, index + marker.length)
        }
        return statements
    }

    private fun stringArgumentAt(source: String, quoteIndex: Int): String? {
        if (quoteIndex >= source.length || !isQuote(source[quoteIndex])) return null
        val end = skipStringLiteral(source, quoteIndex)
        if (end <= quoteIndex + 1 || end > source.length) return null
        return source.substring(quoteIndex + 1, end - 1)
    }

    private fun helperObjectStatements(source: String, definition: Definition): List<String> {
        val locals = definition.parameters
            .split(',')
            .map { it.trim().substringBefore('=').trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        return subscriptedIdentifiers(definition.body)
            .filter { it !in locals }
            .mapNotNull { objectStatement(source, it) }
    }

    private fun subscriptedIdentifiers(body: String): List<String> {
        val names = mutableListOf<String>()
        var index = 0
        while (index < body.length) {
            if (isIdentifierStart(body[index])) {
                val start = index
                while (index < body.length && isIdentifierPart(body[index])) index++
                val name = body.substring(start, index)
                var cursor = index
                while (cursor < body.length && body[cursor].isWhitespace()) cursor++
                if (cursor < body.length && body[cursor] == '[') names += name
            } else {
                index++
            }
        }
        return names.distinct()
    }

    private fun objectStatement(source: String, name: String): String? {
        var index = source.indexOf(name)
        while (index >= 0) {
            if (isWordAt(source, index, name)) {
                var cursor = nextNonSpace(source, index + name.length)
                if (cursor < source.length && source[cursor] == '=') {
                    cursor = nextNonSpace(source, cursor + 1)
                    if (cursor < source.length && source[cursor] == '{') {
                        val close = scanBalanced(source, cursor, '{', '}', regexLiterals = true)
                            ?: return null
                        return statementFor(source, index, close)
                    }
                }
            }
            index = source.indexOf(name, index + name.length)
        }
        return null
    }

    private fun statementFor(source: String, index: Int, knownEnd: Int = -1): String? {
        val start = statementStart(source, index)
        val end = if (knownEnd >= 0) knownEnd + 1 else {
            var cursor = index
            while (cursor < source.length && source[cursor] != ';' && source[cursor] != '\n') cursor++
            cursor
        }
        var statementEnd = end
        if (knownEnd < 0) {
            if (statementEnd < source.length && source[statementEnd] == ';') statementEnd++
        } else {
            val after = nextNonSpace(source, statementEnd)
            if (after < source.length && source[after] == ';') statementEnd = after + 1
        }
        if (start >= statementEnd) return null
        return source.substring(start, statementEnd).trim()
    }

    private fun startsWithDeclaration(statement: String): Boolean {
        val trimmed = statement.trimStart()
        return trimmed.startsWith("var ") ||
            trimmed.startsWith("let ") ||
            trimmed.startsWith("const ")
    }

    /**
     * Start of the statement that contains [index]. The forward pass ignores
     * separators that live inside strings, comments or regex literals, so a
     * `;` inside a character table does not split the statement.
     */
    private fun statementStart(source: String, index: Int): Int {
        var boundary = 0
        var quote: Char? = null
        var escaped = false
        var lineComment = false
        var blockComment = false
        var cursor = 0
        while (cursor < index) {
            val current = source[cursor]
            val next = source.getOrNull(cursor + 1)
            when {
                lineComment -> if (current == '\n') lineComment = false
                blockComment -> if (current == '*' && next == '/') {
                    blockComment = false
                    cursor++
                }
                quote != null -> when {
                    escaped -> escaped = false
                    current == '\\' -> escaped = true
                    current == quote -> quote = null
                }
                current == '/' && next == '/' -> {
                    lineComment = true
                    cursor++
                }
                current == '/' && next == '*' -> {
                    blockComment = true
                    cursor++
                }
                current == '/' && isRegexLiteralStart(source, cursor) -> {
                    cursor = skipRegexLiteral(source, cursor) - 1
                }
                current == '"' || current == '\'' || current.code == 96 -> quote = current
                current == ';' || current == '{' || current == '}' -> boundary = cursor + 1
            }
            cursor++
        }
        return boundary
    }

    // ---------------------------------------------------------------------
    // JavaScript scanning primitives
    // ---------------------------------------------------------------------

    /**
     * Finds a balanced block while ignoring braces inside strings, comments and
     * regular-expression literals. This is a small structural scanner, not a
     * JavaScript interpreter.
     */
    private fun scanBalanced(
        source: String,
        openingIndex: Int,
        open: Char,
        close: Char,
        regexLiterals: Boolean
    ): Int? {
        if (openingIndex !in source.indices || source[openingIndex] != open) return null
        var depth = 0
        var quote: Char? = null
        var escaped = false
        var lineComment = false
        var blockComment = false
        var index = openingIndex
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
                    regexLiterals && current == '/' && isRegexLiteralStart(source, index) -> {
                        index = skipRegexLiteral(source, index)
                        continue
                    }
                    current == '"' || current == '\'' || current.code == 96 -> quote = current
                    current == open -> depth++
                    current == close -> {
                        depth--
                        if (depth == 0) return index
                    }
                }
            }
            index++
        }
        return null
    }

    /**
     * Distinguishes a regular-expression literal from division by inspecting the
     * preceding token, so braces inside a regex cannot end a body scan early.
     */
    private fun isRegexLiteralStart(source: String, slashIndex: Int): Boolean {
        var previous = slashIndex - 1
        while (previous >= 0 && source[previous].isWhitespace()) previous--
        if (previous < 0) return true
        val char = source[previous]
        if (char in "([{=,:;!?&|+-*%^~<>") return true
        if (isIdentifierPart(char)) {
            var start = previous
            while (start > 0 && isIdentifierPart(source[start - 1])) start--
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

    private fun skipStringLiteral(source: String, quoteIndex: Int): Int {
        val quote = source[quoteIndex]
        var index = quoteIndex + 1
        var escaped = false
        while (index < source.length) {
            val char = source[index]
            if (escaped) {
                escaped = false
            } else if (char == '\\') {
                escaped = true
            } else if (char == quote) {
                return index + 1
            }
            index++
        }
        return index
    }

    private fun normalizeSlashes(value: String): String = value
        .replace("\\/", "/")
        .replace("\\u002F", "/")
        .replace("\\u002f", "/")

    private fun isIdentifierStart(char: Char): Boolean =
        char.isLetter() || char == '_' || char == '$'

    private fun isIdentifierPart(char: Char): Boolean =
        char.isLetterOrDigit() || char == '_' || char == '$'

    private fun isIdentifierBoundary(source: String, index: Int): Boolean =
        index >= source.length || !isIdentifierPart(source[index])

    private fun isQuote(char: Char): Boolean = char == '"' || char == '\''

    private fun isWordAt(source: String, index: Int, word: String): Boolean {
        if (index + word.length > source.length) return false
        if (!source.startsWith(word, index)) return false
        if (index > 0 && isIdentifierPart(source[index - 1])) return false
        return isIdentifierBoundary(source, index + word.length)
    }

    private fun startsWithWord(source: String, index: Int, word: String): Boolean =
        isWordAt(source, index, word)

    private fun previousNonSpace(source: String, from: Int): Int {
        var index = from - 1
        while (index >= 0 && source[index].isWhitespace()) index--
        return index
    }

    private fun nextNonSpace(source: String, from: Int): Int {
        var index = from
        while (index < source.length && source[index].isWhitespace()) index++
        return index
    }

    /**
     * Name of the assignment that owns a function expression, e.g. the `name`
     * in `var name = async function(...)`. Also returns where that name starts.
     */
    private fun assignedNameBefore(source: String, keywordIndex: Int): Pair<String, Int>? {
        var index = previousNonSpace(source, keywordIndex)
        if (index < 0) return null
        if (isIdentifierPart(source[index])) {
            val end = index + 1
            var start = index
            while (start > 0 && isIdentifierPart(source[start - 1])) start--
            if (source.substring(start, end) == "async") {
                index = previousNonSpace(source, start)
            }
        }
        if (index < 0 || source[index] != '=') return null
        val nameEnd = previousNonSpace(source, index) + 1
        var nameStart = nameEnd
        while (nameStart > 0 && isIdentifierPart(source[nameStart - 1])) nameStart--
        if (nameStart >= nameEnd) return null
        val name = source.substring(nameStart, nameEnd)
        if (!isIdentifierStart(name.first())) return null
        return name to nameStart
    }
}
