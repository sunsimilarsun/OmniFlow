package dev.omniflow.omniflow

import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Portable user-owned filter configuration, NOT subscription downloads,
 * compiled provider rules, WebView cache or an additional filtering engine.
 * Existing BrowserSubscriptionManager remains the sole B08/B2.1 runtime owner.
 */
internal object BrowserOpenDataFilters {
    const val SUBSCRIPTIONS = "Browser/filters/subscriptions.json"
    const val SITE_EXCEPTIONS = "Browser/filters/site-exceptions.json"
    const val USER_RULES = "Browser/filters/user-rules.txt"
    private const val MAX_CONFIG_BYTES = 64 * 1024
    private const val MAX_USER_RULE_BYTES = 512 * 1024
    private val uuid = Regex(
        """[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"""
    )
    private val safeHostname = Regex("""[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?""")

    data class Subscription(
        val id: String,
        val title: String,
        val url: String?,
        val enabled: Boolean
    )
    data class Config(
        val subscriptions: List<Subscription>,
        val filteringDisabledHosts: Set<String>,
        val scriptsDisabledHosts: Set<String>
    )
    data class Inspection(
        val config: Config?,
        val errors: List<String>,
        val sourceSha256: String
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

    private fun safeHost(host: String): Boolean =
        host.length <= 253 && host == host.lowercase(Locale.ROOT) &&
            safeHostname.matches(host) && !host.contains("..") &&
            host.split('.').all { it.isNotBlank() && !it.startsWith('-') &&
                !it.endsWith('-') }

    private fun safeSubscriptionUrl(url: String): Boolean {
        if (url.length > 2048 || url.any { it.isWhitespace() || it.isISOControl() })
            return false
        val uri = try { URI(url) } catch (_: Exception) { return false }
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host != null && safeHost(uri.host.lowercase(Locale.ROOT)) &&
            uri.rawUserInfo == null && uri.port in setOf(-1, 443) &&
            uri.rawQuery == null && uri.rawFragment == null
    }

    private fun validate(config: Config): List<String> = buildList {
        if (config.subscriptions.size > BrowserAbpRules.MAX_SUBSCRIPTIONS)
            add("TOO_MANY_SUBSCRIPTIONS")
        if (config.subscriptions.map { it.id }.distinct().size != config.subscriptions.size)
            add("DUPLICATE_SUBSCRIPTION_ID")
        config.subscriptions.forEach { item ->
            if (!uuid.matches(item.id) || item.title.isBlank() ||
                item.title.length > 100 || item.title.any { char -> char.isISOControl() })
                add("INVALID_SUBSCRIPTION")
            if (item.url != null && !safeSubscriptionUrl(item.url))
                add("UNSAFE_SUBSCRIPTION_URL")
        }
        if (config.filteringDisabledHosts.size > 200 ||
            config.filteringDisabledHosts.any { !safeHost(it) })
            add("INVALID_FILTER_EXCEPTIONS")
        if (config.scriptsDisabledHosts.size > 200 ||
            config.scriptsDisabledHosts.any { !safeHost(it) })
            add("INVALID_SCRIPT_EXCEPTIONS")
    }

    /** One schema, no credentials, source fetch timestamps, cache or enable approvals. */
    fun encode(config: Config): String {
        require(validate(config).isEmpty()) { "UNSAFE_FILTER_CONFIG" }
        val array = JSONArray()
        config.subscriptions.forEach { item ->
            array.put(JSONObject()
                .put("id", item.id)
                .put("title", item.title)
                .put("url", item.url ?: JSONObject.NULL)
                .put("enabled", item.enabled))
        }
        val result = JSONObject()
            .put("schema", 1)
            .put("subscriptions", array)
            .put("filteringDisabledHosts", JSONArray(config.filteringDisabledHosts.sorted()))
            .put("scriptsDisabledHosts", JSONArray(config.scriptsDisabledHosts.sorted()))
            .toString()
        require(result.toByteArray(StandardCharsets.UTF_8).size <= MAX_CONFIG_BYTES) {
            "FILTER_CONFIG_TOO_LARGE"
        }
        return result
    }

    /** Import is staging only; runtime subscription fetch is never triggered. */
    fun preview(text: String): Inspection {
        val hash = BrowserOpenDataBookmarks.sha256(text)
        if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_CONFIG_BYTES)
            return Inspection(null, listOf("CONFIG_TOO_LARGE"), hash)
        return try {
            val root = JSONObject(text)
            val keys = root.keys().asSequence().toSet()
            require(keys == setOf("schema", "subscriptions",
                "filteringDisabledHosts", "scriptsDisabledHosts")) { "UNEXPECTED_CONFIG_FIELDS" }
            require(root.getInt("schema") == 1) { "UNSUPPORTED_SCHEMA" }
            val items = root.getJSONArray("subscriptions")
            require(items.length() <= BrowserAbpRules.MAX_SUBSCRIPTIONS) { "TOO_MANY_SUBSCRIPTIONS" }
            val subscriptions = (0 until items.length()).map { position ->
                val obj = items.getJSONObject(position)
                require(obj.keys().asSequence().toSet() ==
                    setOf("id", "title", "url", "enabled")) { "UNEXPECTED_SUBSCRIPTION_FIELDS" }
                Subscription(obj.getString("id"), obj.getString("title"),
                    if (obj.isNull("url")) null else obj.getString("url"),
                    obj.getBoolean("enabled"))
            }
            fun hosts(name: String): Set<String> {
                val values = root.getJSONArray(name)
                require(values.length() <= 200) { "TOO_MANY_HOSTS" }
                val hosts = (0 until values.length()).map { values.getString(it) }
                require(hosts.distinct().size == hosts.size) { "DUPLICATE_HOSTS" }
                return hosts.toSet()
            }
            val config = Config(subscriptions,
                hosts("filteringDisabledHosts"), hosts("scriptsDisabledHosts"))
            val errors = validate(config)
            Inspection(if (errors.isEmpty()) config else null, errors, hash)
        } catch (error: Exception) {
            Inspection(null, listOf(error.message ?: "INVALID_CONFIG"), hash)
        }
    }

    /** Only local USER rule text, never a provider-downloaded 32 MiB snapshot. */
    fun inspectUserRules(text: String): RulesInspection {
        val hash = BrowserOpenDataBookmarks.sha256(text)
        if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_USER_RULE_BYTES)
            return RulesInspection(hash, null, 0, 0, "USER_RULES_TOO_LARGE")
        val parsed = BrowserAbpRules.compile(text)
        return RulesInspection(
            sourceSha256 = hash,
            safeText = if (parsed.fatalError == null) text else null,
            supportedCount = parsed.compiled.supported,
            skippedCount = parsed.compiled.skipped,
            error = parsed.fatalError
        )
    }

    fun revisionMatches(expectedSha256: String, currentFile: String): Boolean =
        BrowserOpenDataBookmarks.revisionMatches(expectedSha256, currentFile)
}
