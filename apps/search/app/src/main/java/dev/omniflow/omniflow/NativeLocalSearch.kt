package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.icu.text.Transliterator
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import android.os.CancellationSignal
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.provider.Settings
import android.widget.Toast
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone

/**
 * Local search for the one native Router UI.
 *
 * Search and public app preparation run on worker threads. They never silently request
 * permissions, index personal data, call Flutter, or initialize WebView.
 * The existing Flutter settings page explicitly requests optional permissions.
 */
object NativeLocalSearch {
    data class Item(
        val kind: String,
        val title: String,
        val subtitle: String,
        val packageName: String? = null,
        val componentName: String? = null,
        val id: Long? = null,
        val contentId: String? = null,
        val todoId: String? = null,
        val matchType: String? = null,
        val rank: Int = 100,
        val shortcutId: String? = null,
        val settingId: String? = null,
        val copyText: String? = null,
        val lookupKey: String? = null,
        val routeRuleId: String? = null
    ) {
        // Keep the public constructor/copy descriptors unchanged. Only the
        // native result factory binds this extra selection identity; copies
        // without that binding must be searched again before dispatch.
        internal var configuredRouteMode: String? = null
            private set
        internal var configuredRule: NativeRouteStore.Rule? = null
            private set
        internal fun bindConfiguredRoute(rule: NativeRouteStore.Rule): Item {
            check(kind == "configured_shortcut" && configuredRouteMode == null)
            configuredRouteMode = rule.mode
            configuredRule = rule
            return this
        }
    }

    /** A public search destination, not a claim that the app contains matching content. */
    data class AppSearchEndpoint(val packageName: String, val className: String, val label: String)

    data class Result(
        val items: List<Item>,
        val contactsGranted: Boolean,
        val calendarGranted: Boolean,
        val appsDiscovered: Int = 0,
        val appsEnabled: Boolean = true,
        val appDiscoveryStatus: String = "not_searched",
        val contentIndexStatus: String = "disabled",
        val todoStatus: String = "disabled",
        val shortcutStatus: String = "not_searched",
        val shortcutsDiscovered: Int = 0,
        val contactsStatus: String = "not_searched",
        val calendarStatus: String = "not_searched",
        val configuredShortcutsStatus: String = "not_searched",
        val pickedShortcutStatus: String = "not_searched",
        val appSearchEndpoints: List<AppSearchEndpoint> = emptyList(),
        val appSearchStatus: String = "not_searched"
    )

    /** Do not scan contacts, calendars or launcher apps for long text and URLs. */
    fun shouldSearchLocal(input: String): Boolean {
        val text = input.trim()
        if (text.isEmpty() || text.length > 80) return false
        if (NativeSearchUtilities.looksLikeCalculation(text)) return true
        val lower = text.lowercase()
        if ("://" in lower || lower.startsWith("www.") ||
            lower.startsWith("mailto:") || lower.startsWith("tel:")) return false
        if (!text.any(Char::isWhitespace) && ('/' in text || ('@' in text && '.' in text)))
            return false
        return true
    }

    private data class LauncherEntry(
        val packageName: String, val label: String, val componentName: String?,
        val reading: String?
    )
    private data class LauncherSnapshot(
        val loadedAtMs: Long, val items: List<LauncherEntry>, val status: String,
        val identity: String = "", val generation: Long = 0L, val truncated: Boolean = false,
        val readingsReady: Boolean = false, val locale: String = ""
    )
    private const val LAUNCHER_TTL_MS = 60000L
    @Volatile private var launcherSnapshot: LauncherSnapshot? = null
    private val launcherGeneration = AtomicLong()
    private val readingCache = SearchPreparedTextCache<String, String?>(1024)

    private fun launcherIdentity(context: Context): String =
        "${Process.myUid()}:${context.packageName}:${context.applicationInfo.dataDir}"

    private fun launcherLocale(context: Context): String = context.resources.configuration.locales.toLanguageTags()

    /** UI/query guard for hard invalidation only. A soft TTL refresh does not revoke usable
     * public candidates. This reads no PackageManager, provider, preferences or discovery lock. */
    internal fun appDirectoryToken(context: Context): String =
        "${launcherIdentity(context)}|${launcherLocale(context)}|${launcherGeneration.get()}"

    /** A TTL is a refresh request, not a hard invalidation. Queries never acquire the discovery
     * lock, touch PackageManager or start ICU. Package/user/locale changes cannot reuse old rows. */
    private fun cachedLauncherNames(context: Context): LauncherSnapshot? {
        val snapshot = launcherSnapshot ?: return null
        return snapshot.takeIf { it.generation == launcherGeneration.get() &&
            it.identity == launcherIdentity(context) && it.locale == launcherLocale(context) }
    }

    private fun checkLauncherSnapshot(context: Context, snapshot: LauncherSnapshot) {
        if (snapshot.identity.isNotEmpty() && (snapshot.generation != launcherGeneration.get() ||
                snapshot.identity != launcherIdentity(context) || snapshot.locale != launcherLocale(context)))
            throw OperationCanceledException()
    }

    internal fun appNamesNeedRefresh(context: Context): Boolean {
        val snapshot = cachedLauncherNames(context) ?: return true
        return SystemClock.elapsedRealtime() - snapshot.loadedAtMs !in 0 until LAUNCHER_TTL_MS
    }

    /** The caller owns the bounded background lane and generation/session checks. */
    internal fun prepareAppNames(context: Context, cancellation: CancellationSignal) {
        check(Looper.myLooper() != Looper.getMainLooper()) { "应用目录必须在后台准备" }
        checkCancellation(cancellation)
        launcherNames(context, cancellation)
    }

    /** Explicit refresh/package-change hook. No binder calls, listeners or disk work on the caller. */
    fun invalidateCaches() {
        launcherGeneration.incrementAndGet()
        launcherSnapshot = null
        readingCache.clear()
        NativeShortcutSearch.invalidate()
        NativeAppSearchDiscovery.invalidate()
    }

    // ICU transliteration was exposed by Android API 29. Some ROMs omit the
    // Han-Latin ID; in that case native Han and package searches still work.
    // Creating the transformer and computing app readings never happens on the first Router frame.
    private val pinyin by lazy {
        if (Build.VERSION.SDK_INT < 29) null
        else {
            val ids = Collections.list(Transliterator.getAvailableIDs())
            if ("Han-Latin" in ids && "Latin-ASCII" in ids)
                Transliterator.getInstance("Han-Latin; Latin-ASCII")
            else null
        }
    }

