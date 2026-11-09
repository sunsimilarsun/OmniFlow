package dev.omniflow.omniflow

import java.net.URI
import java.util.Collections
import java.util.Locale

/**
 * B2.1 deliberately strict ABP subset:
 *   ||ads.example^, ||ads.example/banner*, @@||cdn.example^
 *   $third-party / $~third-party / $domain=example.org|~excluded.org
 *   example.org##.ad-card, example.org#@#.ad-card, ##.sponsored
 *
 * Unknown modifiers, regex rules, scriptlets and redirect/CSP rules are
 * *skipped*, never approximated. This parser has no Android dependencies
 * so its matching semantics can be tested on a regular JVM.
 */
internal object BrowserAbpRules {
    const val MAX_SUBSCRIPTIONS = 5
    const val MAX_BYTES = 32 * 1024 * 1024
    const val MAX_LINES = 600_000
    const val MAX_RULES = 200_000
    const val MAX_COSMETIC = 50_000
    const val MAX_CSS_PER_PAGE = 300
    private const val MAX_RULE_LENGTH = 512

    enum class Decision { ALLOW, BLOCK, NONE }

    data class NetworkRule(
        val host: String,
        val path: String?,
        val exception: Boolean,
        val thirdParty: Boolean?,
        val includes: Set<String>,
        val excludes: Set<String>
    )

    data class CosmeticRule(
        val selector: String,
        val exception: Boolean,
        val includes: Set<String>,
        val excludes: Set<String>
    )

    data class Compiled(
        val network: Map<String, List<NetworkRule>>,
        val cosmetics: List<CosmeticRule>,
        val supported: Int,
        val skipped: Int,
        val totalLines: Int
    ) {
        fun decide(pageUrl: String?, requestUrl: String?, mainFrame: Boolean): Decision {
            if (mainFrame || network.isEmpty()) return Decision.NONE
            val page = parseUrl(pageUrl) ?: return Decision.NONE
            val request = parseUrl(requestUrl) ?: return Decision.NONE
            return decideParsed(page, request, !sameSite(page.first, request.first))
        }

        internal fun decideParsed(page: Pair<String, String>, request: Pair<String, String>, thirdParty: Boolean): Decision {
            if (network.isEmpty()) return Decision.NONE
            var block = false
            var domain = request.first
            while (true) {
                for (rule in network[domain].orEmpty()) {
                    if (!matchesSite(page.first, rule.includes, rule.excludes)) continue
                    if (rule.thirdParty != null && rule.thirdParty != thirdParty) continue
                    if (rule.path != null && !pathMatches(rule.path, request.second)) continue
                    if (rule.exception) return Decision.ALLOW
                    block = true
                }
                val dot = domain.indexOf('.')
                if (dot < 0) break
                domain = domain.substring(dot + 1)
            }
            return if (block) Decision.BLOCK else Decision.NONE
        }

        private val networkCount: Int = network.values.sumOf { it.size }

        // Compiled on the worker, then immutable for all WebView threads.
        // Site-specific cosmetics are indexed by host rather than scanning
        // tens of thousands of irrelevant rules for every page.
        private val globalCosmetics: List<CosmeticRule> =
            cosmetics.filter { it.includes.isEmpty() }
        private val domainCosmetics: Map<String, List<CosmeticRule>> =
            buildMap<String, MutableList<CosmeticRule>> {
                for (rule in cosmetics) {
                    for (site in rule.includes) {
                        getOrPut(site) { ArrayList() }.add(rule)
                    }
                }
            }

        fun supportedNetworkCount(): Int = networkCount
        fun supportedCosmeticCount(): Int = cosmetics.size

        private fun candidates(host: String): Sequence<CosmeticRule> = sequence {
            yieldAll(globalCosmetics)
            var suffix = host
            while (true) {
                yieldAll(domainCosmetics[suffix].orEmpty())
                val dot = suffix.indexOf('.')
                if (dot < 0) break
                suffix = suffix.substring(dot + 1)
            }
        }

        fun cosmeticExceptions(pageUrl: String?): Set<String> {
            val host = parseUrl(pageUrl)?.first ?: return emptySet()
            return cosmeticExceptionsForHost(host)
        }

        internal fun cosmeticExceptionsForHost(host: String): Set<String> {
            val exceptions = HashSet<String>()
            for (rule in candidates(host)) {
                if (rule.exception && matchesSite(host, rule.includes, rule.excludes)) {
                    exceptions.add(rule.selector)
                }
            }
            return exceptions
        }

        fun selectors(pageUrl: String?): List<String> {
            val host = parseUrl(pageUrl)?.first ?: return emptyList()
            return selectorsForHost(host, cosmeticExceptionsForHost(host))
        }

        internal fun selectorsForHost(host: String, exceptions: Set<String>): List<String> {
            val output = LinkedHashSet<String>()
            for (rule in candidates(host)) {
                if (!rule.exception && rule.selector !in exceptions &&
                    matchesSite(host, rule.includes, rule.excludes)) {
                    output.add(rule.selector)
                    if (output.size >= MAX_CSS_PER_PAGE) break
                }
            }
            return output.toList()
        }
    }

