package dev.omniflow.omniflow

/**
 * Small, versioned scripts run only inside the already opened WebView.
 * No JavascriptInterface, remote script fetch, hidden form capture,
 * network posting or page text persistence.
 */
internal object BrowserContentScripts {
    /** Optional cosmetic rules; avoid blanket ad/aside/header selectors. */
    val cosmeticCss: String = """
        (function () {
          try {
            if (document.getElementById('omniflow-b2-cosmetic')) return;
            var root = document.head || document.documentElement;
            if (!root) return;
            var style = document.createElement('style');
            style.id = 'omniflow-b2-cosmetic';
            style.textContent = [
              '[data-ad-slot]', '[data-ad-unit]',
              '[id^="google_ads_"]', '[id^="div-gpt-ad-"]',
              '[class~="ad-banner"]', '[class~="advertisement"]',
              '[class~="adsbygoogle"]', '[class~="ad-container"]',
              'iframe[src*="doubleclick.net"]',
              'iframe[src*="googlesyndication.com"]',
              'iframe[src*="amazon-adsystem.com"]'
            ].join(',') + ' { display:none !important; }';
            root.appendChild(style);
          } catch (e) { /* never break the host page */ }
        })();
    """.trimIndent()

    /**
     * User-triggered extraction of visible prose from article, main, or
     * conversation/feed regions. Return JSON text to the native caller.
     * Every rendered character goes to a TextView, never loadDataWithBaseURL.
     */
    val extractReaderText: String = """
        (function () {
          try {
            var candidates = document.querySelectorAll(
              'article,[role="article"],main,[role="main"],' +
              '[role="log"],[role="feed"],.post-content,.entry-content');
            var source = document.body;
            var bestScore = 0;
            for (var i = 0; i < candidates.length && i < 150; i++) {
              var el = candidates[i];
              var length = (el.innerText || el.textContent || '').length;
              var blocks = el.querySelectorAll('p,li,blockquote,pre').length;
              var score = Math.min(length, 200000) + blocks * 30;
              if (score > bestScore) { bestScore = score; source = el; }
            }
            if (!source) return JSON.stringify({error:'页面尚未加载内容'});
            var copy = source.cloneNode(true);
            var noise = copy.querySelectorAll(
              'script,style,noscript,nav,footer,header,form,input,textarea,' +
              'button,iframe,svg,[hidden],[aria-hidden="true"],' +
              '[role="navigation"],[role="complementary"],' +
              '.adsbygoogle,.advertisement,.ad-banner,[data-ad-slot]');
            for (var j = noise.length - 1; j >= 0; j--) noise[j].remove();
            var blocks = copy.querySelectorAll(
              'h1,h2,h3,h4,p,li,blockquote,pre,figcaption,[role="listitem"]');
            var paragraphs = [];
            var total = 0;
            for (var k = 0; k < blocks.length && k < 600; k++) {
              var part = (blocks[k].textContent || '')
                .replace(/[\t\r ]+/g,' ').replace(/\n{3,}/g,'\n\n').trim();
              if (!part || part.length < 2) continue;
              if (paragraphs.length && paragraphs[paragraphs.length - 1] === part) continue;
              if (total + part.length > 100000) break;
              paragraphs.push(part);
              total += part.length;
            }
            var text = paragraphs.join('\n\n');
            if (text.length < 40) {
              text = (copy.textContent || '').replace(/[\t\r ]+/g,' ')
                .replace(/\n{3,}/g,'\n\n').trim().slice(0,100000);
            }
            if (text.length < 40) {
              return JSON.stringify({error:'未找到足够的正文或对话内容'});
            }
            return JSON.stringify({
              title: (document.title || '').slice(0,300),
              text: text
            });
          } catch (error) {
            return JSON.stringify({error:'提取正文失败'});
          }
        })();
    """.trimIndent()
}


/**
 * B08's deliberately narrow userscript format. This is not a Greasemonkey
 * interpreter: no @require, @connect, privileged GM_* APIs or native JS interfaces.
 */
internal object BrowserUserScriptRules {
    const val MAX_SOURCE_BYTES = 64 * 1024
    const val MAX_SCRIPTS = 30
    const val MAX_TOTAL_BYTES = 256 * 1024
    private val grammar = Regex("""^(\*|https|http)://(\*|\*\.[a-zA-Z0-9.-]+|[a-zA-Z0-9.-]+)(/.*)$""", RegexOption.IGNORE_CASE)
    private val special = "\\.[]{}()+-^$|?"
    private val supportedGrants = setOf("GM_addStyle", "GM_info")

