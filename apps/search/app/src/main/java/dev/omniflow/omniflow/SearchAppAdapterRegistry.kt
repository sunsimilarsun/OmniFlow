package dev.omniflow.omniflow

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import org.json.JSONObject
import java.net.URI
import java.util.Locale
import java.util.UUID

/**
 * Versioned, data-only, package-scoped candidates for Android in-app searches.
 *
 * A valid web-search URL does NOT prove the named Android app handles that URL
 * or transfers its keyword. The catalog lists candidates only; user test
 * confirmation remains mandatory before a candidate becomes a RouteStore rule.
 *
 * Do not execute untrusted remote JSON or use inferred private Activity names.
 * Custom candidates are stored separately from the authoritative route file.
 */
internal object SearchAppAdapterRegistry {
    private const val ASSET = "app_search_adapters_v1.json"
    private const val PREF = "search_app_adapters_v1"
    private const val KEY = "custom_adapters"
    private const val NONCE = "write_nonce"
    private const val MAX_BYTES = 128 * 1024
    private const val MAX_ENTRIES = 64
    private val ID = Regex("[a-z][a-z0-9_-]{2,63}")
    private val PACKAGE = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
    private val KEYWORDS = Regex("(?i)(?:token|secret|password|cookie|authorization)")

    data class Adapter(
        val id: String,
        val name: String,
        val packageName: String,
        val urlTemplate: String,
        val evidence: String,
        val referenceUrl: String
    )
    data class Load(val adapters: List<Adapter>, val warning: String?)
    enum class State { HANDLER_FOUND, NOT_VISIBLE_OR_MISSING, NO_PUBLIC_HANDLER, QUERY_FAILED }
    data class Probe(val adapter: Adapter, val state: State, val explanation: String) {
        /** Handler resolution is only evidence, never a completed search test. */
        val handlerFound: Boolean get() = state == State.HANDLER_FOUND
    }

    private fun objectKeys(obj: JSONObject): Set<String> =
        obj.keys().asSequence().toSet()

    /** Pure parsing, safe to run in local JVM unit tests with org.json. */
    fun parse(raw: String): List<Adapter> = parseRegistry(raw, bundled = false)

    internal fun parseBundled(raw: String): List<Adapter> = parseRegistry(raw, bundled = true)

