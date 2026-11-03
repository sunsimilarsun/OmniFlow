package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Device-local bookmarks in the current Android user. The OS still owns and launches the shortcut. */
internal object NativeSystemShortcutStore {
    private const val FILE = "search_system_shortcuts_v1"
    private const val LIMIT = 128
    @Volatile private var revision = 0L

    data class Ref(val owner: String, val id: String, val label: String) {
        init {
            require(owner.isNotBlank() && owner.length <= 255 && '/' !in owner &&
                id.length in 1..1024 && label.isNotBlank() && label.length <= 200) {
                "系统快捷方式引用无效"
            }
        }
        val key get() = "system:$owner/$id"
    }

    @Synchronized fun load(context: Context): List<Ref> {
        check(Looper.myLooper() != Looper.getMainLooper()) { "请在后台读取保存清单" }
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("list", null) ?: return emptyList()
        require(raw.toByteArray(Charsets.UTF_8).size <= 1024 * 1024) { "保存清单过大" }
        val rows = JSONArray(raw)
        require(rows.length() <= LIMIT) { "系统快捷方式清单超过上限" }
        val refs = (0 until rows.length()).map { index ->
            val entry = rows.getJSONObject(index)
            Ref(entry.get("package") as String, entry.get("id") as String, entry.get("label") as String)
        }
        require(refs.distinctBy { it.key }.size == refs.size) { "系统快捷方式清单含重复条目" }
        return refs
    }

    private fun write(context: Context, refs: List<Ref>) {
        val json = JSONArray()
        refs.forEach { ref ->
            json.put(JSONObject().put("package", ref.owner).put("id", ref.id).put("label", ref.label))
        }
        val raw = json.toString()
        require(raw.toByteArray(Charsets.UTF_8).size <= 1024 * 1024) { "系统快捷方式清单过大" }
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val before = prefs.getString("list", null)
        val confirmed = prefs.edit().putString("list", raw)
            .putString("write_nonce", UUID.randomUUID().toString()).commit()
        if (!confirmed || prefs.getString("list", null) != raw) {
            // commit() can update the process cache even when disk persistence fails.
            // Restore the last observed list so that a retry is not mistaken for a duplicate.
            prefs.edit().putString("list", before).putString("write_nonce", UUID.randomUUID().toString()).commit()
            throw IllegalStateException("系统快捷方式清单写入未确认，请重试")
        }
        revision++
    }

    @Synchronized fun save(context: Context, ref: Ref) {
        val current = load(context)
        require(OmniUiPreferences.read(context).scopes.apps) { "本机应用搜索已关闭" }
        NativeShortcutSearch.requireCurrent(context, ref)
        if (ref in current) return
        val exists = current.any { it.key == ref.key }
        require(exists || current.size < LIMIT) { "已保存的系统快捷方式达到上限" }
        write(context, if (exists) current.map { if (it.key == ref.key) ref else it } else current + ref)
    }

    @Synchronized fun remove(context: Context, ref: Ref) {
        val current = load(context)
        val stored = current.firstOrNull { it.key == ref.key } ?: return
        require(stored == ref) { "保存的快捷方式已改变，请刷新后移除" }
        write(context, current - ref)
    }

    fun openAsync(activity: Activity, ref: Ref, isCurrentSession: () -> Boolean, completed: (Result<Unit>) -> Unit) {
        val app = activity.applicationContext
        val ui = Handler(Looper.getMainLooper())
        val job = SearchAsyncWorker.submit {
            val prepared = runCatching {
                val epoch = revision
                require(ref in load(app)) { "收藏已变更或移除，请刷新清单" }
                require(OmniUiPreferences.read(app).scopes.apps) { "本机应用搜索已关闭" }
                NativeShortcutSearch.requireCurrent(app, ref)
                epoch
            }
            ui.post {
                completed(prepared.mapCatching { epoch ->
                    require(epoch == revision && isCurrentSession() && SearchShortcutHost.isVisible(activity)) {
                        "清单或页面已改变，请重新选择快捷方式"
                    }
                    NativeShortcutSearch.open(activity, ref.owner, ref.id)
                })
            }
        }
        if (job == null) completed(Result.failure(IllegalStateException("快捷方式正在处理，请重试")))
    }
}
