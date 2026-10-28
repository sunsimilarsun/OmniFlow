package dev.omniflow.omniflow

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * B1 portable config for the existing BrowserSubscriptionManager.
 * Each legacy local TXT subscription has its OWN ID and content file.
 * Never expose fetched remote filter caches, compilation results or credentials.
 * No SAF or Browser engine writes occur in this adapter.
 */
internal object BrowserOpenDataFilters {
    const val CONFIG = "Browser/filters/config.json"
    const val USER_RULES = "Browser/filters/user-rules.txt" // v1 single-file historical proposal only
    const val LOCAL_DIRECTORY = "Browser/filters/local"
    const val SCHEMA_VERSION = 2
    private const val MAX_CONFIG_BYTES = 64 * 1024
    // B2.1's local TXT importer accepts up to 32 MiB; migration may NOT
    // silently truncate valid historical files. B2 must stream large inputs.
    private const val MAX_LOCAL_BYTES = BrowserAbpRules.MAX_BYTES
    private val uuid = Regex(
        """[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"""
    )
    private val digest = Regex("[a-f0-9]{64}")
    private val safeHostname = Regex("""[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?""")
    private val suspiciousRule = Regex(
        """(?i)(?:authorization\s*:|cookie\s*:|bearer\s+[a-z0-9._~+/=-]{12,}|[?&](?:token|access_token|api_key|signature|secret|password|credential)=|\b(?:api[_-]?key|access[_-]?token|password|client[_-]?secret)\b\s*[:=]\s*["'][^"'\r\n]{6,}["'])"""
    )
    private val secretQueryKey = Regex(
        """(?i)(?:token|access[_-]?token|refresh[_-]?token|auth|authorization|api[_-]?key|key|signature|sig|secret|password|credential|session|sid|expires|x-amz-signature|x-goog-signature)"""
    )

    data class Subscription(
        val id: String,
        val title: String,
        val url: String?,
        val enabled: Boolean,
        /** v2: required for each local TXT subscription, null for remote HTTPS. */
        val localRuleSha256: String? = null
    )
    data class Config(
        val subscriptions: List<Subscription>,
        val filteringDisabledHosts: Set<String>,
        val scriptsDisabledHosts: Set<String>
    )
    data class Inspection(
        val config: Config?,
        val errors: List<String>,
        val sourceSha256: String,
        val decodedVersion: Int = 0,
        val localPaths: List<String> = emptyList(),
        /** Only v1 single-local recovery: old path -> verified v2 destination. */
        val remappedLegacyLocalFiles: Map<String, String> = emptyMap()
    ) {
        val canApply: Boolean get() = config != null && errors.isEmpty()
    }
    data class RulesInspection(
        val sourceSha256: String,
        val safeText: String?,
        val supportedCount: Int,
        val skippedCount: Int,
        val error: String?
    )

    fun localFilePath(id: String): String? =
        if (uuid.matches(id)) "$LOCAL_DIRECTORY/$id.txt" else null

    private fun safeHost(host: String): Boolean =
        host.length <= 253 && host == host.lowercase(Locale.ROOT) &&
            safeHostname.matches(host) && !host.contains("..") &&
            host.split('.').all { it.isNotBlank() && !it.startsWith('-') &&
                !it.endsWith('-') }

    private fun safeSubscriptionUrl(raw: String): Boolean {
        if (raw.length > 2048 || raw.any { it.isWhitespace() || it.isISOControl() } ||
            '\\' in raw) return false
        val uri = try { URI(raw) } catch (_: Exception) { return false }
        val unsafeQuery = uri.rawQuery.orEmpty().split('&', ';').any { pair ->
            val rawKey = pair.substringBefore('=')
            val key = runCatching {
                URLDecoder.decode(rawKey, StandardCharsets.UTF_8.name())
            }.getOrDefault(rawKey)
            secretQueryKey.matches(key)
        }
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host != null && safeHost(uri.host.lowercase(Locale.ROOT)) &&
            uri.rawUserInfo == null && uri.port in setOf(-1, 443) &&
            !unsafeQuery && uri.rawFragment == null
    }

    private fun validate(config: Config, version: Int): List<String> = buildList {
        if (config.subscriptions.size > BrowserAbpRules.MAX_SUBSCRIPTIONS)
            add("TOO_MANY_SUBSCRIPTIONS")
        if (config.subscriptions.map { it.id }.distinct().size != config.subscriptions.size)
            add("DUPLICATE_SUBSCRIPTION_ID")
        val urls = config.subscriptions.mapNotNull { it.url }
        if (urls.distinct().size != urls.size) add("DUPLICATE_SUBSCRIPTION_URL")
        config.subscriptions.forEach { item ->
            if (!uuid.matches(item.id) || item.title.isBlank() ||
                item.title.length > 100)
                add("INVALID_SUBSCRIPTION")
            if (item.url != null) {
                if (!safeSubscriptionUrl(item.url)) add("UNSAFE_SUBSCRIPTION_URL")
                if (item.localRuleSha256 != null) add("REMOTE_MUST_NOT_REFERENCE_LOCAL_RULES")
            } else if (version == SCHEMA_VERSION) {
                if (item.localRuleSha256 == null || !digest.matches(item.localRuleSha256))
                    add("LOCAL_RULE_HASH_REQUIRED")
            } else {
                add("V1_LOCAL_RULE_NOT_RESTORABLE")
            }
        }
        if (config.filteringDisabledHosts.size > 200 ||
            config.filteringDisabledHosts.any { !safeHost(it) })
            add("INVALID_FILTER_EXCEPTIONS")
        if (config.scriptsDisabledHosts.size > 200 ||
            config.scriptsDisabledHosts.any { !safeHost(it) })
            add("INVALID_SCRIPT_EXCEPTIONS")
    }