    private class PhoneticReadException(cause: RuntimeException) :
        RuntimeException("拼音准备暂时失败，请重试", cause)

    /** Legacy optional reading callers may fall back to text, but a failed computation is never
     * memoized as an unavailable reading. The matching pipeline uses the strict form below. */
    internal fun reading(label: String): String? = try {
        readingForMatching(label)
    } catch (_: PhoneticReadException) { null }

    internal fun readingForMatching(label: String): String? = try {
        cachedReading(label)
    } catch (error: OperationCanceledException) { throw error }
    catch (error: java.util.concurrent.CancellationException) { throw error }
    catch (error: InterruptedException) {
        Thread.currentThread().interrupt()
        throw OperationCanceledException()
    } catch (error: RuntimeException) { throw PhoneticReadException(error) }

    private fun cachedReading(label: String): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        if (!label.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN })
            return null
        return readingCache.get(label, label.length) {
            val transformer = pinyin
            if (transformer == null) null else {
                synchronized(transformer) { transformer.transliterate(label) }
            }
        }
    }

    /** Scoped same-profile discovery; never request QUERY_ALL_PACKAGES. */
    private fun launcherApps(context: Context, cancellation: CancellationSignal?,
                             includePhonetics: Boolean = true): LauncherSnapshot {
        val names = launcherNames(context, cancellation)
        if (!includePhonetics || names.readingsReady) return names
        // Publish names before ICU is initialized. No launcher/cache lock is held while doing
        // transliteration, so another names-only query remains independent of a slow ICU call.
        val enriched = names.copy(items = names.items.map { entry ->
            checkCancellation(cancellation)
            entry.copy(reading = readingForMatching(entry.label))
        }, readingsReady = true)
        checkCancellation(cancellation)
        if (launcherGeneration.get() != names.generation || names.locale != launcherLocale(context))
            throw OperationCanceledException()
        if (launcherGeneration.get() == names.generation && launcherSnapshot === names)
            launcherSnapshot = enriched
        return enriched
    }

    private fun launcherNames(context: Context, cancellation: CancellationSignal?): LauncherSnapshot {
        val now = SystemClock.elapsedRealtime()
        val generation = launcherGeneration.get()
        val identity = launcherIdentity(context)
        val locale = launcherLocale(context)
        launcherSnapshot?.takeIf {
            it.identity == identity && it.locale == locale && it.generation == generation &&
                now - it.loadedAtMs in 0 until LAUNCHER_TTL_MS
        }?.let { return it }
        return synchronized(this) {
            launcherSnapshot?.takeIf {
                it.identity == identity && it.locale == locale && it.generation == generation &&
                    now - it.loadedAtMs in 0 until LAUNCHER_TTL_MS
            }?.let { return@synchronized it }
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val pm = context.packageManager
            val primary = runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(intent, 0)
                }
            }
            val entries = linkedMapOf<String, LauncherEntry>()
            var truncated = false
            for (entry in primary.getOrDefault(emptyList())) {
                checkCancellation(cancellation)
                val info = entry.activityInfo ?: continue
                val pkg = info.packageName
                if (!info.enabled || info.applicationInfo?.enabled == false) continue
                if (pkg == context.packageName || pkg in entries) continue
                if (entries.size >= 512) { truncated = true; break }
                val label = runCatching { entry.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } }
                    .getOrNull()?.take(200) ?: pkg
                entries.putIfAbsent(pkg, LauncherEntry(pkg, label,
                    ComponentName(pkg, info.name).flattenToString(), null))
            }
            var fallbackFailure: Throwable? = null
            if (entries.isEmpty()) {
                val fallback = runCatching {
                    val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE)
                        as? LauncherApps ?: error("LauncherApps service unavailable")
                    launcher.getActivityList(null, Process.myUserHandle())
                }
                fallbackFailure = fallback.exceptionOrNull()
                for (entry in fallback.getOrDefault(emptyList())) {
                    checkCancellation(cancellation)
                    val pkg = entry.componentName.packageName
                    if (!entry.applicationInfo.enabled) continue
                    if (pkg == context.packageName || pkg in entries) continue
                    if (entries.size >= 512) { truncated = true; break }
                    val label = runCatching { entry.label?.toString()?.takeIf { it.isNotBlank() } }
                        .getOrNull()?.take(200) ?: pkg
                    entries.putIfAbsent(pkg, LauncherEntry(pkg, label,
                        entry.componentName.flattenToString(), null))
                }
            }
            val status = when {
                entries.isNotEmpty() -> "available"
                primary.exceptionOrNull() is SecurityException ||
                    fallbackFailure is SecurityException -> "permission_denied"
                primary.isFailure && fallbackFailure != null -> "query_failed"
                else -> "empty"
            }
            checkCancellation(cancellation)
            if (launcherGeneration.get() != generation || locale != launcherLocale(context))
                throw OperationCanceledException()
            // A normal TTL refresh need not discard completed readings for unchanged names.
            // A hard invalidation/locale change never inherits them from the previous snapshot.
            val previous = cachedLauncherNames(context)?.takeIf { it.readingsReady }
            val previousEntries = previous?.items?.associateBy { it.packageName }.orEmpty()
            val readingsReady = previous != null && entries.values.all { entry ->
                previousEntries[entry.packageName]?.let {
                    it.label == entry.label && it.componentName == entry.componentName
                } == true
            }
            val rows = entries.values.map { entry -> if (readingsReady)
                entry.copy(reading = previousEntries.getValue(entry.packageName).reading) else entry }
            LauncherSnapshot(SystemClock.elapsedRealtime(), rows, status, identity, generation, truncated,
                readingsReady, locale)
                .also { launcherSnapshot = it }
        }
    }

    internal fun searchSpacedAppName(context: Context, query: String,
                                     cancellation: CancellationSignal): List<Item> {
        if (!NativeAppNameMatcher.isSpacedNameQuery(query)) return emptyList()
        checkCancellation(cancellation)
        return rankedApps(launcherApps(context, cancellation).items, query, reading(query), cancellation)
    }

    private fun rankedApps(apps: List<LauncherEntry>, term: String, queryReading: String?,
                           cancellation: CancellationSignal?): List<Item> {
        return apps.mapNotNull { app ->
            checkCancellation(cancellation)
            val rank = NativeAppNameMatcher.rank(term, app.label, app.packageName,
                app.reading, queryReading) ?: return@mapNotNull null
            rank to app
        }.sortedWith(compareBy<Pair<Int, LauncherEntry>>(
            { it.first }, { it.second.label.lowercase() }, { it.second.packageName }
        )).take(12).map { (rank, app) ->
            val match = when (rank) {
                0 -> "名称精确"; 1 -> "名称前缀"; 2 -> "名称包含"
                3 -> "包名精确"; 4 -> "全拼精确"; 5 -> "全拼前缀"
                6 -> "拼音首字母"; 7 -> "首字母前缀"; 8 -> "拼音包含"
                else -> "包名包含"
            }
            Item("app", app.label, "应用 · $match", packageName = app.packageName,
                componentName = app.componentName, matchType = match, rank = rank)
        }
    }

    private fun granted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun checkCancellation(cancellation: CancellationSignal?) {
        cancellation?.throwIfCanceled()
        if (Thread.currentThread().isInterrupted) throw OperationCanceledException()
    }

    fun search(context: Context, text: String,
               cancellation: CancellationSignal? = null,
               scopes: SearchScopes = SearchScopes()): Result {
        check(Looper.myLooper() != Looper.getMainLooper()) { "本机搜索必须在后台执行" }
        checkCancellation(cancellation)
        val term = text.trim()
        val contactsGranted = granted(context, Manifest.permission.READ_CONTACTS)
        val calendarGranted = granted(context, Manifest.permission.READ_CALENDAR)
        // A formula never causes personal-data providers or app discovery to run.
        if (NativeSearchUtilities.looksLikeCalculation(term)) {
            val answer = NativeSearchUtilities.calculate(term)
            return Result(if (answer == null) emptyList() else listOf(Item("calculator", answer,
                "$term · 点击复制结果", copyText = answer, rank = 0)),
                contactsGranted, calendarGranted, appsEnabled = scopes.apps)
        }
        if (!shouldSearchLocal(term)) return Result(emptyList(), contactsGranted, calendarGranted,
            appsEnabled = scopes.apps)

        val result = ArrayList<Item>(56)
        val appsSnapshot = if (scopes.apps) launcherApps(context, cancellation)
            else LauncherSnapshot(0L, emptyList(), "disabled")
        val apps = appsSnapshot.items
        checkCancellation(cancellation)
        val queryReading = reading(term)
        result += rankedApps(apps, term, queryReading, cancellation)
        val shortcuts = if (!scopes.apps) NativeShortcutSearch.Snapshot(emptyList(), "disabled")
            else if (!shortQueryAllowed(term)) NativeShortcutSearch.Snapshot(emptyList(), "short_query")
            else NativeShortcutSearch.snapshot(context, cancellation)
        val appNames = apps.associate { it.packageName to it.label }
        result += shortcuts.entries.mapNotNull { entry ->
            checkCancellation(cancellation)
            val parent = appNames[entry.packageName] ?: entry.packageName
            val rank = NativeAppNameMatcher.rank(term, entry.label, entry.packageName,
                reading(entry.label), queryReading)
                ?: NativeAppNameMatcher.rank(term, parent, entry.packageName, reading(parent), queryReading)
                ?: return@mapNotNull null
            val kind = if (entry.pinned) "已固定" else if (entry.dynamic) "动态" else "应用预设"
            Item("shortcut", entry.label, "$parent · $kind", packageName = entry.packageName,
                shortcutId = entry.id, rank = rank)
        }.sortedWith(compareBy<Item>({ it.rank }, { it.title })).take(8)

        var pickedStatus = if (scopes.apps) "empty" else "disabled"
        if (scopes.apps) {
            try {
                val picked = NativePickedShortcutStore.load(context)
                pickedStatus = if (picked.isEmpty()) "empty" else "available"
                result += pickedShortcuts(term, picked, queryReading, ::reading, appNames)
            } catch (error: OperationCanceledException) { throw error }
            catch (_: RuntimeException) { pickedStatus = "query_failed" }
        }
        var configuredStatus = if (scopes.apps) "available" else "disabled"
        if (scopes.apps) {
            try {
                val rules = NativeRouteStore.loadCached(context)
                result += configuredShortcuts(term, rules, queryReading, ::reading)
            } catch (error: OperationCanceledException) { throw error }
            catch (_: Exception) { configuredStatus = "query_failed" }
            result += NativeSearchUtilities.settings(term).map {
                Item("setting", it.title, "系统设置", settingId = it.id, rank = 20)
            }
        }
        checkCancellation(cancellation)

        // File Notes stay owned by the Notes module. Do not reopen the retired
        // Room index or scan the filesystem on every Router keystroke.
        val savedIndexStatus = "disabled"
        val todoStatus = "module_not_installed" // Standalone Todo IPC is deferred to P1.
        val contactState = providerState(scopes.contacts, contactsGranted, term)
        val calendarState = providerState(scopes.calendar, calendarGranted, term)
        val contactsStatus = if (contactState == "available") guardedProvider {
            searchContacts(context, term, cancellation, result)
        } else contactState
        checkCancellation(cancellation)
        val calendarStatus = if (calendarState == "available") guardedProvider {
            searchCalendar(context, term, cancellation, result)
        } else calendarState
        checkCancellation(cancellation)
        return Result(result.take(56), contactsGranted && contactsStatus != "permission_denied",
            calendarGranted && calendarStatus != "permission_denied",
            appsDiscovered = apps.size, appsEnabled = scopes.apps,
            appDiscoveryStatus = appsSnapshot.status, contentIndexStatus = savedIndexStatus,
            todoStatus = todoStatus, shortcutStatus = shortcuts.status,
            shortcutsDiscovered = shortcuts.entries.size, contactsStatus = contactsStatus,
            calendarStatus = calendarStatus, configuredShortcutsStatus = configuredStatus,
            pickedShortcutStatus = pickedStatus)
    }

    internal data class JointResult(val result: Result, val verifiedMatches: Set<Item>, val warnings: List<String>)

    internal enum class JointSource { ALL, FAST, FAST_NAMES, APPS_CACHED, SYSTEM_SHORTCUTS, CONTACTS, CALENDAR, APP_SEARCH }

    /** Discovery receives no query. Its own bounded lane must never delay local matches. */
    private fun searchAppEndpoints(context: Context, cancellation: CancellationSignal,
                                   scopes: SearchScopes): JointResult {
        var scan: NativeAppSearchDiscovery.Scan? = null
        val readStatus = if (!scopes.apps) "disabled" else guardedProvider {
            scan = NativeAppSearchDiscovery.snapshot(context, cancellation)
        }
        checkCancellation(cancellation)
        val status = if (readStatus != "available") readStatus else when {
            scan?.partial == true -> "partial"
            scan?.truncated == true -> "truncated"
            scan?.endpoints.isNullOrEmpty() -> "empty"
            else -> "available"
        }
        return JointResult(Result(emptyList(), granted(context, Manifest.permission.READ_CONTACTS),
            granted(context, Manifest.permission.READ_CALENDAR), appsEnabled = scopes.apps,
            appSearchEndpoints = scan?.endpoints.orEmpty().map {
                AppSearchEndpoint(it.packageName, it.className, it.label)
            }, appSearchStatus = status), emptySet(), emptyList())
    }

    /** Query each app/shortcut snapshot once, matching ALL terms before any display cap.
     * Personal Providers stay bounded and cancellable; no private index is constructed.
     */
    internal fun searchJoint(context: Context, text: String, cancellation: CancellationSignal,
                             scopes: SearchScopes, source: JointSource = JointSource.ALL): JointResult {
        check(Looper.myLooper() != Looper.getMainLooper()) { "本机搜索必须在后台执行" }
        checkCancellation(cancellation)
        if (source == JointSource.APP_SEARCH) return searchAppEndpoints(context, cancellation, scopes)
        val cachedAppsOnly = source == JointSource.APPS_CACHED
        if (NativeSearchUtilities.looksLikeCalculation(text) || !shouldSearchLocal(text)) {
            if (cachedAppsOnly) return JointResult(Result(emptyList(), false, false,
                appsEnabled = scopes.apps, appDiscoveryStatus = if (scopes.apps) "not_searched" else "disabled"),
                emptySet(), emptyList())
            return JointResult(search(context, text, cancellation, scopes), emptySet(), emptyList())
        }
        val plan = SearchCandidatePolicy.plan(text)
        val fast = source in setOf(JointSource.ALL, JointSource.FAST, JointSource.FAST_NAMES)
        val cachedApps = source == JointSource.FAST_NAMES || cachedAppsOnly
        val includePhonetics = !cachedApps
        val systemShortcuts = source in setOf(JointSource.ALL, JointSource.SYSTEM_SHORTCUTS)
        val contacts = source in setOf(JointSource.ALL, JointSource.CONTACTS)
        val calendar = source in setOf(JointSource.ALL, JointSource.CALENDAR)
        val warnings = linkedSetOf<String>()
        val items = ArrayList<Item>()
        val verified = HashSet<Item>()
        // A read-only query may use completed snapshot readings, but a miss must never
        // initialize ICU. This includes the query text itself and secondary shortcut labels.
        val readings = SearchTranscriptionMemo { value -> if (includePhonetics) readingForMatching(value) else null }
        fun transcribe(value: String): String? {
            checkCancellation(cancellation)
            return readings.read(value)
        }
        fun score(fields: List<String>, label: String, pkg: String, allowFullName: Boolean = false,
                  secondary: String? = null): Int? = SearchCandidatePolicy.rank(plan, fields, { term ->
            NativeAppNameMatcher.rank(term, label, pkg, transcribe(label), transcribe(term))
                ?: secondary?.let { NativeAppNameMatcher.rank(term, it, pkg, transcribe(it), transcribe(term)) }
        }, {
            if (allowFullName && NativeAppNameMatcher.isSpacedNameQuery(text))
                NativeAppNameMatcher.rank(text, label, pkg, transcribe(label), transcribe(text)) else null
        })
        fun append(label: String, values: List<Item>) {
            // Input lists themselves are bounded by their owners; cap only after joint matching.
            val selected = SearchCandidatePolicy.select(values, { it.rank },
                compareBy<Item>({ SearchQueryBatchPolicy.fold(it.title) }, { it.packageName.orEmpty() },
                    { it.shortcutId.orEmpty() }, { it.routeRuleId.orEmpty() }),
                checkCancelled = { checkCancellation(cancellation) })
            if (selected.truncated) warnings += "$label 匹配候选超过上限，结果可能不完整"
            items += selected.items; verified += selected.items
        }
        var appsSnapshot = LauncherSnapshot(0L, emptyList(), "disabled")
        val appStatus = if (!fast && !cachedAppsOnly) "not_searched" else if (!scopes.apps) "disabled" else guardedProvider {
            appsSnapshot = if (cachedApps) cachedLauncherNames(context)
                ?: LauncherSnapshot(0L, emptyList(), "pending")
                else launcherApps(context, cancellation, includePhonetics)
            // A names-only snapshot has not tried ICU; do not mistake its nulls for confirmed
            // unavailable readings. Completed phonetic snapshots reuse confirmed nulls too.
            if (appsSnapshot.readingsReady) appsSnapshot.items.forEach { readings.seed(it.label, it.reading) }
            if (appsSnapshot.truncated) warnings += "可见应用枚举达到512项上限，结果可能不完整"
            append("应用", appsSnapshot.items.mapNotNull { entry ->
                checkCancellation(cancellation)
                val rank = score(listOf(entry.label, entry.packageName), entry.label, entry.packageName,
                    allowFullName = true) ?: return@mapNotNull null
                Item("app", entry.label, "应用 · 联合匹配", packageName = entry.packageName,
                    componentName = entry.componentName, rank = rank)
            })
        }
        if (cachedAppsOnly) {
            checkCancellation(cancellation)
            checkLauncherSnapshot(context, appsSnapshot)
            return JointResult(Result(items, false, false, appsSnapshot.items.size, scopes.apps,
                appDiscoveryStatus = if (appStatus == "available") appsSnapshot.status else appStatus),
                verified, warnings.toList())
        }
        // Slow lanes start after FAST has published. Reading an existing public snapshot needs
        // no PackageManager call or launcher lock, even when that source later stalls.
        val knownSnapshot = if (fast) appsSnapshot else cachedLauncherNames(context)
        val knownApps = knownSnapshot?.items.orEmpty()
        if (knownSnapshot?.readingsReady == true) knownApps.forEach { readings.seed(it.label, it.reading) }
        val appNames = knownApps.associate { it.packageName to it.label }
        var shortcuts = NativeShortcutSearch.Snapshot(emptyList(), "disabled")
        val shortcutReadStatus = if (!systemShortcuts) "not_searched" else if (!scopes.apps) "disabled" else if (!plan.terms.any(::shortQueryAllowed))
            "short_query" else guardedProvider {
            shortcuts = NativeShortcutSearch.snapshot(context, cancellation)
            if (shortcuts.truncated) warnings += "系统快捷方式快照已截断，结果可能不完整"
            append("系统快捷方式", shortcuts.entries.mapNotNull { entry ->
                checkCancellation(cancellation)
                val parent = appNames[entry.packageName] ?: entry.packageName
                val rank = score(listOf(entry.label, parent, entry.packageName), entry.label, entry.packageName,
                    secondary = parent) ?: return@mapNotNull null
                val label = if (entry.pinned) "已固定" else if (entry.dynamic) "动态" else "应用预设"
                Item("shortcut", entry.label, "$parent · $label", packageName = entry.packageName,
                    shortcutId = entry.id, rank = rank)
            })
        }
        val pickedStatus = if (!fast) "not_searched" else if (!scopes.apps) "disabled" else guardedProvider {
            append("创建器入口", NativePickedShortcutStore.load(context).mapNotNull { entry ->
                checkCancellation(cancellation)
                val parent = appNames[entry.owner] ?: entry.owner
                val rank = score(listOf(entry.label, parent, entry.owner), entry.label, entry.owner,
                    secondary = parent) ?: return@mapNotNull null
                Item("picked_shortcut", entry.label, "已选择的快捷方式 · $parent", packageName = entry.owner,
                    shortcutId = entry.id, rank = rank)
            })
        }
        val configuredStatus = if (!fast) "not_searched" else if (!scopes.apps) "disabled" else guardedProvider {
            append("自定义入口", NativeRouteStore.loadCached(context).filter(::isConfiguredShortcut).mapNotNull { rule ->
                checkCancellation(cancellation)
                val fields = listOf(rule.name, rule.packageName.orEmpty(), rule.alias) +
                    SearchEntryCatalog.commonSearchFields(rule)
                val rank = score(fields, rule.name,
                    rule.packageName.orEmpty(), secondary = rule.alias.takeIf { it.isNotBlank() }) ?: return@mapNotNull null
                Item("configured_shortcut", rule.name, configuredSubtitle(rule),
                    packageName = rule.packageName, componentName = rule.targetClass,
                    routeRuleId = rule.id, rank = rank).bindConfiguredRoute(rule)
            })
        }
        if (fast && scopes.apps) {
            val state = guardedProvider {
                val perTerm = plan.terms.map { term ->
                    checkCancellation(cancellation); NativeSearchUtilities.settings(term)
                }
                val ids = perTerm.map { rows -> rows.map { it.id }.toSet() }.reduce { a, b -> a intersect b }
                val settings = perTerm.flatten().distinctBy { it.id }.filter { it.id in ids }
                val matched = settings.map { Item("setting", it.title, "系统设置", settingId = it.id, rank = 5) }
                items += matched; verified += matched // Preserve real settings aliases, not synthetic display words.
            }
            if (state != "available") warnings += "系统设置候选查询失败，其他来源仍保留"
        }

        // Each contact term is a bounded server-filtered query. A shared row budget includes duplicates.
        var contactsGranted = granted(context, Manifest.permission.READ_CONTACTS)
        var calendarGranted = granted(context, Manifest.permission.READ_CALENDAR)
        val contactRows = ArrayList<Item>()
        val contactsBudget = SearchCandidatePolicy.RowBudget(SearchCandidatePolicy.CONTACT_ROWS_PER_QUERY)
        val contactStates = if (!contacts) listOf("not_searched") else plan.terms.map { term ->
            checkCancellation(cancellation)
            val state = providerState(scopes.contacts, contactsGranted, term)
            if (state != "available") state else if (contactsBudget.remaining == 0) {
                warnings += "联系人读取达到本次总上限，部分关键词尚未查询"; "truncated"
            } else guardedProvider {
                val part = ArrayList<Item>()
                searchContacts(context, term, cancellation, part, limit = 128,
                    scanLimit = SearchCandidatePolicy.CONTACT_ROWS_PER_REQUEST, budget = contactsBudget,
                    warn = { warnings += it })
                contactRows += part
            }.also { if (it == "permission_denied") contactsGranted = false }
        }
        val contactStatus = SearchQueryBatchPolicy.mergeStatus(contactStates)
        contactsGranted = contactsGranted && granted(context, Manifest.permission.READ_CONTACTS)
        if (contactsGranted && contactStatus != "permission_denied") items += contactRows
        val calendarRows = ArrayList<Item>()
        val calendarState = if (!calendar) "not_searched" else providerState(scopes.calendar, calendarGranted, text)
        val calendarStatus = if (calendarState != "available") calendarState else guardedProvider {
            searchCalendar(context, text, cancellation, calendarRows, terms = plan.terms,
                limit = SearchCandidatePolicy.CALENDAR_ROWS_PER_QUERY,
                scanLimit = SearchCandidatePolicy.CALENDAR_ROWS_PER_QUERY, warn = { warnings += it })
        }
        calendarGranted = calendarGranted && calendarStatus != "permission_denied" &&
            granted(context, Manifest.permission.READ_CALENDAR)
        if (calendarGranted) items += calendarRows
        checkCancellation(cancellation)
        if (fast) checkLauncherSnapshot(context, appsSnapshot)
        return JointResult(Result(items, contactsGranted, calendarGranted, appsSnapshot.items.size, scopes.apps,
            appDiscoveryStatus = if (appStatus == "available") appsSnapshot.status else appStatus,
            shortcutStatus = if (shortcutReadStatus == "available") shortcuts.status else shortcutReadStatus,
            shortcutsDiscovered = shortcuts.entries.size, pickedShortcutStatus = pickedStatus,
            configuredShortcutsStatus = configuredStatus,
            contactsStatus = if (!contactsGranted && scopes.contacts) "permission_denied" else contactStatus,
            calendarStatus = if (!calendarGranted && scopes.calendar) "permission_denied" else calendarStatus),
            verified, warnings.toList())
    }

    internal fun pickedShortcuts(term: String, entries: List<NativePickedShortcutStore.Entry>,
                                  queryReading: String? = null,
                                  transcribe: (String) -> String? = { null },
                                  appNames: Map<String, String> = emptyMap()): List<Item> =
        entries.asSequence().mapNotNull { item ->
            val appName = appNames[item.owner] ?: item.owner
            val rank = NativeAppNameMatcher.rank(term, item.label, item.owner,
                transcribe(item.label), queryReading)
                ?: NativeAppNameMatcher.rank(term, appName, item.owner,
                    transcribe(appName), queryReading)
                ?: return@mapNotNull null
            Item("picked_shortcut", item.label, "已选择的快捷方式 · " + appName,
                packageName = item.owner, shortcutId = item.id, rank = rank)
        }.sortedWith(compareBy<Item>({ it.rank }, { it.title })).take(8).toList()

    internal fun configuredShortcuts(term: String, rules: List<NativeRouteStore.Rule>,
                                     queryReading: String? = null,
                                     transcribe: (String) -> String? = { null }): List<Item> =
        rules.asSequence().filter { it.enabled && isConfiguredShortcut(it) }
            .mapNotNull { rule ->
                val rank = NativeAppNameMatcher.rank(term, rule.name, rule.packageName.orEmpty(),
                    transcribe(rule.name), queryReading)
                    ?: rule.alias.takeIf { it.isNotEmpty() }?.let {
                        NativeAppNameMatcher.rank(term, it, "")
                    } ?: 9.takeIf {
                        val query = SearchQueryBatchPolicy.fold(term)
                        query.isNotBlank() && SearchEntryCatalog.commonSearchFields(rule).any { field ->
                            query in SearchQueryBatchPolicy.fold(field)
                        }
                    } ?: return@mapNotNull null
                Item("configured_shortcut", rule.name, configuredSubtitle(rule),
                    packageName = rule.packageName, componentName = rule.targetClass,
                    routeRuleId = rule.id, rank = rank).bindConfiguredRoute(rule)
            }.sortedWith(compareBy<Item>({ it.rank }, { it.title })).take(8).toList()

    internal fun shortQueryAllowed(query: String): Boolean =
        query.length >= 2 || query.any {
            Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN
        }

    internal fun providerState(enabled: Boolean, permission: Boolean, query: String): String = when {
        !enabled -> "disabled"
        !permission -> "permission_denied"
        !shortQueryAllowed(query) -> "short_query"
        else -> "available"
    }

    private inline fun guardedProvider(block: () -> Unit): String = try {
        block(); "available"
    } catch (error: OperationCanceledException) { throw error }
    catch (error: java.util.concurrent.CancellationException) { throw error }
    catch (error: PhoneticReadException) { throw error }
    catch (_: SecurityException) { "permission_denied" }
    catch (_: RuntimeException) { "query_failed" }

    private fun searchContacts(context: Context, term: String, cancellation: CancellationSignal?,
                               output: MutableList<Item>, limit: Int = 8, scanLimit: Int = 32,
                               budget: SearchCandidatePolicy.RowBudget? = null,
                               warn: (String) -> Unit = {}) {
        val found = linkedMapOf<Long, Item>()
        val phoneEvidence = ArrayList<Item>()
        if (budget?.remaining == 0) { warn("联系人候选读取达到本次总上限，结果可能不完整"); return }
        val nameUri = ContactsContract.Contacts.CONTENT_FILTER_URI.buildUpon().appendPath(term)
            .appendQueryParameter(ContactsContract.DIRECTORY_PARAM_KEY, "0")
            .appendQueryParameter("limit", if (budget == null) "12" else (scanLimit + 1).toString()).build()
        // Query names first: the Phone table can contain several rows per contact
        // and would otherwise displace matching contacts without phone numbers.
        context.contentResolver.query(nameUri,
            arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY, ContactsContract.Contacts.LOOKUP_KEY),
            null, null, null, cancellation)?.use { cursor ->
            var scanned = 0
            while (found.size < limit && scanned < scanLimit && budget?.remaining != 0 && cursor.moveToNext()) {
                scanned++; budget?.consume()
                checkCancellation(cancellation)
                val id = cursor.getLong(0)
                if (id <= 0) continue
                val title = cursor.getString(1)?.takeIf { it.isNotBlank() }?.take(200) ?: continue
                found.putIfAbsent(id, Item("contact", title, "联系人", id = id,
                    lookupKey = cursor.getString(2),
                    rank = NativeAppNameMatcher.rank(term, title, "") ?: 10))
            }
            if (budget != null && (scanned >= scanLimit || found.size >= limit || budget.remaining == 0))
                warn("联系人候选读取达到上限，结果可能不完整")
        } ?: throw IllegalStateException("Contact provider unavailable")
        if ((found.size < limit || budget != null) && budget?.remaining != 0) {
            val phoneUri = Phone.CONTENT_FILTER_URI.buildUpon().appendPath(term)
                .appendQueryParameter(ContactsContract.DIRECTORY_PARAM_KEY, "0")
                .appendQueryParameter("limit", if (budget == null) "12" else (scanLimit + 1).toString()).build()
            try {
                context.contentResolver.query(phoneUri,
                    arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.LOOKUP_KEY),
                    null, null, null, cancellation)?.use { cursor ->
                var scanned = 0
                while (found.size < limit && scanned < scanLimit && budget?.remaining != 0 && cursor.moveToNext()) {
                scanned++; budget?.consume()
                    checkCancellation(cancellation)
                    val id = cursor.getLong(0)
                    if (id <= 0) continue
                    val title = cursor.getString(1)?.takeIf { it.isNotBlank() }?.take(200) ?: continue
                    val item = Item("contact", title,
                        cursor.getString(2)?.take(80)?.let { "联系人 · $it" } ?: "联系人",
                        id = id, lookupKey = cursor.getString(3),
                        rank = NativeAppNameMatcher.rank(term, title, "") ?: 10)
                    found.putIfAbsent(id, item)
                    if (budget != null) phoneEvidence += item
                }
                if (budget != null && (scanned >= scanLimit || found.size >= limit || budget.remaining == 0))
                    warn("联系人号码候选读取达到上限，结果可能不完整")
                } ?: if (found.isEmpty()) {
                    throw IllegalStateException("Phone provider unavailable")
                } else Unit
            } catch (error: OperationCanceledException) { throw error }
            catch (error: SecurityException) { throw error }
            catch (error: RuntimeException) {
                if (found.isEmpty()) throw error
                if (budget != null) warn("联系人号码查询失败，已保留姓名结果；匹配可能不完整")
            }
        }
        // Some OEM filter providers only index name prefixes. On an explicit Han
        // query, run a bounded server-side substring selection as a fallback.
        // This does not read the whole address book or maintain an index.
        if (found.size < limit && budget?.remaining != 0 && term.any {
                Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN
            }) {
            try {
                val selection = ContactsContract.Contacts.DISPLAY_NAME_PRIMARY + " LIKE ? ESCAPE '\\'"
                context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
                    arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY, ContactsContract.Contacts.LOOKUP_KEY),
                    selection, arrayOf("%" + escapedLike(term) + "%"), null, cancellation)?.use { cursor ->
                    var scanned = 0
                    while (found.size < limit && scanned < scanLimit && budget?.remaining != 0 && cursor.moveToNext()) {
                scanned++; budget?.consume()
                        checkCancellation(cancellation)
                        val id = cursor.getLong(0)
                        if (id <= 0) continue
                        val title = cursor.getString(1)?.takeIf { it.isNotBlank() }?.take(200) ?: continue
                        found.putIfAbsent(id, Item("contact", title, "联系人", id = id,
                            lookupKey = cursor.getString(2),
                            rank = NativeAppNameMatcher.rank(term, title, "") ?: 10))
                    }
                    if (budget != null && (scanned >= scanLimit || found.size >= limit || budget.remaining == 0))
                        warn("联系人补充候选读取达到上限，结果可能不完整")
                } ?: if (budget != null) warn("联系人补充查询未返回游标，结果可能不完整") else Unit
            } catch (error: OperationCanceledException) { throw error }
            catch (error: SecurityException) { throw error }
            catch (_: RuntimeException) {
                // Optional OEM fallback failed; preserve valid primary results.
                if (budget != null) warn("联系人补充查询失败，已保留其他结果")
            }
        }
        output.addAll(found.values.sortedWith(compareBy<Item>({ it.rank }, { it.title })).take(limit))
        output.addAll(phoneEvidence) // Query-local evidence, never persisted or shared across contacts.
    }

    internal fun escapedLike(term: String): String = term.replace("\\", "\\\\")
        .replace("%", "\\%").replace("_", "\\_")

    private fun searchCalendar(context: Context, term: String, cancellation: CancellationSignal?,
                               output: MutableList<Item>, terms: List<String> = listOf(term),
                               limit: Int = 8, scanLimit: Int = 32, warn: (String) -> Unit = {}) {
        val selection = SearchCandidatePolicy.titleSelection(CalendarContract.Events.TITLE, terms)
        context.contentResolver.query(CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events._ID, CalendarContract.Events.TITLE),
            "(${selection.sql}) AND ${CalendarContract.Events.DELETED} = 0",
            selection.args.toTypedArray(),
            "${CalendarContract.Events.DTSTART} DESC, ${CalendarContract.Events._ID} ASC", cancellation)?.use { cursor ->
            var count = 0
            var scanned = 0
            while (count < limit && scanned < scanLimit && cursor.moveToNext()) {
                scanned++
                checkCancellation(cancellation)
                val title = cursor.getString(1)?.takeIf { it.isNotBlank() }?.take(200) ?: continue
                output.add(Item("calendar", title, "日历事件", id = cursor.getLong(0)))
                count++
            }
            if (count >= limit || scanned >= scanLimit) warn("日程候选读取达到上限，结果可能不完整")
        } ?: throw IllegalStateException("Calendar provider unavailable")
    }

    internal fun isConfiguredShortcut(rule: NativeRouteStore.Rule): Boolean =
        SearchSourcePolicy.isConfiguredShortcut(rule.actionType, rule.entryType)

    private fun configuredSubtitle(rule: NativeRouteStore.Rule): String =
        (if (rule.manualSearchPage) rule.searchPageLabel else "已配置入口") + " · " + rule.packageName.orEmpty()

    internal fun configuredRoute(rules: List<NativeRouteStore.Rule>, selected: Item, query: String = ""): NativeRouteStore.Resolved {
        val rule = rules.firstOrNull { it.id == selected.routeRuleId && it.enabled && isConfiguredShortcut(it) }
            ?: throw IllegalArgumentException("此快捷入口已修改或停用，请重新搜索")
        require(selected.kind == "configured_shortcut" && rule.packageName == selected.packageName &&
            rule.targetClass == selected.componentName && rule.mode == selected.configuredRouteMode &&
            rule == selected.configuredRule) {
            "此快捷入口的目标已改变，请重新搜索"
        }
        require(rule.mode == "specifiedApp" && !rule.packageName.isNullOrBlank()) {
            "快捷入口缺少有效的目标应用"
        }
        NativeRouteStore.validateAll(listOf(rule))
        return NativeRouteStore.resolve(query, rule, rules, false)
    }

    /** Revalidate user-configured routes on a worker; Android handoff and receipt stay on main. */
    fun openAsync(activity: Activity, item: Item, completed: (kotlin.Result<Unit>) -> Unit) =
        openInSession(activity, item, { SearchShortcutHost.isVisible(activity) }, completed)

    /** The caller's resumed-session/hidden-preference guard must survive async adapter handoffs.
     * Evaluate Activity state only on the UI thread, immediately before every actual dispatch.
     */
    internal fun openInSession(activity: Activity, item: Item, currentSession: () -> Boolean,
                               completed: (kotlin.Result<Unit>) -> Unit) {
        val valid = { currentSession() && !activity.isFinishing && !activity.isDestroyed &&
            SearchShortcutHost.isVisible(activity) }
        if (!valid()) {
            completed(kotlin.Result.failure(IllegalStateException("页面或应用偏好已改变，未执行入口")))
            return
        }
        if (item.kind == "picked_shortcut") {
            val main = Handler(Looper.getMainLooper())
            val app = activity.applicationContext
            val job = SearchAsyncWorker.submit {
                val result = runCatching {
                    NativePickedShortcutStore.resolve(app, item.shortcutId.orEmpty(),
                        item.title, item.packageName.orEmpty())
                }
                main.post {
                    if (!valid()) {
                        completed(kotlin.Result.failure(IllegalStateException("页面或应用偏好已改变，未执行入口")))
                    } else completed(result.fold({ target -> runCatching {
                        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        activity.startActivity(target)
                    } }, { kotlin.Result.failure(it) }))
                }
            }
            if (job == null)
                completed(kotlin.Result.failure(IllegalStateException("快捷方式正在处理，请重试")))
            return
        }
        if (item.kind != "configured_shortcut") {
            completed(runCatching {
                require(valid()) { "页面或应用偏好已改变，未执行入口" }
                open(activity, item)
            })
            return
        }
        openConfiguredInSession(activity, item, "", currentSession = valid, completed = completed)
    }

    private fun requestShortcutQuery(activity: Activity, item: Item, currentSession: () -> Boolean,
                                     completed: (kotlin.Result<Unit>) -> Unit): android.app.Dialog {
        val input = android.widget.EditText(activity).apply {
            hint = "输入本次打开所需的关键词"
            setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(4096))
        }
        val prompt = android.app.AlertDialog.Builder(activity)
            .setTitle(item.title).setView(input)
            .setPositiveButton("打开", null)
            .setNegativeButton("取消") { dialog, _ -> dialog.cancel() }
            .setOnCancelListener { completed(kotlin.Result.failure(IllegalStateException("已取消打开快捷入口"))) }
            .create()
        prompt.setOnShowListener {
            prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!currentSession()) {
                    prompt.dismiss(); completed(kotlin.Result.failure(IllegalStateException("页面或应用偏好已改变，请重新选择")))
                    return@setOnClickListener
                }
                val query = input.text.toString().trim()
                if (query.isEmpty()) input.error = "请输入关键词" else {
                    prompt.dismiss()
                    openConfiguredInSession(activity, item, query, currentSession = currentSession, completed = completed)
                }
            }
        }
        prompt.show()
        return prompt
    }

    // Preserve the existing internal call descriptor for unaffected management/catalog callers.
    internal fun openConfigured(activity: Activity, item: Item, query: String,
                                onPrompt: (android.app.Dialog) -> Unit = {}, completed: (kotlin.Result<Unit>) -> Unit) =
        openConfiguredInSession(activity, item, query, { true }, onPrompt, completed)

    internal fun openConfiguredInSession(activity: Activity, item: Item, query: String,
                                currentSession: () -> Boolean,
                                onPrompt: (android.app.Dialog) -> Unit = {}, completed: (kotlin.Result<Unit>) -> Unit) {
        if (!currentSession()) {
            completed(kotlin.Result.failure(IllegalStateException("页面或应用偏好已改变，请重新选择"))); return
        }
        if (item.configuredRule?.needsShortcutInput == true && query.isBlank()) {
            onPrompt(requestShortcutQuery(activity, item, currentSession, completed))
            return
        }
        val main = Handler(Looper.getMainLooper())
        val app = activity.applicationContext
        val job = SearchAsyncWorker.submit {
            val prepared = runCatching { configuredRoute(NativeRouteStore.loadCached(app), item, query) }
            main.post {
                if (!currentSession() || activity.isFinishing || activity.isDestroyed) {
                    completed(kotlin.Result.failure(IllegalStateException("搜索页面已关闭")))
                } else prepared.fold({ route ->
                    if (route.rule.advancedAction) NativeRouteDispatch.executeAdvancedInSession(activity, route,
                        currentSession) { result -> completed(result.map { Unit }) }
                    else completed(runCatching {
                        NativeRouteDispatch.executeInSession(activity, route, currentSession) { error("快捷入口不是浏览器规则") }
                    })
                }, { completed(kotlin.Result.failure(it)) })
            }
        }
        if (job == null) completed(kotlin.Result.failure(IllegalStateException("操作繁忙，请稍后重试")))
    }

    fun open(activity: Activity, item: Item) {
        val target = when (item.kind) {
            "configured_shortcut" -> {
                // Preserve the old synchronous ABI used by the Browser ZIP.
                openAsync(activity, item) { outcome -> outcome.onFailure {
                    Toast.makeText(activity, "快捷入口未能打开，请检查配置", Toast.LENGTH_SHORT).show()
                } }
                return
            }
            "shortcut" -> {
                NativeShortcutSearch.open(activity, item.packageName.orEmpty(), item.shortcutId.orEmpty())
                return
            }
            "picked_shortcut" -> throw IllegalArgumentException(
                "请通过 Search 安全验证后打开已选快捷方式")
            "calculator" -> {
                val text = item.copyText?.takeIf { it.length <= 64 && it.matches(Regex("-?[0-9]+(\\.[0-9]+)?")) }
                    ?: throw IllegalArgumentException("计算结果无效")
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("计算结果", text))
                if (Build.VERSION.SDK_INT < 33) Toast.makeText(activity, "已复制计算结果", Toast.LENGTH_SHORT).show()
                return
            }
            "setting" -> {
                val setting = NativeSearchUtilities.settingIntent(item.settingId.orEmpty())
                if (setting.resolveActivity(activity.packageManager) == null) Intent(Settings.ACTION_SETTINGS) else setting
            }
            "app" -> {
                val pkg = item.packageName?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("应用缺少包名")
                activity.packageManager.getLaunchIntentForPackage(pkg) ?: run {
                    val component = item.componentName?.let(ComponentName::unflattenFromString)
                        ?.takeIf { it.packageName == pkg }
                        ?: throw IllegalArgumentException("应用未安装或没有可用启动入口")
                    val launcher = activity.getSystemService(Context.LAUNCHER_APPS_SERVICE)
                        as? LauncherApps
                        ?: throw IllegalArgumentException("系统无法打开此应用")
                    launcher.startMainActivity(component, Process.myUserHandle(), null, null)
                    return
                }
            }
            "content", "memo" -> throw IllegalArgumentException(
                "旧内容库入口已退出；请从文件笔记列表选择新笔记")
            "contact" -> {
                require(granted(activity, Manifest.permission.READ_CONTACTS)) {
                    "尚未获得联系人访问权限"
                }
                val id = item.id?.takeIf { it > 0 }
                    ?: throw IllegalArgumentException("联系人标识无效")
                Intent(
                    Intent.ACTION_VIEW,
                    item.lookupKey?.takeIf { it.isNotBlank() && it.length <= 1024 }?.let {
                        ContactsContract.Contacts.getLookupUri(id, it)
                    } ?: ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id)
                )
            }
            "calendar" -> {
                require(granted(activity, Manifest.permission.READ_CALENDAR)) {
                    "尚未获得日历访问权限"
                }
                val id = item.id?.takeIf { it > 0 }
                    ?: throw IllegalArgumentException("日历事件标识无效")
                Intent(
                    Intent.ACTION_VIEW,
                    ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
                )
            }
            else -> throw IllegalArgumentException("未知本机结果类型")
        }
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(target)
    }
}