    /**
     * Immutable effective subscription set. Parsed request inputs are reused
     * across lists; cosmetic results have a small host-only LRU because supported
     * cosmetic rules depend only on the page host. Replacing rules replaces the
     * cache, while metadata-only refreshes preserve this snapshot's identity.
     */
    internal class Snapshot(compiled: List<Compiled>) {
        private val rules = compiled.toList()
        private val selectorsByHost = object : LinkedHashMap<String, List<String>>(16, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>): Boolean = size > 16
        }

        fun withRules(next: List<Compiled>): Snapshot =
            if (next.size == rules.size && next.indices.all { next[it] === rules[it] }) this else Snapshot(next)

        fun decide(pageUrl: String?, requestUrl: String?, mainFrame: Boolean): Decision {
            if (mainFrame || rules.isEmpty()) return Decision.NONE
            val page = parseUrl(pageUrl) ?: return Decision.NONE
            val request = parseUrl(requestUrl) ?: return Decision.NONE
            val thirdParty = !sameSite(page.first, request.first)
            var blocked = false
            for (list in rules) {
                when (list.decideParsed(page, request, thirdParty)) {
                    Decision.ALLOW -> return Decision.ALLOW
                    Decision.BLOCK -> blocked = true
                    Decision.NONE -> Unit
                }
            }
            return if (blocked) Decision.BLOCK else Decision.NONE
        }

