package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Only user-confirmed references are persisted. Installed APK resources remain authoritative.
 * Not included in portable route JSON; package/signature/version changes require a new test.
 */
internal object NativeStaticShortcutStore {
    private const val FILE = "search_static_shortcut_refs_v1"
    private const val KEY = "refs"
    private const val MAX_BYTES = 1024 * 1024
    private val decoded = SearchDecodedStoreCache<StaticShortcutPolicy.Ref>()
    @Volatile private var revision = 0L
    private val fields = setOf("owner", "launcher", "shortcutId", "fingerprint", "label", "appLabel", "iconResource")

    fun encodeRef(ref: StaticShortcutPolicy.Ref): String {
        require(StaticShortcutPolicy.validRef(ref)) { "静态快捷方式引用无效" }
        return JSONObject().put("owner", ref.owner).put("launcher", ref.launcher)
            .put("shortcutId", ref.shortcutId).put("fingerprint", ref.fingerprint)
            .put("label", ref.label).put("appLabel", ref.appLabel)
            .put("iconResource", ref.iconResource).toString()
    }
    fun decodeRef(raw: String): StaticShortcutPolicy.Ref {
        require(raw.length <= 8192) { "快捷方式引用过大" }
        val value = JSONObject(raw)
        require(value.keys().asSequence().toSet() == fields) { "快捷方式引用字段无效" }
        val ref = StaticShortcutPolicy.Ref(value.getString("owner"), value.getString("launcher"),
            value.getString("shortcutId"), value.getString("fingerprint"), value.getString("label"),
            value.getString("appLabel"), value.getInt("iconResource"))
        require(StaticShortcutPolicy.validRef(ref)) { "快捷方式引用内容无效" }
        return ref
    }
    fun decode(raw: String): List<StaticShortcutPolicy.Ref> {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "静态快捷方式配置过大，原数据未覆盖" }
        val root = JSONObject(raw)
        require(root.keys().asSequence().toSet() == setOf("schemaVersion", "entries") &&
            root.getInt("schemaVersion") == 1) { "静态快捷方式配置版本无效，原数据未覆盖" }
        val entries = root.getJSONArray("entries")
        require(entries.length() <= StaticShortcutPolicy.MAX_SELECTED) { "静态快捷方式配置超过上限" }
        val refs = (0 until entries.length()).map { decodeRef(entries.getJSONObject(it).toString()) }
        require(refs.distinctBy { it.key }.size == refs.size) { "静态快捷方式配置身份重复" }
        return refs
    }
    @Synchronized fun load(context: Context): List<StaticShortcutPolicy.Ref> {
        return readSnapshot(context).values
    }

    fun encode(refs: List<StaticShortcutPolicy.Ref>): String = JSONObject().put("schemaVersion", 1)
        .put("entries", JSONArray().apply { refs.forEach { put(JSONObject(encodeRef(it))) } })
        .toString().also { decode(it) }

    @Synchronized fun importReferences(context: Context, expected: List<StaticShortcutPolicy.Ref>,
                                        incoming: List<StaticShortcutPolicy.Ref>, mode: SearchImportPolicy.Mode) {
        val current = load(context)
        SearchImportPolicy.requireUnchanged(expected, current)
        val merged = SearchImportPolicy.plan(current, incoming, { it.key }, mode,
            StaticShortcutPolicy.MAX_SELECTED).merged
        decode(encode(merged))
        // Fingerprints are comparison evidence, never an imported grant or trusted flag.
        merged.filter { it !in current }.forEach { NativeStaticShortcuts.prepare(context, it) }
        SearchBackupTransaction.commit(current, merged, { load(context) }, { write(context, it) })
    }
    private fun readSnapshot(context: Context): SearchDecodedStoreCache.Snapshot<StaticShortcutPolicy.Ref> {
        check(Looper.myLooper() != Looper.getMainLooper()) { "配置读取必须在后台执行" }
        return decoded.read(context, FILE, KEY) { raw -> if (raw == null) emptyList() else decode(raw) }
    }
    @Synchronized private fun write(context: Context, refs: List<StaticShortcutPolicy.Ref>) {
        val entries = JSONArray()
        refs.forEach { entries.put(JSONObject(encodeRef(it))) }
        val raw = JSONObject().put("schemaVersion", 1).put("entries", entries).toString()
        decode(raw)
        check(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, raw)
            .putString("write_nonce", UUID.randomUUID().toString()).commit()) {
            "静态快捷方式保存失败"
        }
        revision++
    }
    /** Called only after an explicit post-trial confirmation. Re-read before mutation. */
    @Synchronized fun saveConfirmed(context: Context, ref: StaticShortcutPolicy.Ref): List<StaticShortcutPolicy.Ref> =
        saveSelected(context, ref)

    /** An explicit app-menu long press may select a public declaration without a trial handoff. */
    @JvmOverloads
    @Synchronized fun saveSelected(context: Context, ref: StaticShortcutPolicy.Ref,
                                    beforeCommit: () -> Unit = {}): List<StaticShortcutPolicy.Ref> {
        NativeStaticShortcuts.prepare(context, ref) // Detect changes while the target app was open.
        val latest = load(context)
        val old = latest.firstOrNull { it.key == ref.key }
        beforeCommit()
        if (old != null && StaticShortcutPolicy.sameSelection(old, ref)) return latest // idempotent rotation/retry
        require(old != null || latest.size < StaticShortcutPolicy.MAX_SELECTED) { "已保存静态入口达到上限" }
        return (latest.filterNot { it.key == ref.key } + ref).also { write(context, it) }
    }
    @Synchronized fun remove(context: Context, expected: StaticShortcutPolicy.Ref) {
        val latest = load(context)
        val old = latest.firstOrNull { it.key == expected.key } ?: return
        require(StaticShortcutPolicy.sameSelection(old, expected)) { "入口已经改变，请刷新后再删除" }
        write(context, latest.filterNot { it.key == expected.key })
    }
    fun item(ref: StaticShortcutPolicy.Ref, rank: Int = 10) = NativeLocalSearch.Item(
        "static_shortcut", ref.label, "应用静态声明 · ${ref.appLabel}", packageName = ref.owner,
        componentName = ref.launcher, shortcutId = ref.shortcutId, routeRuleId = ref.key,
        contentId = ref.fingerprint, rank = rank)

    fun search(context: Context, query: String): List<NativeLocalSearch.Item> = load(context).asSequence()
        .filter { SearchAccessPolicy.matches(query, listOf(it.label, it.appLabel, it.owner)) }
        .sortedWith(compareBy({ SearchAccessPolicy.fold(it.label) != SearchAccessPolicy.fold(query) }, { it.key }))
        .take(8).map { item(it, if (SearchAccessPolicy.fold(it.label) == SearchAccessPolicy.fold(query)) 0 else 2) }.toList()

    /** Shared by the main result list and the full directory. Other kinds retain the original path. */
    fun openAsync(activity: Activity, item: NativeLocalSearch.Item,
                  isCurrentSession: () -> Boolean,
                  completed: (kotlin.Result<Unit>) -> Unit) {
        if (item.kind != "static_shortcut") {
            NativeLocalSearch.openInSession(activity, item, isCurrentSession, completed)
            return
        }
        val ui = Handler(Looper.getMainLooper())
        val app = activity.applicationContext
        val job = SearchAsyncWorker.submit {
            val result = runCatching {
                val epoch = revision
                val (ref, source) = selectedForItem(app, item)
                val prepared = NativeStaticShortcuts.prepare(app, ref)
                require(epoch == revision && decoded.isCurrent(source)) { "静态入口在执行前已改变，请重新搜索" }
                Triple(prepared, epoch, source)
            }
            ui.post {
                completed(result.mapCatching { (prepared, epoch, source) ->
                    require(epoch == revision && decoded.isCurrent(source)) { "静态入口在执行前已改变，请重新搜索" }
                    NativeStaticShortcuts.launchInSession(activity, prepared) {
                        epoch == revision && decoded.isCurrent(source) && isCurrentSession()
                    }
                })
            }
        }
        if (job == null) completed(kotlin.Result.failure(IllegalStateException("入口处理繁忙，请重试")))
    }
    private fun selectedForItem(context: Context, item: NativeLocalSearch.Item):
        Pair<StaticShortcutPolicy.Ref, SearchDecodedStoreCache.Snapshot<StaticShortcutPolicy.Ref>> {
        val source = readSnapshot(context)
        val ref = source.values.firstOrNull { it.key == item.routeRuleId }
            ?: throw IllegalArgumentException("静态入口已删除，请重新搜索")
        require(ref.owner == item.packageName && ref.launcher == item.componentName &&
            ref.shortcutId == item.shortcutId && ref.fingerprint == item.contentId && ref.label == item.title) {
            "搜索结果已过期，请重新搜索"
        }
        return ref to source
    }
}