    data class Entry(
        val id: String = "",
        val name: String,
        val version: String = "1.0",
        val matches: List<String>,
        val excludes: List<String> = emptyList(),
        val runAt: String = "document-end",
        val source: String,
        val enabled: Boolean = false
    )

    data class Imported(
        val name: String,
        val namespace: String,
        val version: String,
        val description: String,
        val author: String,
        val matches: List<String>,
        val excludes: List<String>,
        val runAt: String,
        val grants: List<String>,
        val noframes: Boolean,
        val compatibilityIssues: List<String>,
        val source: String
    )

    /**
     * Parse only the metadata that OmniFlow can explain to the user. Metadata
     * is descriptive, never a trust identity. Unsupported privileged features
     * are reported explicitly and blocked by upsert/runtime checks.
     */
    fun importSource(source: String): Imported {
        var inHeader = false
        var name = "新脚本"
        var namespace = ""
        var version = "1.0"
        var description = ""
        var author = ""
        var runAt = "document-end"
        var noframes = false
        val matches = mutableListOf<String>()
        val excludes = mutableListOf<String>()
        val grants = mutableListOf<String>()
        val issues = linkedSetOf<String>()
        for (line in source.lineSequence().take(150)) {
            val value = line.trim()
            if (value == "// ==UserScript==") { inHeader = true; continue }
            if (value == "// ==/UserScript==") break
            if (!inHeader) continue
            val meta = Regex("""^//\s*@([\w-]+)(?:\s+(.*))?$""").matchEntire(value) ?: continue
            val key = meta.groupValues[1]
            val argument = meta.groupValues.getOrElse(2) { "" }.trim()
            when (key) {
                "name" -> name = argument.take(80)
                "namespace" -> namespace = argument.take(160)
                "version" -> version = argument.take(32)
                "description" -> description = argument.take(240)
                "author" -> author = argument.take(120)
                "match" -> matches.add(argument)
                "exclude" -> excludes.add(argument)
                "run-at" -> runAt = argument
                "noframes" -> noframes = true
                "grant" -> {
                    val grant = if (argument.equals("none", ignoreCase = true)) "none" else argument
                    grants.add(grant)
                    if (grant != "none" && grant !in supportedGrants) {
                        issues.add("暂不支持 @grant " + argument.take(80))
                    }
                }
                "include" -> issues.add("当前版本不支持 @include，请改用 @match")
                "require" -> issues.add("暂不支持 @require 外部依赖")
                "resource" -> issues.add("暂不支持 @resource 外部资源")
                "connect" -> issues.add("暂不支持 @connect / 跨域 GM 请求")
            }
        }
        if ("none" in grants && grants.any { it != "none" }) {
            issues.add("@grant none 不能与 GM 授权混用")
        }
        return Imported(
            name = name,
            namespace = namespace,
            version = version,
            description = description,
            author = author,
            matches = matches,
            excludes = excludes,
            runAt = runAt,
            grants = grants,
            noframes = noframes,
            compatibilityIssues = issues.toList(),
            source = source
        )
    }

    fun compatibilityIssues(source: String): List<String> = importSource(source).compatibilityIssues

    /** Always reject invalid patterns rather than widening them to all sites. */
    fun validate(entry: Entry): String? {
        if (entry.name.isBlank() || entry.name.length > 80) return "脚本名称必须为 1—80 字"
        if (entry.version.isBlank() || entry.version.length > 32) return "版本必须为 1—32 字"
        if (entry.source.isBlank()) return "请输入 JavaScript 代码"
        if (entry.source.toByteArray(Charsets.UTF_8).size > MAX_SOURCE_BYTES) return "单脚本不得超过 64 KiB"
        if (entry.matches.isEmpty() || entry.matches.size > 20) return "每个脚本须有 1—20 条 @match"
        if (entry.excludes.size > 20) return "@exclude 最多 20 条"
        for (pattern in entry.matches + entry.excludes) {
            if (pattern.length > 250 || compile(pattern) == null) return "不支持的网站匹配规则：" + pattern.take(80)
        }
        if (entry.runAt !in setOf("document-start", "document-end", "document-idle"))
            return "@run-at 仅支持 document-start/end/idle"
        return null
    }

