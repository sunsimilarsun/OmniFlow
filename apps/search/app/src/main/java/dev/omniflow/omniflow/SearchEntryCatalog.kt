package dev.omniflow.omniflow

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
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
        val adapterId: String? = null,
        val staticRef: StaticShortcutPolicy.Ref? = null,
        val referenceUrl: String = "",
        val trialHint: String = ""
    ) {
        val requiresTest: Boolean get() = kind == Kind.APP_SEARCH || kind == Kind.APP_FUNCTION
    }

    sealed interface FunctionAction {
        data class Choose(val provider: NativeShortcutPicker.Provider) : FunctionAction
        data class Open(val item: NativeLocalSearch.Item) : FunctionAction
        data class System(val ref: NativeSystemShortcutStore.Ref) : FunctionAction
        data class Public(val target: SearchPublicAppActions.Entry) : FunctionAction
    }

    data class Candidate(val entry: Entry, val detected: Boolean, val explanation: String,
                         val testable: Boolean = detected, val action: FunctionAction? = null,
                         val saved: Boolean = false)

    data class Scan(val candidates: List<Candidate>,
                    val searchProtocols: NativeAppSearchDiscovery.Scan,
                    val adapterWarning: String? = null,
                    val adapterCandidates: Int = 0,
                    val adapterHandlers: Int = 0,
                    val visibleLauncherApps: Int = 0,
                    val appsWithPublicSearchEvidence: Int = 0,
                    val functionSummary: String = "",
                    val staticShortcuts: NativeStaticShortcuts.Scan = NativeStaticShortcuts.Scan(),
                    val systemBookmarks: List<NativeSystemShortcutStore.Ref>? = emptyList())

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
        Entry("alipay-scan", "支付宝扫一扫", "社区方案 · 需本机试运行", "支付宝 扫码 扫一扫 支付宝扫码 支付宝扫描 alipay scan qr qrcode zfb zfbsys zfbsm zhifubao zhifubaosaoyisao",
            Kind.APP_FUNCTION, "alipays://platformapi/startapp?saId=10000007",
            "com.eg.android.AlipayGphone", referenceUrl = "https://github.com/MiaM1ku/AliMPay/issues/1",
            trialHint = "应进入支付宝的扫一扫取景页面；只打开支付宝首页不算成功。无需扫描或付款，返回 Search 后确认即可。"),
        Entry("alipay-paycode", "支付宝付款码", "社区方案 · 需本机试运行", "支付宝 付款 付款码 支付码 支付宝付款码 alipay paycode payment zfb zfbfkm fkm",
            Kind.APP_FUNCTION, "alipayqr://platformapi/startapp?saId=20000056",
            "com.eg.android.AlipayGphone", referenceUrl = "https://github.com/fython/AlipayZeroSdk",
            trialHint = "应进入支付宝付款码页面；只打开首页不算成功。无需进行支付，返回 Search 后确认即可。"),
        Entry("wechat-scan", "微信扫一扫", "社区方案 · 需本机试运行", "微信 扫码 扫一扫 微信扫码 微信扫描 wechat weixin wx wxsys wxsm scan qr qrcode",
            Kind.APP_FUNCTION, "weixin://scanqrcode", "com.tencent.mm",
            trialHint = "应进入微信扫一扫页面；若仅打开首页，请选择未正常打开。")
    )

    private fun fold(value: String) =
        Normalizer.normalize(value, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)

    private val filterSeparator = Regex("\\s+")

    fun matches(entry: Entry, search: String): Boolean {
        if (search.isBlank()) return true
        val terms = fold(search).split(filterSeparator).filter(String::isNotEmpty)
        val fields = listOf(entry.title, entry.detail, entry.key, entry.keywords,
            entry.packageName.orEmpty()).map(::fold)
        return terms.all { term -> fields.any { term in it } }
    }

    /** Semantic fields belong to an exact known target, never to an arbitrary user alias or URI. */
    fun commonSearchFields(rule: NativeRouteStore.Rule): List<String> =
        appFunctions.firstOrNull { alreadyAdded(it, listOf(rule)) }?.let {
            listOf(it.title, it.keywords)
        }.orEmpty()

    /** Small in-memory hints. A brand-only query must not advertise an untested executable result. */
    fun commonSuggestions(query: String, enabledRules: List<NativeRouteStore.Rule>): List<Entry> {
        val normalized = fold(query)
        if (normalized.isBlank() || normalized.length > 200) return emptyList()
        val explicitFunction = listOf("扫码", "扫一扫", "扫描", "付款", "支付码", "scan", "qrcode", "paycode",
            "zfbsys", "zfbsm", "wxsys", "wxsm", "zfbfkm", "fkm").any { it in normalized }
        if (!explicitFunction) return emptyList()
        return appFunctions.filter { matches(it, normalized) &&
            !alreadyAdded(it, enabledRules.filter { rule -> rule.enabled }) }
    }

    fun toRule(entry: Entry): NativeRouteStore.Rule {
        require(entry.staticRef == null) { "静态入口需保存已核实的应用声明" }
        require(entry.kind != Kind.APP_FUNCTION || entry.urlTemplate.isNotBlank()) {
            "设备功能应通过目录的选择器或打开按钮执行"
        }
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
                (entry.kind != Kind.APP_SEARCH || entry.adapterId != null ||
                    (it.intentAction.ifBlank { Intent.ACTION_SEARCH } == Intent.ACTION_SEARCH &&
                        it.queryKey == "query")) &&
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
    enum class FunctionState { HANDLER_FOUND, APP_VISIBLE, NOT_VISIBLE_OR_MISSING, DISABLED, RESTRICTED, QUERY_FAILED }
    data class FunctionProbe(val state: FunctionState, val explanation: String) {
        val detected get() = state == FunctionState.HANDLER_FOUND
        val testable get() = state !in setOf(FunctionState.DISABLED, FunctionState.RESTRICTED)
    }

    fun appFunctionDetected(context: Context, entry: Entry): Boolean = probeFunction(context, entry).detected

    @Suppress("DEPRECATION")
    fun probeFunction(context: Context, entry: Entry): FunctionProbe {
        val owner = entry.packageName ?: return FunctionProbe(FunctionState.RESTRICTED, "缺少目标应用，不能试运行")
        val request = Intent(Intent.ACTION_VIEW, Uri.parse(entry.urlTemplate))
            .addCategory(Intent.CATEGORY_DEFAULT).setPackage(owner)
        return try {
            val matches = context.packageManager.queryIntentActivities(request, PackageManager.MATCH_DEFAULT_ONLY)
            val app = try { context.packageManager.getApplicationInfo(owner, 0) }
                catch (_: PackageManager.NameNotFoundException) { null }
            if (app?.enabled == false) return FunctionProbe(FunctionState.DISABLED, "应用已停用；启用应用后返回重试")
            val accessible = matches.any {
                val activity = it.activityInfo
                activity != null && activity.exported && activity.enabled &&
                    activity.applicationInfo?.enabled != false && activity.packageName == owner &&
                    (activity.permission.isNullOrBlank() || context.checkSelfPermission(activity.permission) == PackageManager.PERMISSION_GRANTED)
            }
            when {
                accessible -> FunctionProbe(FunctionState.HANDLER_FOUND, "已检测到应用入口；目标页面仍需试运行确认")
                matches.any { it.activityInfo?.packageName == owner } ->
                    FunctionProbe(FunctionState.RESTRICTED, "该入口未公开、已停用或受权限限制，当前不能试运行")
                app != null -> FunctionProbe(FunctionState.APP_VISIBLE, "已检测到应用，未检出此入口；可以尝试由系统直接打开")
                else -> FunctionProbe(FunctionState.NOT_VISIBLE_OR_MISSING, "未检测到应用，可能未安装或不可见；已安装时仍可试运行")
            }
        } catch (_: RuntimeException) { FunctionProbe(FunctionState.QUERY_FAILED, "系统查询失败；可以试运行，不据此判断功能失效") }
    }

    /** Select actual exported launcher entry points, not internal activity lists. */
    fun installedLaunchers(context: Context): List<Entry> = visibleLaunchers(context).take(120)

    @Suppress("DEPRECATION")
    internal fun visibleLaunchers(context: Context): List<Entry> {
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
            .toList()
    }

    internal fun deviceFunctions(appNames: Map<String, String>,
        providers: List<NativeShortcutPicker.Provider>, shortcuts: List<NativeShortcutSearch.Entry>,
        picked: List<NativePickedShortcutStore.Entry>, rules: List<NativeRouteStore.Rule>,
        launchers: List<Entry>, publicActions: List<SearchPublicAppActions.Entry>): List<Candidate> {
        val entries = mutableListOf<Candidate>()
        fun add(key: String, owner: String, title: String, detail: String, explanation: String,
                action: FunctionAction, keywords: String = "") {
            val app = appNames[owner] ?: owner
            val entry = Entry(key, title, "$app · $detail", keywords, Kind.APP_FUNCTION,
                packageName = owner)
            entries.add(Candidate(entry, true, explanation, action = action))
        }
        for (provider in providers) {
            add("creator:" + provider.packageName + "/" + provider.className,
                provider.packageName, provider.label, "应用公开的功能选择器",
                "进入应用选择后，可确认保存到 Search", FunctionAction.Choose(provider))
        }
        for (target in publicActions) {
            add("public:" + target.action + "/" + target.packageName + "/" + target.className,
                target.packageName, target.label, "Android 公开功能", "可直接打开，也可添加到搜索",
                FunctionAction.Public(target), target.appLabel)
        }
        for (shortcut in shortcuts) {
            val owner = shortcut.packageName
            val ref = NativeSystemShortcutStore.Ref(owner, shortcut.id, shortcut.label)
            add(ref.key, owner, shortcut.label, "系统快捷方式",
                "可用当前系统资格打开或添加到清单", FunctionAction.System(ref))
        }
        for (saved in picked) {
            val item = NativeLocalSearch.Item("picked_shortcut", saved.label, "",
                packageName = saved.owner, shortcutId = saved.id)
            add("picked:" + saved.id, saved.owner, saved.label, "已保存的快捷方式",
                "可直接打开", FunctionAction.Open(item))
        }
        val launchComponents = launchers.map { it.packageName to it.targetClass }.toSet()
        val launcherOwners = launchers.mapNotNull { it.packageName }.toSet()
        for (rule in rules) {
            val owner = rule.packageName ?: continue
            if (!rule.enabled || rule.mode != "specifiedApp") continue
            if (rule.actionType != "deepLink" && (rule.actionType != "activity" ||
                owner !in launcherOwners || (owner to rule.targetClass) in launchComponents)) continue
            val item = NativeLocalSearch.Item("configured_shortcut", rule.name, "",
                packageName = owner, componentName = rule.targetClass,
                routeRuleId = rule.id).bindConfiguredRoute(rule)
            add("configured:" + rule.id, owner, rule.name, "已保存的功能入口",
                "可直接打开", FunctionAction.Open(item), rule.alias)
        }
        return entries.distinctBy { it.entry.key }
    }

    /** A shortcut published through both APIs keeps the two independent execution choices. */
    internal fun combineDeviceEntries(statics: List<Candidate>, device: List<Candidate>): List<Candidate> {
        val systemById = device.mapNotNull { it.action as? FunctionAction.System }.associateBy { it.ref.owner to it.ref.id }
        val combined = mutableSetOf<FunctionAction.System>()
        val staticRows = statics.map { candidate ->
            val ref = candidate.entry.staticRef ?: return@map candidate
            val system = systemById[ref.owner to ref.shortcutId] ?: return@map candidate
            combined += system
            candidate.copy(action = system)
        }
        return staticRows + device.filterNot { it.action is FunctionAction.System && it.action in combined }
    }

    /** Fresh saved state wins; stale saved actions are never revived from a scan snapshot. */
    internal fun mergeCurated(curated: List<Candidate>, discovered: List<Candidate>,
        trial: Entry? = null): List<Candidate> {
        val experimental = discovered.filter { candidate ->
            candidate.action !is FunctionAction.Open && (candidate.entry.staticRef != null ||
                candidate.entry.protocolEvidence != null || candidate.entry.kind == Kind.APP_LAUNCH ||
                candidate.action != null)
        }
        val refreshed = curated.map { saved ->
            val ref = saved.entry.staticRef
            if (ref == null) saved else experimental.firstOrNull { candidate ->
                candidate.entry.key == saved.entry.key && candidate.entry.staticRef?.fingerprint != ref.fingerprint
            } ?: saved
        }
        val pending = trial?.let { listOf(Candidate(it, true, "试运行待确认；保存前仍会复验")) }.orEmpty()
        // A static trial can refer to a new declaration while the saved reference is still old.
        val current = if (trial?.staticRef != null) refreshed.filterNot { it.entry.key == trial.key } else refreshed
        return (current + pending + experimental).distinctBy { it.entry.key }
    }

    /** Saved references are a projection of their existing owners, never fresh discovery evidence. */
    internal fun savedFunctions(rules: List<NativeRouteStore.Rule>,
        picked: List<NativePickedShortcutStore.Entry>, statics: List<StaticShortcutPolicy.Ref>,
        systems: List<NativeSystemShortcutStore.Ref>): List<Candidate> {
        val configured = rules.filter { it.enabled && it.mode == "specifiedApp" &&
            it.packageName != null && it.actionType in setOf("deepLink", "activity") }.map { rule ->
            val community = appFunctions.firstOrNull { alreadyAdded(it, listOf(rule)) }
            val entry = Entry("configured:" + rule.id, rule.name,
                if (community != null) "社区方案" else "用户配置的快捷入口",
                (listOf(rule.alias) + commonSearchFields(rule)).joinToString(" "),
                Kind.APP_FUNCTION, community?.urlTemplate.orEmpty(), rule.packageName, rule.targetClass,
                referenceUrl = community?.referenceUrl.orEmpty(), trialHint = community?.trialHint.orEmpty())
            val item = NativeLocalSearch.Item("configured_shortcut", rule.name, "",
                packageName = rule.packageName, componentName = rule.targetClass,
                routeRuleId = rule.id).bindConfiguredRoute(rule)
            Candidate(entry, true, "打开时重新核验配置与目标", action = FunctionAction.Open(item), saved = true)
        }
        val selected = picked.map { ref ->
            Candidate(Entry("picked:" + ref.id, ref.label, "应用创建器提供", ref.owner,
                Kind.APP_FUNCTION, packageName = ref.owner), true, "打开时重新核验目标",
                action = FunctionAction.Open(NativeLocalSearch.Item("picked_shortcut", ref.label, "",
                    packageName = ref.owner, shortcutId = ref.id)), saved = true)
        }
        val declared = statics.map { ref ->
            Candidate(Entry("static:" + ref.key, ref.label, "应用静态声明 · ${ref.appLabel}",
                "${ref.appLabel} ${ref.owner} ${ref.shortcutId}", Kind.APP_FUNCTION,
                packageName = ref.owner, targetClass = ref.launcher, staticRef = ref), true,
                "曾确认并保存；打开时复验声明与应用版本",
                action = FunctionAction.Open(NativeStaticShortcutStore.item(ref)), saved = true)
        }
        val system = systems.map { ref ->
            Candidate(Entry(ref.key, ref.label, "系统快捷方式", ref.owner,
                Kind.APP_FUNCTION, packageName = ref.owner), true, "打开时核验系统资格与固定状态",
                action = FunctionAction.System(ref), saved = true)
        }
        return configured + selected + combineDeviceEntries(declared, system)
    }

    /** Fixed, bounded candidates plus saved references. No device-wide enumeration on entry/resume. */
    private fun standardSearches(scan: NativeAppSearchDiscovery.Scan): List<Candidate> = scan.endpoints.map { endpoint ->
        Candidate(Entry("app-search:" + endpoint.packageName + ":" + endpoint.className,
            endpoint.label.take(46) + " 搜索", "应用内部搜索 · Android ACTION_SEARCH",
            endpoint.packageName + " 应用 搜索 关键词", Kind.APP_SEARCH,
            packageName = endpoint.packageName, targetClass = endpoint.className,
            protocolEvidence = endpoint.evidence), true,
            "应用提供的标准搜索接口；可试运行后保存为常用来源")
    }

    fun curated(context: Context, savedRules: List<NativeRouteStore.Rule>,
        cancellation: CancellationSignal? = null): Scan {
        val defaults = web.map { Candidate(it, true, "可直接添加") }
        if (!OmniUiPreferences.read(context).scopes.apps) return Scan(defaults,
            NativeAppSearchDiscovery.Scan(emptyList(), false, false),
            functionSummary = "本机应用搜索已关闭；已保存数据保留。")
        cancellation?.throwIfCanceled()
        val picked = runCatching { NativePickedShortcutStore.load(context) }
        val statics = runCatching { NativeStaticShortcutStore.load(context) }
        val systems = runCatching { NativeSystemShortcutStore.load(context) }
        val saved = savedFunctions(savedRules, picked.getOrDefault(emptyList()),
            statics.getOrDefault(emptyList()), systems.getOrDefault(emptyList()))
        val templates = appFunctions.filterNot { alreadyAdded(it, savedRules.filter { rule -> rule.enabled }) }.map {
            cancellation?.throwIfCanceled()
            val probe = probeFunction(context, it)
            Candidate(it, probe.detected, probe.explanation, testable = probe.testable)
        }
        val adapterLoad = runCatching { SearchAppAdapterRegistry.load(context) }
        val loaded = adapterLoad.getOrNull()
        // Ordinary website templates are experimental App handoffs. Keep any saved target visible.
        val adapters = loaded?.adapters.orEmpty().filter { spec ->
            spec.evidence != "web_template_only" || savedRules.any { rule ->
                rule.actionType == "app_search" && rule.entryType == "public_deeplink" &&
                    rule.packageName == spec.packageName && rule.urlTemplate == spec.urlTemplate
            }
        }.map { spec ->
            cancellation?.throwIfCanceled()
            val probe = runCatching { SearchAppAdapterRegistry.probe(context, spec) }.getOrNull()
            val origin = when (spec.evidence) {
                "official_app_uri" -> "官方 Android 搜索协议 · 待试运行"
                "official_web_url" -> "官方网页搜索格式 · App 接管待验证"
                "web_template_only" -> "网页搜索格式候选 · App 接管待验证"
                else -> "用户导入的公开链接 · 待设备验证"
            }
            Candidate(Entry("adapter:" + spec.id, spec.name, origin,
                spec.packageName + " " + spec.name, Kind.APP_SEARCH, spec.urlTemplate,
                spec.packageName, adapterId = spec.id, referenceUrl = spec.referenceUrl), probe?.handlerFound == true,
                probe?.explanation ?: "未检测到处理入口；仍须试运行", testable = probe?.testable ?: true)
        }
        val protocolScan = NativeAppSearchDiscovery.snapshot(context, cancellation)
        val warnings = buildString {
            append("已读取标准应用搜索与已保存入口；更广泛的入口扫描需点击实验发现。")
            if (protocolScan.partial) append(" 标准应用搜索读取不完整，可稍后刷新。")
            if (picked.isFailure) append(" 应用创建器保存项读取失败，原记录保留。")
            if (statics.isFailure) append(" 静态入口保存项读取失败，原记录保留。")
            if (systems.isFailure) append(" 系统入口保存项读取失败，原记录保留。")
        }
        cancellation?.throwIfCanceled()
        return Scan(saved + templates + standardSearches(protocolScan) + adapters + defaults,
            protocolScan,
            adapterWarning = loaded?.warning ?: adapterLoad.exceptionOrNull()?.let { "适配规则读取失败，原数据保留" },
            adapterCandidates = adapters.size, adapterHandlers = adapters.count { it.detected },
            functionSummary = warnings, systemBookmarks = systems.getOrNull())
    }

    fun discover(context: Context, savedRules: List<NativeRouteStore.Rule>, cancellation: CancellationSignal? = null): Scan {
        val defaults = web.map { Candidate(it, true, "可直接添加") }
        if (!OmniUiPreferences.read(context).scopes.apps) {
            val reason = "本机应用搜索已关闭，未扫描应用和快捷方式。"
            return Scan(defaults, NativeAppSearchDiscovery.Scan(emptyList(), false, false),
                functionSummary = reason, staticShortcuts = NativeStaticShortcuts.Scan(warnings = listOf(reason)))
        }
        cancellation?.throwIfCanceled()
        val protocolScan = NativeAppSearchDiscovery.discover(context, cancellation)
        val internalSearches = standardSearches(protocolScan)
        val adapterLoad = runCatching { SearchAppAdapterRegistry.load(context) }
        val loaded = adapterLoad.getOrNull()
        val adapterWarning = loaded?.warning ?: adapterLoad.exceptionOrNull()?.let {
            "适配规则文件加载失败；没有覆盖原始数据：" +
                (it.message ?: it.javaClass.simpleName)
        }
        val templateCandidates = loaded?.adapters.orEmpty().map { spec ->
            cancellation?.throwIfCanceled()
            val probe = runCatching { SearchAppAdapterRegistry.probe(context, spec) }
                .getOrNull()
            val description = probe?.explanation ?: "协议查询失败，无法判断此设备是否支持"
            val origin = when (spec.evidence) {
                "official_app_uri" -> "官方 Android 搜索协议 · 待试运行"
                "official_web_url" -> "官方网页搜索格式 · App 接管待验证"
                "web_template_only" -> "网页搜索格式候选 · App 接管待验证"
                else -> "用户导入的公开链接 · 待设备验证"
            }
            Candidate(Entry("adapter:" + spec.id, spec.name,
                origin, spec.packageName + " " + spec.name,
                Kind.APP_SEARCH, urlTemplate = spec.urlTemplate,
                packageName = spec.packageName, adapterId = spec.id, referenceUrl = spec.referenceUrl),
                probe?.handlerFound == true,
                description + "；未经设备验证", testable = probe?.testable ?: true)
        }
        val enabledRules = savedRules.filter { it.enabled }
        val templates = appFunctions.filterNot { alreadyAdded(it, enabledRules) }.map {
            val probe = probeFunction(context, it)
            Candidate(it, probe.detected, probe.explanation, testable = probe.testable)
        }
        val launchers = runCatching { visibleLaunchers(context) }
        val visibleLaunchers = launchers.getOrDefault(emptyList())
        val installed = visibleLaunchers.take(120).map {
            Candidate(it, true, "系统公开的应用启动 Activity")
        }
        cancellation?.throwIfCanceled()
        val statics = NativeStaticShortcuts.scan(context, cancellation)
        val staticEntries = statics.candidates.map { candidate ->
            val ref = candidate.ref
            Candidate(Entry("static:" + ref.key, ref.label,
                "应用静态声明 · ${ref.appLabel} · ${candidate.steps} 步 Intent",
                "${ref.appLabel} ${ref.owner} ${ref.shortcutId}", Kind.APP_FUNCTION,
                packageName = ref.owner, targetClass = ref.launcher, staticRef = ref),
                candidate.runnable, candidate.problem ?: "普通模式可试运行；无需助手、Launcher 或 Root")
        }
        // Each source has a different permission and failure boundary. A denied
        // launcher role must never hide app-owned pickers or previously saved actions.
        val pickerScan = runCatching { NativeShortcutPicker.discover(context) }
        val publicScan = runCatching { SearchPublicAppActions.discover(context) }
        val pickedScan = runCatching { NativePickedShortcutStore.load(context) }
        val shortcutScan = runCatching { NativeShortcutSearch.snapshot(context, cancellation) }
            .getOrElse { NativeShortcutSearch.Snapshot(emptyList(), "query_failed") }
        cancellation?.throwIfCanceled()
        val providers = pickerScan.getOrDefault(emptyList())
        val picked = pickedScan.getOrDefault(emptyList())
        val publicActions = publicScan.getOrDefault(emptyList())
        val appNames = visibleLaunchers.associate { it.packageName.orEmpty() to it.title }.toMutableMap()
        publicActions.forEach { appNames[it.packageName] = it.appLabel }
        val actionOwners = providers.map { it.packageName } + shortcutScan.entries.map { it.packageName } +
            picked.map { it.owner } + savedRules.filter { it.enabled &&
                it.actionType in setOf("deepLink", "activity") }.mapNotNull { it.packageName }
        val pm = context.packageManager
        for (owner in actionOwners.toSet() - appNames.keys) {
            @Suppress("DEPRECATION")
            val name = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(owner, 0)).toString() }
                .getOrNull()?.filterNot(Char::isISOControl)?.trim()?.take(80)
            if (!name.isNullOrBlank()) appNames[owner] = name
        }
        val unsavedPublicActions = publicActions.filterNot { SearchPublicAppActions.isSaved(it, picked) }
        val device = deviceFunctions(appNames, providers, shortcutScan.entries, picked, savedRules,
            visibleLaunchers, unsavedPublicActions)
        val functionSummary = buildString {
            append("公开功能 ").append(publicActions.size).append(" 个，应用选择器 ")
            append(providers.size).append(" 个，系统快捷方式 ")
            append(shortcutScan.entries.size).append(" 个，已保存功能 ")
            append(device.count { it.entry.key.startsWith("picked:") || it.entry.key.startsWith("configured:") })
            append(" 个。内置链接候选 ").append(templates.size).append(" 个，需试运行。")
            when (shortcutScan.status) {
                "host_permission_required" -> append(" 当前桌面未授予系统快捷方式访问资格。")
                "unsupported" -> append(" 此 Android 版本不提供系统快捷方式查询。")
                "query_failed" -> append(" 系统快捷方式查询失败。")
            }
            if (pickerScan.isFailure) append(" 应用选择器查询失败。")
            if (publicScan.isFailure) append(" 公开功能查询失败。")
            if (pickedScan.isFailure) append(" 已选快捷方式读取失败，原记录保留。")
            if (launchers.isFailure) append(" 应用启动器列表读取失败。")
            append(" 应用未公开的内部功能无法自动列出。")
        }
        val installedPackages = visibleLaunchers.mapNotNull { it.packageName }.toSet()
        val publicSearchPackages = protocolScan.endpoints.map { it.packageName }.toSet() +
            templateCandidates.filter { it.detected }.mapNotNull { it.entry.packageName }
        return Scan(defaults + internalSearches + templateCandidates + combineDeviceEntries(staticEntries, device) + templates + installed,
            protocolScan, adapterWarning, templateCandidates.size,
            templateCandidates.count { it.detected },
            installedPackages.size, installedPackages.count { it in publicSearchPackages }, functionSummary, statics,
            runCatching { NativeSystemShortcutStore.load(context) }.getOrNull())
    }
}