        @Synchronized fun selectors(pageUrl: String?): List<String> {
            if (rules.isEmpty()) return emptyList()
            val host = parseUrl(pageUrl)?.first ?: return emptyList()
            selectorsByHost[host]?.let { return it }
            val exceptions = HashSet<String>()
            for (list in rules) exceptions.addAll(list.cosmeticExceptionsForHost(host))
            val selected = LinkedHashSet<String>()
            for (list in rules) {
                // Apply ALL subscriptions' exceptions before any 300-entry cap.
                for (selector in list.selectorsForHost(host, exceptions)) {
                    selected.add(selector)
                    if (selected.size >= MAX_CSS_PER_PAGE) break
                }
                if (selected.size >= MAX_CSS_PER_PAGE) break
            }
            val result = Collections.unmodifiableList(ArrayList(selected))
            selectorsByHost[host] = result
            return result
        }
    }

    data class ParseResult(val compiled: Compiled, val fatalError: String? = null)

    fun compile(text: String): ParseResult {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
            return ParseResult(empty(), "订阅文件超过 32 MiB 上限")
        }
        val index = HashMap<String, MutableList<NetworkRule>>()
        val css = ArrayList<CosmeticRule>()
        var supported = 0
        var networkCount = 0
        var skipped = 0
        var lines = 0

        for (raw in text.lineSequence()) {
            lines++
            if (lines > MAX_LINES) return ParseResult(empty(), "订阅超过 60 万行上限")
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty() || line.startsWith('!') || line.startsWith('[')) continue
            if (line.length > MAX_RULE_LENGTH) { skipped++; continue }
            if (supported >= MAX_RULES + MAX_COSMETIC) {
                return ParseResult(empty(), "订阅可用规则超过安全预算")
            }
            val cosmetic = when {
                "#@#" in line -> parseCosmetic(line, "#@#", true)
                "##" in line -> parseCosmetic(line, "##", false)
                else -> null
            }
            if ("#@#" in line || "##" in line) {
                if (cosmetic != null) {
                    if (css.size >= MAX_COSMETIC) {
                        return ParseResult(empty(), "订阅元素规则超过 5 万条预算")
                    }
                    css.add(cosmetic)
                    supported++
                } else skipped++
                continue
            }
            val network = parseNetwork(line)
            if (network == null) {
                skipped++
            } else {
                if (networkCount >= MAX_RULES) {
                    return ParseResult(empty(), "订阅网络规则超过 20 万条预算")
                }
                index.getOrPut(network.host) { ArrayList() }.add(network)
                networkCount++
                supported++
            }
        }
        return ParseResult(
            Compiled(index.mapValues { it.value.toList() }, css.toList(),
                supported, skipped, lines)
        )
    }

    fun empty(): Compiled = Compiled(emptyMap(), emptyList(), 0, 0, 0)

    private fun parseNetwork(source: String): NetworkRule? {
        var line = source
        val exception = line.startsWith("@@")
        if (exception) line = line.substring(2)
        if (!line.startsWith("||")) return null
        line = line.substring(2)
        val index = line.indexOf('$')
        val target = if (index < 0) line else line.substring(0, index)
        val options = if (index < 0) "" else line.substring(index + 1)
        // Malformed empty modifiers must never turn a conditional rule into
        // an unconditional blocking rule.
        if (index >= 0 && options.isBlank()) return null
        val split = target.indexOfFirst { it == '^' || it == '/' || it == '*' || it == '?' }
        val rawHost = if (split < 0) target else target.substring(0, split)
        val host = normalizeHost(rawHost) ?: return null
        // Ports, IP-literals, wildcard hosts and token-separated URL patterns
        // are deferred; never interpret them as a wider host match.
        if (rawHost.lowercase(Locale.ROOT) != host) return null

        val remaining = if (split < 0) "" else target.substring(split)
        val path = when {
            remaining.isEmpty() || remaining == "^" -> null
            remaining.startsWith("/") && remaining.length in 2..256 &&
                remaining.all { it.isLetterOrDigit() ||
                    it in "/._~:%?=&+-*@,;!()" } -> remaining
            else -> return null
        }
        var thirdParty: Boolean? = null
        var includes = emptySet<String>()
        var excludes = emptySet<String>()
        if (options.isNotBlank()) {
            for (rawOption in options.split(',')) {
                val option = rawOption.trim().lowercase(Locale.ROOT)
                when {
                    option == "third-party" -> {
                        if (thirdParty == false) return null
                        thirdParty = true
                    }
                    option == "~third-party" -> {
                        if (thirdParty == true) return null
                        thirdParty = false
                    }
                    option.startsWith("domain=") -> {
                        if (includes.isNotEmpty() || excludes.isNotEmpty()) return null
                        val scope = option.substringAfter('=')
                        if (scope.isBlank()) return null
                        val domains = parseDomains(scope, delimiter = '|') ?: return null
                        includes = domains.first
                        excludes = domains.second
                    }
                    // The WebView interception callback does not reliably give
                    // request resource type. Unknown options MUST be skipped.
                    else -> return null
                }
            }
        }
        return NetworkRule(host, path, exception, thirdParty, includes, excludes)
    }

    private fun parseCosmetic(
        source: String, delimiter: String, exception: Boolean
    ): CosmeticRule? {
        val p = source.indexOf(delimiter)
        if (p < 0 || p != source.lastIndexOf(delimiter)) return null
        val domains = parseDomains(source.substring(0, p), delimiter = ',')
            ?: return null
        val selector = source.substring(p + delimiter.length).trim()
        if (!safeCssSelector(selector)) return null
        return CosmeticRule(selector, exception, domains.first, domains.second)
    }

    private fun safeCssSelector(source: String): Boolean {
        if (source.isEmpty() || source.length > 160 ||
            source.contains(',') || source.contains(':') || source.contains('[') ||
            source.contains('*') || source.contains('(') || source.contains('\\') ||
            source.contains('"') || source.contains('\'') || source.contains('@')) return false
        // Simple id/class and their descendants only. No selectors that can
        // hide blanket site structure or execute extended ABP scriptlets.
        val token = Regex("^(?:[a-zA-Z][a-zA-Z0-9_-]*)?(?:[.#][a-zA-Z_][a-zA-Z0-9_-]*)+$")
        return source.split(Regex("\\s+|\\s*>\\s*")).let {
            it.isNotEmpty() && it.size <= 4 && it.all(token::matches)
        }
    }

    private fun parseDomains(
        value: String, delimiter: Char
    ): Pair<Set<String>, Set<String>>? {
        if (value.isBlank()) return emptySet<String>() to emptySet()
        val allow = LinkedHashSet<String>()
        val deny = LinkedHashSet<String>()
        val items = value.split(delimiter)
        if (items.size > 20) return null
        for (raw in items) {
            val negative = raw.startsWith('~')
            val host = normalizeHost(raw.removePrefix("~")) ?: return null
            if (negative) deny.add(host) else allow.add(host)
        }
        return allow to deny
    }

    fun normalizeHost(raw: String): String? {
        if (raw.length !in 3..253) return null
        val host = raw.trimEnd('.').lowercase(Locale.ROOT)
        if (host.length < 3 || !host.contains('.') ||
            host.any { it !in 'a'..'z' && it !in '0'..'9' && it != '.' && it != '-' }) {
            return null
        }
        if (host.split('.').any { it.isEmpty() || it.length > 63 ||
            it.startsWith('-') || it.endsWith('-') }) return null
        return host
    }

    private fun parseUrl(url: String?): Pair<String, String>? {
        if (url.isNullOrBlank()) return null
        return try {
            val uri = URI(url)
            if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) return null
            val host = normalizeHost(uri.host ?: "") ?: return null
            val path = (uri.rawPath ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            host to path
        } catch (_: Exception) {
            null
        }
    }

    private fun matchesSite(
        site: String, includes: Set<String>, excludes: Set<String>
    ): Boolean {
        if (excludes.any { site == it || site.endsWith(".$it") }) return false
        return includes.isEmpty() ||
            includes.any { site == it || site.endsWith(".$it") }
    }

    // Conservative eTLD+1 approximation until a real public-suffix
    // database is introduced. Do not classify unrelated .co.uk/.com.cn
    // domains as first-party just because they share the public suffix.
    private val commonMultiPartSuffixes = setOf(
        "co.uk", "org.uk", "gov.uk", "ac.uk",
        "com.cn", "net.cn", "org.cn", "gov.cn",
        "com.au", "net.au", "org.au",
        "co.jp", "ne.jp", "or.jp",
        "co.kr", "or.kr", "com.hk", "com.tw",
        "com.br", "com.sg", "com.my", "co.in", "com.mx"
    )

    private fun sameSite(a: String, b: String): Boolean {
        if (a == b || a.endsWith(".$b") || b.endsWith(".$a")) return true
        val aa = a.split('.')
        val bb = b.split('.')
        if (aa.size < 2 || bb.size < 2) return false
        val suffix = aa.takeLast(2)
        if (suffix != bb.takeLast(2)) return false
        if (suffix.joinToString(".") in commonMultiPartSuffixes) {
            return aa.size >= 3 && bb.size >= 3 &&
                aa.takeLast(3) == bb.takeLast(3)
        }
        return aa.size >= 2 && bb.size >= 2 && suffix == bb.takeLast(2)
    }

    private fun pathMatches(pattern: String, actual: String): Boolean {
        if ('*' !in pattern) return actual.startsWith(pattern)
        var cursor = 0
        for ((partIndex, fragment) in pattern.split('*').withIndex()) {
            if (fragment.isEmpty()) continue
            val found = actual.indexOf(fragment, cursor)
            if (found < 0 || (partIndex == 0 && found != 0)) return false
            cursor = found + fragment.length
        }
        return true
    }
}
