package dev.omniflow.omniflow

import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** Search-private results of explicitly selected ACTION_CREATE_SHORTCUT providers. */
internal object NativePickedShortcutStore {
    private const val PREF = "search_picked_shortcuts_v1"
    private const val KEY = "entries"
    private const val LIMIT = 64
    private const val MAX_INTENT = 4096
    private const val MAX_BYTES = 384 * 1024
    private val decoded = SearchDecodedStoreCache<Entry>()
    private val PACKAGE = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
    private val BLOCKED = setOf("file", "content", "javascript", "intent",
        "data", "blob", "about", "android-app")
    private val SAFE_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or
        Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or
        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED

    data class Entry(val id: String, val label: String, val owner: String, val intentUri: String)
    data class Draft(val label: String, val owner: String, val intentUri: String)

    internal fun validateDraft(draft: Draft) {
        require(validMetadata(draft.label, draft.owner, draft.intentUri)) {
            "快捷方式草稿无效"
        }
        restore(draft.owner, draft.intentUri)
    }

    internal fun existingRequest(entries: List<Entry>, requestId: String,
                                 draft: Draft, name: String): Entry? {
        require(runCatching { UUID.fromString(requestId).toString() == requestId }
            .getOrDefault(false)) { "快捷方式保存请求无效" }
        val existing = entries.firstOrNull { it.id == requestId } ?: return null
        require(existing == Entry(requestId, name, draft.owner, draft.intentUri)) {
            "此保存请求已用于其他快捷方式，请重新选择"
        }
        return existing
    }

    /**
     * Re-selecting the exact same app-provided action must not create a second
     * card just because the confirmation dialog has a fresh request UUID.
     * Preserve the earlier identity/label and all other saved shortcuts.
     */
    internal fun existingTarget(entries: List<Entry>, draft: Draft): Entry? =
        entries.firstOrNull {
            it.owner == draft.owner && it.intentUri == draft.intentUri
        }

    internal fun validMetadata(label: String, owner: String, intentUri: String): Boolean =
        label.isNotBlank() && label.length <= 80 &&
            label.none { Character.isISOControl(it) } &&
            PACKAGE.matches(owner) && intentUri.length in 1..MAX_INTENT

    private fun verify(target: Intent, owner: String) {
        require(target.component == null || target.component!!.packageName == owner) {
            "创建的快捷方式指向了其他应用"
        }
        require(target.getPackage() == null || target.getPackage() == owner) {
            "快捷方式包名不一致"
        }
        require(target.component != null || target.getPackage() == owner) {
            "缺少明确的目标应用"
        }
        require(target.selector == null && target.clipData == null) {
            "不支持包含选择器或临时文件的快捷方式"
        }
        val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        require(target.flags and grants == 0) { "不支持需要文件授权的快捷方式" }
        val scheme = target.data?.scheme?.lowercase(Locale.ROOT)
        require(target.data == null || (!scheme.isNullOrBlank() &&
            scheme.length <= 32 && scheme !in BLOCKED &&
            !scheme.startsWith("android."))) { "快捷方式链接不受支持" }
        require(!target.action.isNullOrBlank() || target.component != null) {
            "快捷方式没有动作"
        }
        require(target.categories.orEmpty().size <= 8) { "快捷方式包含过多分类" }
        val extras = target.extras
        if (extras != null) {
            require(extras.keySet().size <= 24) { "快捷方式参数过多" }
            for (key in extras.keySet()) {
                require(key.length in 1..100) { "快捷方式参数名称无效" }
                val value = extras.get(key)
                require(value == null || value is String || value is Boolean ||
                    value is Int || value is Long || value is Short ||
                    value is Byte || value is Double || value is Float ||
                    value is Char) { "快捷方式包含无法安全保存的复杂参数" }
                if (value is String) require(value.length <= 1024)
            }
        }
    }

    private fun restore(owner: String, serialized: String): Intent {
        require(serialized.length in 1..MAX_INTENT)
        val parsed = Intent.parseUri(serialized, Intent.URI_INTENT_SCHEME)
        verify(parsed, owner)
        parsed.flags = parsed.flags and SAFE_FLAGS
        return parsed
    }