    /** v2 is canonical; v1 remains accepted ONLY when no local text is missing. */
    fun encode(config: Config): String {
        require(validate(config, SCHEMA_VERSION).isEmpty()) { "UNSAFE_FILTER_CONFIG" }
        val array = JSONArray()
        config.subscriptions.forEach { item ->
            array.put(JSONObject().put("id", item.id).put("title", item.title)
                .put("url", item.url ?: JSONObject.NULL)
                .put("enabled", item.enabled)
                .put("localRuleSha256", item.localRuleSha256 ?: JSONObject.NULL))
        }
        val text = JSONObject()
            .put("schema", SCHEMA_VERSION)
            .put("subscriptions", array)
            .put("filteringDisabledHosts", JSONArray(config.filteringDisabledHosts.sorted()))
            .put("scriptsDisabledHosts", JSONArray(config.scriptsDisabledHosts.sorted()))
            .toString()
        require(text.toByteArray(StandardCharsets.UTF_8).size <= MAX_CONFIG_BYTES) {
            "FILTER_CONFIG_TOO_LARGE"
        }
        return text
    }

    /**
     * JSONObject variants may replace duplicate object keys silently. Inspect
     * object key tokens before parsing; never let duplicate JSON overwrite a
     * security-relevant enabled/URL/hash field. Full JSON syntax is validated
     * separately by JSONObject.
     */
    fun noDuplicateKeys(text: String): Boolean {
        data class Frame(val kind: Char, val keys: MutableSet<String> = HashSet())
        val frames = ArrayList<Frame>()
        var index = 0
        while (index < text.length) {
            when (text[index]) {
                '{', '[' -> {
                    if (frames.size >= 16) return false
                    frames.add(Frame(text[index]))
                }
                '}', ']' -> {
                    if (frames.isEmpty() ||
                        (text[index] == '}' && frames.last().kind != '{') ||
                        (text[index] == ']' && frames.last().kind != '[')) return false
                    frames.removeAt(frames.lastIndex)
                    if (frames.isEmpty() &&
                        text.substring(index + 1).any { !it.isWhitespace() })
                        return false
                }
                '"' -> {
                    val begin = index
                    index++
                    var closed = false
                    while (index < text.length) {
                        if (text[index] == '\\') { index += 2; continue }
                        if (text[index] == '"') { closed = true; break }
                        index++
                    }
                    if (!closed) return false
                    var next = index + 1
                    while (next < text.length && text[next].isWhitespace()) next++
                    if (next < text.length && text[next] == ':' &&
                        frames.lastOrNull()?.kind == '{') {
                        val value = runCatching {
                            JSONTokener(text.substring(begin, index + 1)).nextValue() as String
                        }.getOrNull() ?: return false
                        if (!frames.last().keys.add(value)) return false
                    }
                }
            }
            index++
        }
        return frames.isEmpty()
    }

    /** Read-only parse; local files must also be supplied and hash-checked. */
    fun preview(text: String): Inspection = decode(text, null)

    /** The keys are exact S00 logical paths, not arbitrary file-system paths. */
    fun previewBundle(text: String, localFiles: Map<String, String>): Inspection =
        decode(text, localFiles)