    /**
     * Match patterns are scheme://host/path-glob only. No regex input,
     * credentials, file://, javascript:, port patterns or arbitrary schemes.
     */
    fun compile(pattern: String): Regex? {
        val parts = grammar.matchEntire(pattern.trim()) ?: return null
        val scheme = parts.groupValues[1].lowercase(java.util.Locale.ROOT)
        val host = parts.groupValues[2].lowercase(java.util.Locale.ROOT)
        val path = parts.groupValues[3]
        if (path.length > 200 || path.any { it.isISOControl() } ||
            host.contains("..") || host.endsWith(".") || host.startsWith(".") ||
            host.split('.').any { it.isBlank() || it.startsWith("-") || it.endsWith("-") }) return null
        val proto = if (scheme == "*") "https?" else scheme
        fun escaped(value: String): String = buildString {
            for (character in value) {
                if (character == '*') append(".*")
                else {
                    if (character in special) append('\\')
                    append(character)
                }
            }
        }
        val hostExpression = if (host == "*") "[^/:?#]+"
            else if (host.startsWith("*.")) "(?:[a-z0-9-]+\\.)*" + escaped(host.removePrefix("*."))
            else escaped(host)
        return try {
            Regex("^" + proto + "://" + hostExpression + "(?::[0-9]{1,5})?" +
                escaped(path) + "$", RegexOption.IGNORE_CASE)
        } catch (_: IllegalArgumentException) { null }
    }

    fun hostOf(url: String?): String? = try {
        val uri = java.net.URI(url ?: "")
        if (uri.scheme?.lowercase(java.util.Locale.ROOT) !in setOf("http", "https") ||
            !uri.rawUserInfo.isNullOrEmpty()) null
        else uri.host?.lowercase(java.util.Locale.ROOT)
    } catch (_: Exception) { null }

    fun applies(entry: Entry, url: String?, disabledHosts: Set<String>): Boolean {
        val host = hostOf(url) ?: return false
        if (url?.startsWith("https://", ignoreCase = true) != true) return false
        if (!entry.enabled || host in disabledHosts || compatibilityIssues(entry.source).isNotEmpty()) return false
        val candidate = url ?: return false
        return entry.matches.any { compile(it)?.matches(candidate) == true } &&
            entry.excludes.none { compile(it)?.matches(candidate) == true }
    }

    /** Document-start origins deliberately require exact hosts. */
    fun documentStartOrigins(entry: Entry): Set<String> {
        val result = mutableSetOf<String>()
        for (pattern in entry.matches) {
            val parts = grammar.matchEntire(pattern) ?: continue
            val host = parts.groupValues[2].lowercase(java.util.Locale.ROOT)
            if (host.contains('*')) return emptySet() // wildcard-host fallback
            // Runtime B08 execution is HTTPS-only, including early injection.
            if (parts.groupValues[1].equals("http", ignoreCase = true)) continue
            result.add("https://" + host)
        }
        return result
    }
}


/** Revision logic is pure so the same rules drive persistence and JUnit cases. */

/**
 * Export is a portable .user.js, not a second persisted format. Its metadata
 * must describe the stored effective match/exclude/run-at settings, which may
 * differ from the source header after an in-app edit.
 */
internal object BrowserUserScriptExport {
    private fun oneLine(value: String): String =
        value.replace('\r', ' ').replace('\n', ' ')
            .filterNot { it.isISOControl() }.trim()

    fun fileName(name: String): String {
        val safe = oneLine(name).replace(Regex("""[^a-zA-Z0-9_\u4e00-\u9fff.-]"""), "_")
            .trim('.', '_').take(64).ifBlank { "userscript" }
        return safe + ".user.js"
    }

    fun source(entry: BrowserUserScriptRules.Entry): String {
        // A legacy script with unsupported features may still be exported
        // byte-for-byte for backup, but is not reclassified as compatible.
        if (BrowserUserScriptRules.compatibilityIssues(entry.source).isNotEmpty())
            return entry.source

        val metadata = BrowserUserScriptRules.importSource(entry.source)
        val lines = entry.source.replace("\r\n", "\n").replace('\r', '\n').lines()
        val start = lines.indexOfFirst { it.trim() == "// ==UserScript==" }
        val end = if (start >= 0) {
            (start + 1 until minOf(lines.size, 150)).firstOrNull {
                lines[it].trim() == "// ==/UserScript=="
            } ?: -1
        } else -1
        val stripHeader = start in 0..19 && end > start && lines.take(start).all { it.isBlank() }
        val body = if (stripHeader)
            lines.drop(end + 1).joinToString("\n").trimStart('\n')
        else entry.source

        val header = buildList {
            add("// ==UserScript==")
            add("// @name " + oneLine(entry.name))
            if (metadata.namespace.isNotBlank()) add("// @namespace " + oneLine(metadata.namespace))
            add("// @version " + oneLine(entry.version))
            if (metadata.author.isNotBlank()) add("// @author " + oneLine(metadata.author))
            if (metadata.description.isNotBlank()) add("// @description " + oneLine(metadata.description))
            entry.matches.forEach { add("// @match " + it) }
            entry.excludes.forEach { add("// @exclude " + it) }
            add("// @run-at " + entry.runAt)
            if (metadata.noframes) add("// @noframes")
            // Keep explicitly permitted grants: exporting as @grant none would
            // silently remove GM functionality from an otherwise valid script.
            val grants = metadata.grants.distinct().filter { it != "none" }
            if (grants.isEmpty()) add("// @grant none")
            else grants.forEach { add("// @grant " + it) }
            add("// ==/UserScript==")
        }.joinToString("\n")
        return header + "\n" + body
    }
}