    internal fun capture(owner: String, provided: Intent): String {
        require(PACKAGE.matches(owner)) { "来源应用无效" }
        val safe = Intent(provided)
        if (safe.component == null && safe.getPackage() == null) {
            require(safe.action == Intent.ACTION_VIEW && safe.data != null) {
                "此入口无法限定到所选应用"
            }
            safe.setPackage(owner)
        }
        verify(safe, owner)
        safe.flags = safe.flags and SAFE_FLAGS
        val encoded = safe.toUri(Intent.URI_INTENT_SCHEME)
        require(encoded.length in 1..MAX_INTENT) { "快捷方式过大" }
        val restored = restore(owner, encoded)
        require(safe.filterEquals(restored) && safe.flags == restored.flags) {
            "快捷方式无法无损恢复"
        }
        val originalExtras = safe.extras
        val restoredExtras = restored.extras
        val keys = originalExtras?.keySet().orEmpty()
        require(keys == restoredExtras?.keySet().orEmpty() &&
            keys.all { originalExtras?.get(it) == restoredExtras?.get(it) }) {
            "快捷方式的必要参数无法持久化"
        }
        return encoded
    }

    @Suppress("DEPRECATION")
    fun fromResult(owner: String, data: Intent?, fallbackName: String): Draft {
        require(data != null) { "目标应用未返回快捷方式" }
        val target = if (Build.VERSION.SDK_INT >= 33)
            data.getParcelableExtra(Intent.EXTRA_SHORTCUT_INTENT, Intent::class.java)
        else data.getParcelableExtra(Intent.EXTRA_SHORTCUT_INTENT)
        require(target != null) {
            "此应用返回的是系统桌面专用快捷方式，没有可供 Search 执行的 Intent"
        }
        val name = data.getStringExtra(Intent.EXTRA_SHORTCUT_NAME).orEmpty()
            .filterNot { Character.isISOControl(it) }.trim().take(80)
            .ifBlank { fallbackName.filterNot { Character.isISOControl(it) }.take(80) }
        val encoded = capture(owner, target)
        require(validMetadata(name, owner, encoded)) { "快捷方式名称或数据无效" }
        return Draft(name, owner, encoded)
    }

    fun load(context: Context): List<Entry> {
        return decoded.read(context, PREF, KEY) { raw ->
            if (raw == null) emptyList() else decode(raw)
        }.values
    }

    internal fun decode(raw: String): List<Entry> {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        val root = JSONObject(raw)
        require(root.keys().asSequence().toSet() == setOf("version", "entries") &&
            root.optInt("version", -1) == 1) { "快捷方式存储版本无效" }
        val entries = root.getJSONArray("entries")
        require(entries.length() <= LIMIT) { "保存的快捷方式过多" }
        val ids = hashSetOf<String>()
        return (0 until entries.length()).map { index ->
            val json = entries.getJSONObject(index)
            require(json.keys().asSequence().toSet() ==
                setOf("id", "label", "owner", "intentUri")) { "快捷方式字段无效" }
            val result = Entry(json.getString("id"), json.getString("label"),
                json.getString("owner"), json.getString("intentUri"))
            require(result.id.length == 36 && ids.add(result.id) &&
                validMetadata(result.label, result.owner, result.intentUri)) {
                "快捷方式记录无效或重复"
            }
            restore(result.owner, result.intentUri)
            result
        }
    }

    internal fun encode(entries: List<Entry>): String = JSONObject().put("version", 1)
        .put("entries", JSONArray().apply { entries.forEach {
            put(JSONObject().put("id", it.id).put("label", it.label)
                .put("owner", it.owner).put("intentUri", it.intentUri))
        } }).toString().also { decode(it) }

    /** Re-resolve imported device-bound targets without launching or granting anything. */
    @Suppress("DEPRECATION")
    internal fun requireCurrent(context: Context, entry: Entry) {
        validateDraft(Draft(entry.label, entry.owner, entry.intentUri))
        val target = restore(entry.owner, entry.intentUri)
        val info = context.packageManager.resolveActivity(target, 0)?.activityInfo
            ?: error("创建器入口的目标应用未安装或入口不可见，请在此设备重新添加：${entry.label}")
        require(info.packageName == entry.owner && info.exported && info.enabled && info.applicationInfo.enabled) {
            "创建器入口在本机不可用或不是公开组件：${entry.label}"
        }
        require(info.permission.isNullOrBlank() || context.packageManager.checkPermission(
            info.permission, context.packageName) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            "创建器入口需要尚未具备的权限：${entry.label}"
        }
    }