    private fun decode(text: String, localFiles: Map<String, String>?): Inspection {
        val hash = BrowserOpenDataBookmarks.sha256(text)
        if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_CONFIG_BYTES)
            return Inspection(null, listOf("CONFIG_TOO_LARGE"), hash)
        if (!noDuplicateKeys(text))
            return Inspection(null, listOf("DUPLICATE_OR_MALFORMED_JSON"), hash)
        return try {
            val root = JSONObject(text)
            require(root.keys().asSequence().toSet() ==
                setOf("schema", "subscriptions", "filteringDisabledHosts",
                    "scriptsDisabledHosts")) { "UNEXPECTED_CONFIG_FIELDS" }
            val number = root.get("schema")
            require(number is Number && number.toInt() in 1..SCHEMA_VERSION &&
                number.toDouble() == number.toInt().toDouble()) { "UNSUPPORTED_SCHEMA" }
            val version = number.toInt()
            val items = root.getJSONArray("subscriptions")
            require(items.length() <= BrowserAbpRules.MAX_SUBSCRIPTIONS) {
                "TOO_MANY_SUBSCRIPTIONS"
            }
            val subscriptions = (0 until items.length()).map { pos ->
                val obj = items.getJSONObject(pos)
                val keys = setOf("id", "title", "url", "enabled")
                require(obj.keys().asSequence().toSet() ==
                    if (version == 1) keys else keys + "localRuleSha256") {
                    "UNEXPECTED_SUBSCRIPTION_FIELDS"
                }
                require(obj.get("id") is String && obj.get("title") is String &&
                    obj.get("enabled") is Boolean &&
                    (obj.isNull("url") || obj.get("url") is String) &&
                    (version == 1 || obj.isNull("localRuleSha256") ||
                        obj.get("localRuleSha256") is String)) { "INVALID_SUBSCRIPTION_TYPES" }
                Subscription(
                    id = obj.getString("id"), title = obj.getString("title"),
                    url = if (obj.isNull("url")) null else obj.getString("url"),
                    enabled = obj.getBoolean("enabled"),
                    localRuleSha256 = if (version == 1 || obj.isNull("localRuleSha256"))
                        null else obj.getString("localRuleSha256")
                )
            }
            fun hosts(key: String): Set<String> {
                val arr = root.getJSONArray(key)
                require(arr.length() <= 200) { "TOO_MANY_HOSTS" }
                val values = (0 until arr.length()).map { idx ->
                    require(arr.get(idx) is String) { "INVALID_HOST_TYPE" }
                    arr.getString(idx)
                }
                require(values.distinct().size == values.size) { "DUPLICATE_HOSTS" }
                return values.toSet()
            }
            var config = Config(subscriptions, hosts("filteringDisabledHosts"),
                hosts("scriptsDisabledHosts"))
            val errors = validate(config, version).toMutableList()
            var remap = emptyMap<String, String>()
            val locals = config.subscriptions.filter { it.url == null }
            if (version == 1 && locals.size == 1 &&
                localFiles?.keys == setOf(USER_RULES)) {
                val raw = localFiles[USER_RULES]
                val target = localFilePath(locals.single().id)
                val verified = raw?.let(::inspectUserRules)
                if (target != null && verified != null && verified.error == null) {
                    config = config.copy(subscriptions = config.subscriptions.map {
                        if (it.url == null) it.copy(localRuleSha256 = verified.sourceSha256)
                        else it
                    })
                    errors.removeAll { it == "V1_LOCAL_RULE_NOT_RESTORABLE" }
                    errors.addAll(validate(config, SCHEMA_VERSION))
                    remap = mapOf(USER_RULES to target)
                }
            }
            if (version == 1 && locals.size > 1)
                errors.add("V1_MULTI_LOCAL_AMBIGUOUS")
            val expectedPaths = config.subscriptions.filter { it.url == null }
                .mapNotNull { localFilePath(it.id) }
            if (version == SCHEMA_VERSION) {
                if (localFiles == null && expectedPaths.isNotEmpty())
                    errors.add("LOCAL_FILES_NOT_VERIFIED")
                if (localFiles != null) {
                    if (localFiles.keys.toSet() != expectedPaths.toSet())
                        errors.add("LOCAL_FILE_SET_MISMATCH")
                    for (sub in config.subscriptions.filter { it.url == null }) {
                        val path = localFilePath(sub.id) ?: continue
                        val source = localFiles[path]
                        if (source == null) { errors.add("LOCAL_FILE_MISSING"); continue }
                        val verified = inspectUserRules(source)
                        if (verified.error != null || verified.sourceSha256 != sub.localRuleSha256)
                            errors.add("LOCAL_RULE_HASH_OR_CONTENT_CONFLICT")
                    }
                }
            }
            Inspection(config, errors.distinct(), hash, version, expectedPaths, remap)
        } catch (error: Exception) {
            Inspection(null, listOf(error.message ?: "INVALID_CONFIG"), hash)
        }
    }

    /** Local TXT only; downloaded remote subscription caches MUST NOT be copied. */
    fun inspectUserRules(text: String): RulesInspection {
        val hash = BrowserOpenDataBookmarks.sha256(text)
        if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_LOCAL_BYTES)
            return RulesInspection(hash, null, 0, 0, "USER_RULES_TOO_LARGE")
        if (text.contains('\u0000') || suspiciousRule.containsMatchIn(text))
            return RulesInspection(hash, null, 0, 0, "RULES_MAY_CONTAIN_CREDENTIALS")
        val parsed = BrowserAbpRules.compile(text)
        val error = parsed.fatalError ?: if (parsed.compiled.supported == 0)
            "LOCAL_RULES_NO_SUPPORTED_LINES" else null
        return RulesInspection(hash, if (error == null) text else null,
            parsed.compiled.supported, parsed.compiled.skipped, error)
    }

    fun revisionMatches(expectedSha256: String, currentFile: String): Boolean =
        BrowserOpenDataBookmarks.revisionMatches(expectedSha256, currentFile)
}