internal object BrowserUserScriptRevisionPolicy {
    fun sameContent(a: BrowserUserScriptRules.Entry, b: BrowserUserScriptRules.Entry): Boolean =
        a.name == b.name && a.version == b.version &&
            a.matches == b.matches && a.excludes == b.excludes &&
            a.runAt == b.runAt && a.source == b.source

    fun isRecoverable(entry: BrowserUserScriptRules.Entry): Boolean =
        BrowserUserScriptRules.validate(entry) == null &&
            BrowserUserScriptRules.compatibilityIssues(entry.source).isEmpty()

    /** Never let an unsupported legacy script replace the last usable backup. */
    fun beforeEdit(
        existing: BrowserUserScriptRules.Entry,
        previous: BrowserUserScriptRules.Entry?,
        replacement: BrowserUserScriptRules.Entry
    ): BrowserUserScriptRules.Entry? {
        if (sameContent(existing, replacement)) return previous
        return if (isRecoverable(existing)) existing.copy(enabled = false) else previous
    }

    fun restore(
        current: BrowserUserScriptRules.Entry,
        previous: BrowserUserScriptRules.Entry
    ): BrowserUserScriptRules.Entry =
        previous.copy(id = current.id, enabled = current.enabled)
}

internal object BrowserUserScriptRemotePolicy {
    const val MAX_REDIRECTS = 3
    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 10_000

    private val allowedMimeTypes = setOf(
        "text/plain",
        "text/javascript",
        "application/javascript",
        "application/x-javascript"
    )

    /** Remote installation is intentionally narrower than local .js import. */
    fun installUrl(raw: String?): String? {
        val safe = safeHttpsUrl(raw) ?: return null
        return try {
            val uri = java.net.URI(safe)
            if (!uri.rawPath.lowercase(java.util.Locale.ROOT).endsWith(".user.js")) null else safe
        } catch (_: Exception) { null }
    }

    fun redirectUrl(current: String, location: String?): String? {
        if (location.isNullOrBlank()) return null
        return try {
            val resolved = java.net.URI(current).resolve(location.trim()).normalize().toASCIIString()
            safeHttpsUrl(resolved)
        } catch (_: Exception) { null }
    }

    fun safeHttpsUrl(raw: String?): String? = try {
        val uri = java.net.URI(raw ?: "").normalize()
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            uri.host.isNullOrBlank() || !uri.rawUserInfo.isNullOrEmpty() ||
            uri.port !in setOf(-1, 443) || !uri.rawFragment.isNullOrEmpty()) null
        else uri.toASCIIString()
    } catch (_: Exception) { null }

    fun acceptsContentType(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val pieces = value.split(';')
        val mime = pieces.first().trim().lowercase(java.util.Locale.ROOT)
        if (mime !in allowedMimeTypes) return false
        val charset = pieces.drop(1).firstOrNull {
            it.substringBefore('=').trim().equals("charset", ignoreCase = true)
        }?.substringAfter('=', "")?.trim()?.trim('"', '\'')
        return charset.isNullOrBlank() ||
            charset.equals("utf-8", ignoreCase = true) ||
            charset.equals("utf8", ignoreCase = true)
    }
}