    private fun parseRegistry(raw: String, bundled: Boolean): List<Adapter> {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) {
            "适配器规则文件过大"
        }
        val doc = JSONObject(raw)
        require(objectKeys(doc) == setOf("schemaVersion", "adapters") &&
            doc.opt("schemaVersion") is Int && doc.getInt("schemaVersion") == 1) {
            "适配器规则文件版本或字段无效"
        }
        val rows = doc.getJSONArray("adapters")
        require(rows.length() in 0..MAX_ENTRIES) { "适配器候选数量超过限制" }
        val seenIds = HashSet<String>()
        val seenTargets = HashSet<String>()
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            require(objectKeys(row) == setOf("id", "name", "packageName",
                    "urlTemplate", "evidence", "referenceUrl")) {
                "适配器候选含有未知或缺失字段"
            }
            for (key in listOf("id", "name", "packageName", "urlTemplate",
                    "evidence", "referenceUrl")) {
                require(row.opt(key) is String) { "适配器 $key 必须是文本" }
            }
            val adapter = Adapter(row.getString("id"), row.getString("name"),
                row.getString("packageName"), row.getString("urlTemplate"),
                row.getString("evidence"), row.getString("referenceUrl"))
            validate(adapter, bundled)
            require(seenIds.add(adapter.id)) { "重复适配器 ID" }
            require(seenTargets.add(adapter.packageName.lowercase(Locale.ROOT) + "|" +
                adapter.urlTemplate)) { "重复应用搜索模板" }
            adapter
        }
    }

    private fun validate(value: Adapter, bundled: Boolean) {
        require(ID.matches(value.id)) { "适配器 ID 无效" }
        require(value.name.length in 1..60 &&
            value.name.none { Character.isISOControl(it) }) { "适配器名称无效" }
        require(PACKAGE.matches(value.packageName) && value.packageName.length <= 200) {
            "适配器包名无效"
        }
        // This is the only non-HTTPS registry endpoint. Imported JSON cannot
        // opt into native schemes by copying a bundled ID or evidence label.
        val officialPoi = bundled && value.id == "amap-poi-search" &&
            value.packageName == "com.autonavi.minimap" && value.evidence == "official_app_uri" &&
            value.urlTemplate == "androidamap://poi?sourceApplication=OmniFlow&keywords={query}&dev=0" &&
            value.referenceUrl == "https://lbs.amap.com/api/amap-mobile/guide/android/search"
        require(officialPoi || value.evidence in setOf("official_web_url", "web_template_only",
            "user_supplied")) { "适配器证据分类无效" }
        require(value.urlTemplate.length in 20..2048 &&
            (officialPoi || value.urlTemplate.startsWith("https://")) &&
            value.urlTemplate.split("{query}").size == 2) {
            "导入的适配器仅允许含一个 {query} 的 HTTPS 搜索链接"
        }
        val url = URI.create(value.urlTemplate.replace("{query}", "OmniFlowProbe"))
        val queryField = value.urlTemplate.substringAfter('?', "").substringBefore('#')
            .split('&').singleOrNull { part ->
                part.substringBefore('=').isNotBlank() && "{query}" in part.substringAfter('=', "")
            }
        require(!url.host.isNullOrBlank() && url.userInfo == null &&
            url.fragment == null && url.port == -1 && queryField != null) {
            "搜索词必须位于公开搜索链接的查询参数值中"
        }
        require(!KEYWORDS.containsMatchIn(url.rawQuery?.substringBefore("OmniFlowProbe")
            .orEmpty())) { "不能把搜索词插入疑似凭据参数" }
        if (value.referenceUrl.isNotBlank()) {
            require(value.referenceUrl.length <= 512) { "文档链接过长" }
            val ref = URI.create(value.referenceUrl)
            require(ref.scheme == "https" && ref.host != null &&
                ref.userInfo == null) { "文档链接必须是 HTTPS" }
        }
    }

    /** No runtime App queries while loading the versioned data registry. */
    private fun bundled(context: Context): List<Adapter> =
        context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { parseBundled(it.readText()) }

    private fun combined(base: List<Adapter>, custom: List<Adapter>): List<Adapter> {
        val ids = base.map { it.id }.toHashSet()
        val targets = base.map { it.packageName + "|" + it.urlTemplate }.toHashSet()
        for (extra in custom) {
            require(ids.add(extra.id)) { "自定义适配器与内置 ID 冲突" }
            require(targets.add(extra.packageName + "|" + extra.urlTemplate)) {
                "自定义适配器与内置搜索链接重复"
            }
        }
        require(base.size + custom.size <= 120) { "适配器总数量过多" }
        return base + custom
    }

    @Synchronized fun load(context: Context): Load {
        val base = bundled(context)
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return Load(base, null)
        return runCatching {
            // Imported metadata is user-supplied even if JSON claims to be
            // an official app protocol; never elevate it to verified status.
            val custom = parse(raw).map { it.copy(evidence = "user_supplied") }
            Load(combined(base, custom), null)
        }
            .getOrElse { error ->
                // The invalid original remains in SharedPreferences. Never
                // destroy it or silently substitute fake working entries.
                Load(base, "自定义适配器文件无法读取，原数据未覆盖：" +
                    (error.message ?: error.javaClass.simpleName))
            }
    }

    /** Explicit user import; replace only custom candidates, not saved routes. */
    @Synchronized fun replaceCustom(context: Context, raw: String): Int {
        val additions = parse(raw)
        combined(bundled(context), additions)
        check(context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY, raw).putString(NONCE, UUID.randomUUID().toString())
            .commit()) { "适配器保存结果未确认，请重新核对" }
        return additions.size
    }

    @Synchronized fun exportCustom(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, null)
            ?: "{\"schemaVersion\":1,\"adapters\":[]}"

    fun intentFor(adapter: Adapter, keyword: String): Intent {
        validate(adapter, bundled = true)
        val trimmed = keyword.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= 512 &&
            '\u0000' !in trimmed) { "试运行关键词无效" }
        val encoded = NativeRouteStore.encodeQueryComponent(trimmed)
        val uri = Uri.parse(adapter.urlTemplate.replace("{query}", encoded))
        return Intent(Intent.ACTION_VIEW, uri).setPackage(adapter.packageName)
    }

    /** No launch. Android 11 visibility filtering may hide installed handlers. */
    @Suppress("DEPRECATION")
    fun probe(context: Context, adapter: Adapter): Probe {
        val pm = context.packageManager
        val target = intentFor(adapter, "OmniFlowProbe")
        val matches = try {
            pm.queryIntentActivities(target, PackageManager.MATCH_DEFAULT_ONLY)
        } catch (_: RuntimeException) {
            return Probe(adapter, State.QUERY_FAILED,
                "系统查询失败；不能据此断定应用不支持")
        }
        if (matches.any { row ->
                val info = row.activityInfo
                info != null && info.packageName == adapter.packageName &&
                    info.exported && info.enabled && info.applicationInfo.enabled &&
                    (info.permission.isNullOrBlank() ||
                        context.checkSelfPermission(info.permission) ==
                            PackageManager.PERMISSION_GRANTED)
            }) {
            return Probe(adapter, State.HANDLER_FOUND,
                "检测到指定 App 的公开搜索链接入口；尚未验证关键词搜索")
        }
        val visible = try {
            pm.getPackageInfo(adapter.packageName, 0).applicationInfo?.enabled == true
        } catch (_: PackageManager.NameNotFoundException) { false }
        catch (_: RuntimeException) { false }
        return if (visible)
            Probe(adapter, State.NO_PUBLIC_HANDLER,
                "App 可见，但没有找到匹配此搜索 URL 的公开处理入口")
        else Probe(adapter, State.NOT_VISIBLE_OR_MISSING,
            "App 可能未安装，或受到 Android 包可见性限制；不计为不支持")
    }

    /** Revalidate on the worker immediately before committing a user-tested rule. */
    fun requireCurrentSpec(context: Context, adapterId: String,
                           packageName: String, template: String) {
        val latest = load(context)
        val spec = latest.adapters.firstOrNull { it.id == adapterId }
            ?: throw IllegalStateException("适配器候选已删除，请重新扫描")
        require(spec.packageName == packageName && spec.urlTemplate == template) {
            "适配器候选已变化，未保存旧链接"
        }
        // A successful explicit package-bound startActivity followed by the
        // user's trial confirmation can be stronger than a filtered PM query.
        // The actual dispatch rechecks package binding on every invocation.
    }
}
