package dev.omniflow.omniflow

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * Map-based native contract for S05R's versioned Config/search-rules.json.
 * B10 may adapt verified S00 JSON to maps on a worker. NO SAF, DataStore,
 * Android Context, Activity, dispatch, or alternate rule repository here.
 */
internal enum class RouterOpenError {
    INVALID_FORMAT, UNSUPPORTED_VERSION, INVALID_RULE, SENSITIVE_URL
}
internal class RouterOpenFailure(val errorCode: RouterOpenError) :
    IllegalArgumentException(errorCode.name)

internal data class RouterOpenRule(
    val id: String,
    val name: String,
    val alias: String,
    val urlTemplate: String,
    val mode: String,
    val actionType: String,
    val packageName: String?,
    val targetClass: String?,
    val iconKey: String,
    val enabled: Boolean,
) {
    fun toWire(): Map<String, Any?> = mapOf(
        "id" to id, "name" to name, "alias" to alias,
        "urlTemplate" to urlTemplate, "mode" to mode,
        "actionType" to actionType, "packageName" to packageName,
        "targetClass" to targetClass, "iconKey" to iconKey,
        "enabled" to enabled,
    )

    companion object {
        private val FIELDS = setOf(
            "id", "name", "alias", "urlTemplate", "mode",
            "actionType", "packageName", "targetClass", "iconKey", "enabled"
        )
        private val ALIAS = Regex("[A-Za-z0-9_-]{1,20}")
        private val PACKAGE = Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+""")
        private val CLASS = Regex("""[A-Za-z_.$][A-Za-z0-9_.$]*""")
        private val FORBIDDEN = setOf("file", "javascript", "data", "content", "intent", "shell")
        private val SECRET_KEYS = setOf(
            "token", "access_token", "refresh_token", "id_token",
            "api_key", "apikey", "key", "secret", "client_secret",
            "signature", "sig", "auth", "authorization", "cookie",
            "password", "passwd", "credential", "session_id"
        )
        private fun fail(): Nothing = throw RouterOpenFailure(RouterOpenError.INVALID_RULE)
        internal fun validateIdentity(id: String, name: String, alias: String, iconKey: String) {
            if (id.isBlank() || id.length > 200 || name.isBlank() || name.length > 60 ||
                iconKey.isBlank() || iconKey.length > 32 ||
                (alias.isNotEmpty() && !ALIAS.matches(alias))) fail()
        }
        private val CREDENTIAL_VALUE = Regex(
            """(sk-[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AIza[A-Za-z0-9_-]{30,}|Bearer\s+[A-Za-z0-9._~-]{16,})""",
            RegexOption.IGNORE_CASE
        )
        private fun secretKey(value: String): Boolean {
            val key = value.replace(Regex("([a-z0-9])([A-Z])")) {
                it.groupValues[1] + "_" + it.groupValues[2]
            }.lowercase(Locale.ROOT).replace('-', '_').replace('.', '_')
            return key in SECRET_KEYS || key.startsWith("x_amz_") ||
                key.startsWith("x_goog_") || key.endsWith("_token") ||
                key.endsWith("_secret") || key.endsWith("_signature")
        }
        private fun uriRuleIsSafe(raw: String, mode: String) {
            val uri = try {
                URI.create(raw.replace("{query}", "probe"))
            } catch (_: IllegalArgumentException) {
                fail()
            }
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: fail()
            if (scheme in FORBIDDEN) fail()
            if (uri.userInfo != null) fail()
            if (scheme == "http" || scheme == "https") {
                if (uri.host.isNullOrBlank()) fail()
            }
            if (mode == "internalBrowser" && scheme !in setOf("http", "https")) fail()
            fun decodedKey(part: String): String = try {
                URLDecoder.decode(part.substringBefore('='), "UTF-8")
            } catch (_: IllegalArgumentException) {
                throw RouterOpenFailure(RouterOpenError.SENSITIVE_URL)
            }
            val decodedUrl = try {
                URLDecoder.decode(raw, "UTF-8")
            } catch (_: IllegalArgumentException) {
                fail()
            }
            val queryParts = uri.rawQuery?.split('&') ?: emptyList()
            val fragmentParts = uri.rawFragment?.split('&') ?: emptyList()
            if (CREDENTIAL_VALUE.containsMatchIn(decodedUrl) ||
                (queryParts + fragmentParts).any { secretKey(decodedKey(it)) }) {
                throw RouterOpenFailure(RouterOpenError.SENSITIVE_URL)
            }
        }

        internal fun fixedTargetUri(template: String): URI {
            val uri = URI.create(template.replace("{query}", "probe"))
            val other = URI.create(template.replace("{query}", "second"))
            require(uri.scheme == other.scheme && uri.rawAuthority == other.rawAuthority) {
                "关键词不能改变协议或目标主机"
            }
            return uri
        }

        internal fun validateBrowsable(raw: String) {
            require(raw.indexOf("{query}") == raw.lastIndexOf("{query}")) { "快捷链接只允许一个 {query}" }
            uriRuleIsSafe(raw, "specifiedApp")
            val uri = fixedTargetUri(raw)
            if (uri.scheme.lowercase(Locale.ROOT) in setOf("android-app", "tel", "sms", "smsto",
                    "mms", "mmsto", "mailto", "geo", "market", "callto", "blob")) fail()
        }

        fun parse(raw: Map<*, *>): RouterOpenRule {
            if (raw.keys.any { it !is String || it !in FIELDS }) fail()
            fun string(key: String, fallback: String? = null): String {
                val value = raw[key] ?: fallback ?: fail()
                return value as? String ?: fail()
            }
            fun optional(key: String): String? {
                val value = raw[key]
                return if (value == null) null else value as? String ?: fail()
            }
            val id = string("id")
            val name = string("name")
            val alias = string("alias", "")
            val template = string("urlTemplate", "")
            val mode = string("mode")
            val actionType = string("actionType", "url")
            val packageName = optional("packageName")
            val targetClass = optional("targetClass")
            val iconKey = string("iconKey", "search")
            val enabled = if (!raw.containsKey("enabled")) true
                else raw["enabled"] as? Boolean ?: fail()
            validateIdentity(id, name, alias, iconKey)
            if (mode !in setOf("system", "specifiedApp", "internalBrowser") ||
                actionType !in setOf("url", "activity", "deepLink")) fail()
            if (packageName != null && !PACKAGE.matches(packageName)) fail()
            if (!targetClass.isNullOrEmpty() && (mode != "specifiedApp" ||
                packageName == null || !CLASS.matches(targetClass))) fail()
            if (mode == "specifiedApp" && packageName.isNullOrBlank()) fail()
            if (actionType == "activity") {
                if (mode != "specifiedApp" || targetClass.isNullOrBlank() ||
                    template.isNotBlank()) fail()
            } else {
                if (actionType == "deepLink" && (mode != "specifiedApp" ||
                    template.length > 4096 || ("{query}" in template && targetClass != null))) fail()
                if (template.isBlank()) fail()
                uriRuleIsSafe(template, mode)
            }
            return RouterOpenRule(
                id, name, alias, template, mode, actionType,
                packageName, targetClass, iconKey, enabled,
            )
        }
    }
}

internal data class RouterOpenConfig(
    val rules: List<RouterOpenRule>,
    val searchUi: SearchUiPreferences,
) {
    init {
        if (rules.size !in 1..SearchRuleLimits.COUNT) throw RouterOpenFailure(RouterOpenError.INVALID_RULE)
        val ids = hashSetOf<String>()
        val aliases = hashSetOf<String>()
        for (rule in rules) {
            if (!ids.add(rule.id) ||
                rule.alias.isNotEmpty() &&
                !aliases.add(rule.alias.lowercase(Locale.ROOT))) {
                throw RouterOpenFailure(RouterOpenError.INVALID_RULE)
            }
        }
    }

    fun toWire(): Map<String, Any?> = mapOf(
        "format" to FORMAT, "schemaVersion" to VERSION,
        "rules" to rules.map(RouterOpenRule::toWire),
        "searchUi" to searchUi.toWire(),
    )

    companion object {
        const val FORMAT = "omniflow.router.search-rules"
        const val VERSION = 1
        const val MAX_BYTES = SearchRuleLimits.BYTES
        private val FIELDS = setOf("format", "schemaVersion", "rules", "searchUi")
        private val LEGACY_FIELDS = setOf("schemaVersion", "rules")
        private fun rules(raw: Any?): List<RouterOpenRule> {
            val list = raw as? List<*> ?: throw RouterOpenFailure(RouterOpenError.INVALID_RULE)
            if (list.size !in 1..SearchRuleLimits.COUNT) throw RouterOpenFailure(RouterOpenError.INVALID_RULE)
            return list.map { item ->
                RouterOpenRule.parse(item as? Map<*, *> ?:
                    throw RouterOpenFailure(RouterOpenError.INVALID_RULE))
            }
        }

        /** Existing legacy rules have no display preference; keep current settings. */
        fun fromLegacy(raw: Map<*, *>, current: SearchUiPreferences): RouterOpenConfig {
            if (raw.keys.any { it !in LEGACY_FIELDS } ||
                raw["schemaVersion"] !in listOf(1, 2)) {
                throw RouterOpenFailure(RouterOpenError.UNSUPPORTED_VERSION)
            }
            return RouterOpenConfig(rules(raw["rules"]), current)
        }

        fun parse(raw: Map<*, *>): RouterOpenConfig {
            if (raw.keys.any { it !in FIELDS }) {
                throw RouterOpenFailure(RouterOpenError.INVALID_FORMAT)
            }
            if (raw["format"] != FORMAT || raw["schemaVersion"] != VERSION) {
                throw RouterOpenFailure(RouterOpenError.UNSUPPORTED_VERSION)
            }
            val ui = raw["searchUi"] as? Map<*, *> ?:
                throw RouterOpenFailure(RouterOpenError.INVALID_FORMAT)
            val pref = try {
                SearchUiPreferences.parse(ui)
            } catch (_: IllegalArgumentException) {
                throw RouterOpenFailure(RouterOpenError.INVALID_FORMAT)
            }
            return RouterOpenConfig(rules(raw["rules"]), pref)
        }
    }
}
