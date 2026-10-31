package dev.omniflow.omniflow

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/**
 * Built-in *candidate* catalog. Entries are never remote configuration.
 * System launchable activities come from PackageManager rather than guessed
 * component names. Third-party deep links remain test-first and package scoped.
 */
internal object SearchEntryCatalog {
    enum class Kind { WEB, APP_SEARCH, APP_FUNCTION, APP_LAUNCH }

    data class Entry(
        val key: String,
        val title: String,
        val detail: String,
        val keywords: String,
        val kind: Kind,
        val urlTemplate: String = "",
        val packageName: String? = null,
        val targetClass: String? = null,
        val protocolEvidence: NativeAppSearchDiscovery.Evidence? = null,
        val adapterId: String? = null
    ) {
        val requiresTest: Boolean get() = adapterId != null || kind == Kind.APP_FUNCTION ||
            (kind == Kind.APP_SEARCH &&
                protocolEvidence != NativeAppSearchDiscovery.Evidence.SEARCHABLE_INFO)
    }

    data class Candidate(val entry: Entry, val detected: Boolean, val explanation: String,
                         val testable: Boolean = detected)

    data class Scan(val candidates: List<Candidate>,
                    val searchProtocols: NativeAppSearchDiscovery.Scan,
                    val adapterWarning: String? = null,
                    val adapterCandidates: Int = 0,
                    val adapterHandlers: Int = 0,
                    val visibleLauncherApps: Int = 0,
                    val appsWithPublicSearchEvidence: Int = 0)

    val web = listOf(
        Entry("google", "Google", "网页搜索", "谷歌 搜索 网络", Kind.WEB,
            "https://www.google.com/search?q={query}"),
        Entry("bing", "Bing", "网页搜索", "必应 微软 搜索", Kind.WEB,
            "https://www.bing.com/search?q={query}"),
        Entry("baidu", "百度", "网页搜索", "百度 搜索 中文", Kind.WEB,
            "https://www.baidu.com/s?wd={query}"),
        Entry("duckduckgo", "DuckDuckGo", "隐私搜索", "duck 隐私 鸭鸭 搜索", Kind.WEB,
            "https://duckduckgo.com/?q={query}"),
        Entry("bilibili", "B站", "视频搜索", "哔哩哔哩 Bilibili 视频", Kind.WEB,
            "https://search.bilibili.com/all?keyword={query}"),
        Entry("zhihu", "知乎", "内容搜索", "问答 文章", Kind.WEB,
            "https://www.zhihu.com/search?type=content&q={query}"),
        Entry("youtube", "YouTube", "视频搜索", "油管 视频", Kind.WEB,
            "https://www.youtube.com/results?search_query={query}"),
        Entry("github", "GitHub", "代码搜索", "仓库 代码 软件", Kind.WEB,
            "https://github.com/search?q={query}"),
        Entry("wikipedia", "维基百科", "百科搜索", "Wikipedia 百科 知识", Kind.WEB,
            "https://zh.wikipedia.org/w/index.php?search={query}"),
        Entry("google-maps", "Google 地图", "地点搜索", "地图 位置 Google Maps", Kind.WEB,
            "https://www.google.com/maps/search/?api=1&query={query}")
    )

    /**
     * All are community-documented candidates, NOT guaranteed supported APIs.
     * Never auto-save one, even when an exported VIEW handler is detected.
     */
    val appFunctions = listOf(
        Entry("alipay-scan", "支付宝扫一扫", "社区方案 · 必须先测试", "支付宝 扫码 扫一扫",
            Kind.APP_FUNCTION, "alipays://platformapi/startapp?saId=10000007",
            "com.eg.android.AlipayGphone"),
        Entry("alipay-paycode", "支付宝付款码", "社区方案 · 必须先测试", "支付宝 付款 付款码",
            Kind.APP_FUNCTION, "alipayqr://platformapi/startapp?saId=20000056",
            "com.eg.android.AlipayGphone"),
        Entry("wechat-scan", "微信扫一扫", "社区方案 · 必须先测试", "微信 扫码 扫一扫",
            Kind.APP_FUNCTION, "weixin://scanqrcode", "com.tencent.mm")
    )

    private fun fold(value: String) =
        Normalizer.normalize(value, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)