internal object BrowserUserScriptInjection {
    /** JS checks both the current main-frame URL and all @match/@exclude globs. */
    fun wrap(
        entry: BrowserUserScriptRules.Entry,
        disabledHosts: Set<String>,
        expectedUrl: String? = null
    ): String {
        fun matches(patterns: List<String>): String = patterns.joinToString(" || ") {
            val pattern = BrowserUserScriptRules.compile(it)?.pattern ?: "(?!)"
            "(new RegExp(" + org.json.JSONObject.quote(pattern) + ", 'i')).test(url)"
        }.ifEmpty { "false" }
        val include = matches(entry.matches)
        val exclude = matches(entry.excludes)
        val disabled = org.json.JSONArray(disabledHosts.sorted()).toString()
        val exactUrl = expectedUrl?.let {
            "if (url !== " + org.json.JSONObject.quote(it) + ") return 'skip';"
        }.orEmpty()
        val marker = org.json.JSONObject.quote(entry.id)
        val scriptLabel = org.json.JSONObject.quote(entry.name.take(80))
        if (!entry.enabled) return "(function () { return 'skip'; })();"
        val metadata = BrowserUserScriptRules.importSource(entry.source)
        if (metadata.compatibilityIssues.isNotEmpty())
            return "(function () { return 'error:unsupported @grant or metadata'; })();"

        // Deliberately lexical, not window.GM_*. These APIs operate solely in
        // the matched page's DOM; there is no JavascriptInterface or native DB.
        val grantedApi = buildString {
            if ("GM_addStyle" in metadata.grants) {
                append("""
                    function GM_addStyle(css) {
                        var style = document.createElement('style');
                        style.textContent = String(css);
                        var root = document.head || document.documentElement;
                        if (root) root.appendChild(style);
                        else document.addEventListener('DOMContentLoaded', function () {
                            var target = document.head || document.documentElement;
                            if (target) target.appendChild(style);
                        }, {once: true});
                        return style;
                    }
                """.trimIndent()).append('\n')
            }
            if ("GM_info" in metadata.grants) {
                val scriptInfo = org.json.JSONObject()
                    .put("name", entry.name).put("version", entry.version)
                    .put("namespace", metadata.namespace)
                    .put("author", metadata.author)
                    .put("description", metadata.description)
                    .put("matches", org.json.JSONArray(entry.matches))
                    .put("excludes", org.json.JSONArray(entry.excludes))
                    .put("runAt", entry.runAt)
                    .put("noframes", metadata.noframes)
                    .put("grants", org.json.JSONArray(metadata.grants.distinct()))
                append("var GM_info = Object.freeze({scriptHandler: 'OmniFlow', ")
                append("script: Object.freeze(").append(scriptInfo.toString())
                    .append(")});\n")
            }
        }
        val source = entry.source
        return """
            (function () {
                try {
                    if (window !== window.top) return 'skip';
                    var url = String(window.location.href || '');
                    if (!/^https:\/\//i.test(url)) return 'skip';
                    $exactUrl
                    if (!($include) || ($exclude)) return 'skip';
                    if ($disabled.indexOf(String(window.location.hostname).toLowerCase()) !== -1) return 'skip';
                    var executed = window.__omniflowB08Executed;
                    if (!executed) {
                        executed = Object.create(null);
                        Object.defineProperty(window, '__omniflowB08Executed',
                            {value: executed, configurable: false});
                    }
                    if (executed[$marker]) return executed[$marker];
                    executed[$marker] = 'already';
                    try {
                        (function () {
                        $grantedApi
                        $source
                        }).call(window);
                        return 'ok';
                    } catch (error) {
                        console.error('OmniFlow 用户脚本', $scriptLabel, String(error));
                        var message = 'error:' + String(error).slice(0, 180);
                        executed[$marker] = message;
                        return message;
                    }
                } catch (error) { return 'error:execution guard failed'; }
            })();
        """.trimIndent()
    }

    /**
     * Optional reflection avoids shared Android bootstrap changes. When
     * AndroidX WebKit 1.9+ and the installed WebView provider support
     * DOCUMENT_START_SCRIPT, install before loadUrl. Otherwise fall back to
     * onPageFinished. No JavascriptInterface is ever registered.
     */
    fun supportsDocumentStart(): Boolean = try {
        val features = Class.forName("androidx.webkit.WebViewFeature")
        features.getMethod("isFeatureSupported", String::class.java)
            .invoke(null, "DOCUMENT_START_SCRIPT") == true
    } catch (_: ReflectiveOperationException) { false }
      catch (_: IllegalArgumentException) { false }
      catch (_: UnsupportedOperationException) { false }
      catch (_: LinkageError) { false }

    fun installStart(webView: Any, script: String, origins: Set<String>): Any? {
        if (origins.isEmpty() || !supportsDocumentStart()) return null
        return try {
            val webkit = Class.forName("androidx.webkit.WebViewCompat")
            webkit.getMethod("addDocumentStartJavaScript", Class.forName("android.webkit.WebView"),
                String::class.java, Set::class.java)
                .invoke(null, webView, script, origins)
        } catch (_: ReflectiveOperationException) { null }
          catch (_: IllegalArgumentException) { null }
          catch (_: UnsupportedOperationException) { null }
          catch (_: LinkageError) { null }
    }

    fun uninstallStart(handle: Any) {
        runCatching { Class.forName("androidx.webkit.ScriptHandler").getMethod("remove").invoke(handle) }
    }
}