    @Synchronized internal fun importEntries(context: Context, expected: List<Entry>, incoming: List<Entry>,
                                             mode: SearchImportPolicy.Mode) {
        val current = load(context)
        SearchImportPolicy.requireUnchanged(expected, current)
        val merged = SearchImportPolicy.plan(current, incoming, { it.id }, mode, LIMIT).merged
        decode(encode(merged))
        merged.filter { it !in current }.forEach { requireCurrent(context, it) }
        SearchBackupTransaction.commit(current, merged, { load(context) }, { persist(context, it) })
    }

    @Synchronized
    private fun persist(context: Context, entries: List<Entry>) {
        require(entries.size <= LIMIT)
        val items = JSONArray()
        entries.forEach {
            items.put(JSONObject().put("id", it.id).put("label", it.label)
                .put("owner", it.owner).put("intentUri", it.intentUri))
        }
        val raw = JSONObject().put("version", 1).put("entries", items).toString()
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        check(context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            // Force a disk write even when retrying an unchanged in-memory value
            // after an earlier commit failed or its receipt was lost.
            .edit().putString(KEY, raw).putString("write_nonce", UUID.randomUUID().toString())
            .commit()) { "保存快捷方式失败" }
    }

    @Synchronized
    fun add(context: Context, draft: Draft, name: String,
            requestId: String = UUID.randomUUID().toString()): Entry {
        require(validMetadata(name, draft.owner, draft.intentUri)) { "快捷方式名称无效" }
        validateDraft(draft)
        return persistSelection(load(context), draft, name, requestId) { rows ->
            persist(context, rows)
        }
    }

    /** Platform validation precedes this persistence boundary. Even a deduplicated
     * row needs a fresh write receipt: a previous failed commit may have changed
     * only the in-memory snapshot. Return the identity only after the write succeeds. */
    internal fun persistSelection(rows: List<Entry>, draft: Draft, name: String,
                                  requestId: String, write: (List<Entry>) -> Unit): Entry {
        require(validMetadata(name, draft.owner, draft.intentUri)) { "快捷方式名称无效" }
        val existing = existingRequest(rows, requestId, draft, name)
            ?: existingTarget(rows, draft)
        val result = existing ?: run {
            require(rows.size < LIMIT) { "最多保存 64 个快捷方式" }
            Entry(requestId, name, draft.owner, draft.intentUri)
        }
        write(if (existing == null) rows + result else rows)
        return result
    }

    /** Reject a deletion when its confirmation card describes stale data. */
    internal fun requireSameEntry(entries: List<Entry>, expected: Entry): Entry {
        val current = entries.firstOrNull { it.id == expected.id }
            ?: throw IllegalArgumentException("快捷方式已删除，请重新读取")
        require(current == expected) { "快捷方式已变化，请重新确认删除" }
        return current
    }

    @Synchronized
    fun delete(context: Context, id: String, expected: Entry? = null) {
        val rows = load(context)
        require(rows.any { it.id == id }) { "快捷方式已删除" }
        if (expected != null) {
            require(expected.id == id) { "删除目标身份不一致" }
            requireSameEntry(rows, expected)
        }
        persist(context, rows.filterNot { it.id == id })
    }

    fun resolve(context: Context, id: String, name: String, owner: String): Intent {
        val row = load(context).firstOrNull {
            it.id == id && it.label == name && it.owner == owner
        } ?: throw IllegalArgumentException("此快捷方式已删除或修改，请重新搜索")
        return restore(row.owner, row.intentUri)
    }

    /** App-menu cards bind the entire selected Intent, including primitive parameters and safe flags. */
    fun resolveSelected(context: Context, expected: Entry): Intent {
        val row = requireSameEntry(load(context), expected)
        return restore(row.owner, row.intentUri)
    }
}