    fun matches(entry: Entry, search: String): Boolean {
        val term = fold(search)
        return term.isEmpty() || listOf(entry.title, entry.detail, entry.key,
            entry.keywords, entry.packageName.orEmpty()).any { fold(it).contains(term) }
    }

    fun toRule(entry: Entry): NativeRouteStore.Rule {
        require(entry.title.isNotBlank() && entry.title.length <= 60)
        val rule = when (entry.kind) {
            Kind.WEB -> NativeRouteStore.Rule(
                UUID.randomUUID().toString(), entry.title, "", entry.urlTemplate,
                "system", "url", iconKey = "globe")
            Kind.APP_SEARCH -> if (entry.adapterId != null) NativeRouteStore.Rule(
                UUID.randomUUID().toString(), entry.title, "", entry.urlTemplate,
                "specifiedApp", "app_search", packageName = entry.packageName,
                iconKey = "app", entryType = "public_deeplink", showInDock = true)
            else NativeRouteStore.Rule(
                UUID.randomUUID().toString(), entry.title, "", "", "specifiedApp",
                "app_search", packageName = entry.packageName,
                targetClass = entry.targetClass, iconKey = "app",
                entryType = "public_activity",
                intentAction = Intent.ACTION_SEARCH, queryKey = "query", showInDock = true)
            Kind.APP_FUNCTION -> NativeRouteStore.Rule(
                UUID.randomUUID().toString(), entry.title, "", entry.urlTemplate,
                "specifiedApp", "deepLink", packageName = entry.packageName, iconKey = "app",
                showInDock = false)
            Kind.APP_LAUNCH -> NativeRouteStore.Rule(
                UUID.randomUUID().toString(), entry.title, "", "", "specifiedApp",
                "activity", packageName = entry.packageName,
                targetClass = entry.targetClass, iconKey = "app", showInDock = false)
        }
        // Use the same validator as manually created rules/imports; no parallel format.
        NativeRouteStore.validateAll(listOf(rule))
        return rule
    }

    fun alreadyAdded(entry: Entry, rules: List<NativeRouteStore.Rule>): Boolean {
        val kind = when (entry.kind) {
            Kind.WEB -> "url"
            Kind.APP_SEARCH -> "app_search"
            Kind.APP_FUNCTION -> "deepLink"
            Kind.APP_LAUNCH -> "activity"
        }
        return rules.any {
            it.actionType == kind && (entry.kind != Kind.APP_SEARCH ||
                it.entryType == (if (entry.adapterId != null)
                    "public_deeplink" else "public_activity")) &&
                it.urlTemplate == entry.urlTemplate &&
                it.packageName == entry.packageName &&
                it.targetClass == entry.targetClass &&
                it.mode == if (entry.kind == Kind.WEB) "system" else "specifiedApp"
        }
    }

    /**
     * Device detection is only exported-handler evidence, not a guarantee that
     * the destination screen works. Never treat resolver success as a test pass.
     */
    @Suppress("DEPRECATION")
    fun appFunctionDetected(context: Context, entry: Entry): Boolean {
        if (entry.kind != Kind.APP_FUNCTION) return true
        val owner = entry.packageName ?: return false
        val request = Intent(Intent.ACTION_VIEW, Uri.parse(entry.urlTemplate))
            .addCategory(Intent.CATEGORY_DEFAULT).setPackage(owner)
        return try {
            context.packageManager.queryIntentActivities(
                request, PackageManager.MATCH_DEFAULT_ONLY).any {
                val activity = it.activityInfo
                activity != null && activity.exported && activity.enabled &&
                    activity.packageName == owner
            }
        } catch (_: SecurityException) { false }
        catch (_: RuntimeException) { false }
    }

    /** Select actual exported launcher entry points, not internal activity lists. */
    @Suppress("DEPRECATION")
    fun installedLaunchers(context: Context): List<Entry> {
        val pm = context.packageManager
        val request = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(request, 0).asSequence().mapNotNull {
            val info = it.activityInfo ?: return@mapNotNull null
            if (!info.enabled || !info.exported || info.packageName == context.packageName)
                return@mapNotNull null
            val display = runCatching { it.loadLabel(pm)?.toString() }
                .getOrNull()?.trim().orEmpty().ifBlank { info.packageName }
                .filterNot { char -> Character.isISOControl(char) }.take(60)
            if (display.isBlank()) return@mapNotNull null
            Entry("installed:" + info.packageName + ":" + info.name,
                display, "已安装应用 · 点击添加启动入口", info.packageName,
                Kind.APP_LAUNCH, packageName = info.packageName, targetClass = info.name)
        }.distinctBy { it.packageName to it.targetClass }
            .sortedWith(compareBy({ it.title.lowercase(Locale.ROOT) }, { it.packageName }))
            .take(120).toList()
    }

    fun discover(context: Context): Scan {
        val defaults = web.map { Candidate(it, true, "可直接添加") }
        val protocolScan = NativeAppSearchDiscovery.discover(context)
        val internalSearches = protocolScan.endpoints.map { endpoint ->
            val entry = Entry(
                key = "app-search:" + endpoint.packageName + ":" + endpoint.className,
                title = endpoint.label.take(46) + " 搜索",
                detail = "应用内部搜索 · Android ACTION_SEARCH",
                keywords = endpoint.packageName + " 应用 搜索 关键词",
                kind = Kind.APP_SEARCH,
                packageName = endpoint.packageName,
                targetClass = endpoint.className,
                protocolEvidence = endpoint.evidence
            )
            Candidate(entry, true,
                if (endpoint.evidence == NativeAppSearchDiscovery.Evidence.SEARCHABLE_INFO)
                    "检测到标准 SearchableInfo；可添加（实际结果仍需真机验证）"
                else "检测到公开 ACTION_SEARCH；需要先试运行确认")
        }
        val adapterLoad = runCatching { SearchAppAdapterRegistry.load(context) }
        val loaded = adapterLoad.getOrNull()
        val adapterWarning = loaded?.warning ?: adapterLoad.exceptionOrNull()?.let {
            "适配规则文件加载失败；没有覆盖原始数据：" +
                (it.message ?: it.javaClass.simpleName)
        }
        val templateCandidates = loaded?.adapters.orEmpty().map { spec ->
            val probe = runCatching { SearchAppAdapterRegistry.probe(context, spec) }
                .getOrNull()
            val state = probe?.state ?: SearchAppAdapterRegistry.State.QUERY_FAILED
            val description = when (state) {
                SearchAppAdapterRegistry.State.HANDLER_FOUND ->
                    "发现目标 App 的公开 HTTPS VIEW 入口；必须试运行确认关键词"
                SearchAppAdapterRegistry.State.NO_PUBLIC_HANDLER ->
                    "App 可见，但没有发现此搜索 URL 的处理入口"
                SearchAppAdapterRegistry.State.NOT_VISIBLE_OR_MISSING ->
                    "App 不可见或未安装；不代表不支持"
                SearchAppAdapterRegistry.State.QUERY_FAILED ->
                    "协议查询失败，无法判断此设备是否支持"
            }
            val origin = when (spec.evidence) {
                "official_web_url" -> "官方网页搜索格式 · App 接管待验证"
                "web_template_only" -> "网页搜索格式候选 · App 接管待验证"
                else -> "用户导入的公开链接 · 待设备验证"
            }
            Candidate(Entry("adapter:" + spec.id, spec.name,
                origin, spec.packageName + " " + spec.name,
                Kind.APP_SEARCH, urlTemplate = spec.urlTemplate,
                packageName = spec.packageName, adapterId = spec.id),
                state == SearchAppAdapterRegistry.State.HANDLER_FOUND,
                description + "；未经设备验证", testable = true)
        }
        val functions = appFunctions.map {
            val available = appFunctionDetected(context, it)
            Candidate(it, available, if (available) "检测到公开处理入口；需试运行确认"
                else "此设备未检测到公开处理入口，不能一键添加")
        }
        val installed = installedLaunchers(context).map {
            Candidate(it, true, "系统公开的应用启动 Activity")
        }
        val installedPackages = installed.mapNotNull { it.entry.packageName }.toSet()
        val publicSearchPackages = protocolScan.endpoints.map { it.packageName }.toSet() +
            templateCandidates.filter { it.detected }.mapNotNull { it.entry.packageName }
        return Scan(defaults + internalSearches + templateCandidates + functions + installed,
            protocolScan, adapterWarning, templateCandidates.size,
            templateCandidates.count { it.detected },
            installedPackages.size, installedPackages.count { it in publicSearchPackages })
    }
}
