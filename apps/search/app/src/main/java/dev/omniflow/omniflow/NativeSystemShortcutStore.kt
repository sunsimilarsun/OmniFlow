package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Bookmarks and separate receipts of explicit system pinning. The OS owns every launch grant. */
internal object NativeSystemShortcutStore {
    private const val FILE = "search_system_shortcuts_v1"
    private const val LIMIT = 128
    @Volatile private var revision = 0L

    data class Ref(val owner: String, val id: String, val label: String) {
        init {
            require(!owner.any(Char::isISOControl) && !id.any(Char::isISOControl) && !label.any(Char::isISOControl)) {
                "快捷方式引用含无效字符"
            }
            require(owner.isNotBlank() && owner.length <= 255 && '/' !in owner &&
                id.length in 1..1024 && label.isNotBlank() && label.length <= 200) {
                "系统快捷方式引用无效"
            }
        }
        val key get() = "system:$owner/$id"
    }
    private fun background() { check(Looper.myLooper() != Looper.getMainLooper()) { "请在后台读取保存清单" } }
    @Synchronized fun load(context: Context): List<Ref> {
        background()
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("list", null) ?: return emptyList()
        return decodeRefs(raw)
    }
    private fun decodeRefs(raw: String): List<Ref> {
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
    @Synchronized fun restoreSnapshot(context: Context): SearchSystemRefSnapshot {
        val active = load(context)
        val desired = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("restore_desired", null)
        return SearchSystemRefSnapshot(active, desired?.let(::decodeRefs) ?: active)
    }
    @Synchronized fun receipts(context: Context): Map<String, SearchPinnedShortcuts.Receipt> {
        background()
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("pin_receipts", null) ?: return emptyMap()
        require(raw.toByteArray(Charsets.UTF_8).size <= 128 * 1024) { "固定记录过大" }
        val rows = JSONArray(raw)
        require(rows.length() <= LIMIT)
        val values = (0 until rows.length()).map { index ->
            val entry = rows.getJSONObject(index)
            val ref = Ref(SearchValuePolicy.text(entry.get("package"), "应用包名", 255),
                SearchValuePolicy.text(entry.get("id"), "快捷方式 ID", 1024),
                SearchValuePolicy.text(entry.get("label"), "快捷方式名称", 200))
            ref.key to SearchPinnedShortcuts.Receipt(SearchValuePolicy.text(entry.get("signer"), "签名", 64),
                SearchValuePolicy.nonNegativeLong(entry.get("userSerial"), "用户资料"))
        }
        require(values.distinctBy { it.first }.size == values.size) { "固定记录含重复条目" }
        return values.toMap()
    }
    private fun encodeRefs(refs: List<Ref>) = JSONArray().apply {
        refs.forEach { ref -> put(JSONObject().put("package", ref.owner).put("id", ref.id).put("label", ref.label)) }
    }.toString().also { require(it.toByteArray(Charsets.UTF_8).size <= 1024 * 1024) { "系统快捷入口清单过大" } }

    private fun write(context: Context, refs: List<Ref>, pins: Map<String, SearchPinnedShortcuts.Receipt>,
                      desired: List<Ref> = restoreSnapshot(context).afterLocalEdit(refs)) {
        val snapshot = SearchSystemRefSnapshot(refs, desired)
        val receipts = JSONArray()
        refs.forEach { ref ->
            pins[ref.key]?.let { proof -> receipts.put(JSONObject().put("package", ref.owner).put("id", ref.id)
                .put("label", ref.label).put("signer", proof.signer).put("userSerial", proof.userSerial)) }
        }
        val raw = encodeRefs(refs)
        val desiredRaw = if (snapshot.desired == refs) null else encodeRefs(snapshot.desired)
        val pinRaw = receipts.toString()
        require(pinRaw.toByteArray(Charsets.UTF_8).size <= 128 * 1024)
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val before = prefs.getString("list", null)
        val beforePins = prefs.getString("pin_receipts", null)
        val beforeDesired = prefs.getString("restore_desired", null)
        val confirmed = prefs.edit().putString("list", raw).putString("pin_receipts", pinRaw)
            .putString("restore_desired", desiredRaw)
            .putString("write_nonce", UUID.randomUUID().toString()).commit()
        if (!confirmed || prefs.getString("list", null) != raw || prefs.getString("pin_receipts", null) != pinRaw ||
            prefs.getString("restore_desired", null) != desiredRaw) {
            prefs.edit().putString("list", before).putString("pin_receipts", beforePins).putString("restore_desired", beforeDesired)
                .putString("write_nonce", UUID.randomUUID().toString()).commit()
            throw IllegalStateException("清单写入未确认；系统固定状态可能已改变，请重新核对，未自动清空数据")
        }
        revision++
    }
    @JvmOverloads
    @Synchronized fun save(context: Context, ref: Ref, beforeCommit: () -> Unit = {}) {
        val current = load(context)
        require(OmniUiPreferences.read(context).scopes.apps) { "本机应用搜索已关闭" }
        NativeShortcutSearch.requireCurrent(context, ref)
        if (ref in current) { beforeCommit(); return }
        val pins = receipts(context)
        val exists = current.any { it.key == ref.key }
        require(exists || current.size < LIMIT) { "已保存的系统快捷方式达到上限" }
        // A label refresh must not silently lose management of an existing OS pin.
        // Preserve only after verifying the current exact ID, signer and profile.
        pins[ref.key]?.let { SearchPinnedShortcuts.validate(context, ref, it) }
        beforeCommit()
        write(context, if (exists) current.map { if (it.key == ref.key) ref else it } else current + ref, pins)
    }
    @Synchronized fun pin(context: Context, ref: Ref) {
        val current = load(context)
        require(ref in current) { "请先添加到清单，并刷新当前入口" }
        require(OmniUiPreferences.read(context).scopes.apps) { "本机应用搜索已关闭" }
        val pins = receipts(context)
        val receipt = SearchPinnedShortcuts.pin(context, ref)
        write(context, current, pins + (ref.key to receipt))
    }
    @Synchronized fun unpin(context: Context, ref: Ref) {
        val current = load(context)
        require(ref in current) { "清单已变化，请刷新" }
        val pins = receipts(context)
        SearchPinnedShortcuts.unpin(context, ref)
        write(context, current, pins - ref.key)
    }
    @Synchronized fun remove(context: Context, ref: Ref) {
        val current = load(context)
        val stored = current.firstOrNull { it.key == ref.key } ?: return
        require(stored == ref) { "保存的快捷方式已改变，请刷新后移除" }
        val pins = receipts(context)
        // Never orphan the only local handle to a known system pin. Unpin is a separate explicit action.
        SearchPinPolicy.requireRemovable(ref.key in pins)
        write(context, current - ref, pins - ref.key)
    }
    fun planReferences(context: Context, expected: SearchSystemRefSnapshot, incoming: List<Ref>,
                       mode: SearchImportPolicy.Mode, pins: Map<String, SearchPinnedShortcuts.Receipt> = receipts(context)): SearchSystemRefPlan {
        val appsEnabled = OmniUiPreferences.read(context).scopes.apps
        require(pins.keys.all { key -> expected.active.any { it.key == key } }) { "本机固定回执缺少引用，请先核对" }
        return SearchSystemRefPlan.prepare(expected, incoming, mode) { ref ->
            if (!appsEnabled) "本机应用搜索已关闭" else try {
                if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
                NativeShortcutSearch.requireCurrent(context, ref)
                pins[ref.key]?.let { SearchPinnedShortcuts.validate(context, ref, it) }
                null
            } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
            catch (cancelled: android.os.OperationCanceledException) { throw cancelled }
            catch (error: RuntimeException) { error.message?.take(160) ?: "系统暂时无法验证此入口" }
        }
    }

    fun importReferences(context: Context, expected: SearchSystemRefSnapshot, incoming: List<Ref>,
                         mode: SearchImportPolicy.Mode): SearchSystemRefPlan {
        val pins = receipts(context)
        val plan = planReferences(context, expected, incoming, mode, pins)
        // Android lookups are complete. Hold the store lock only for CAS and the single commit.
        synchronized(this) {
            SearchImportPolicy.requireUnchanged(expected, restoreSnapshot(context))
            SearchImportPolicy.requireUnchanged(pins, receipts(context))
            if (expected != plan.snapshot) write(context, plan.snapshot.active, pins, plan.snapshot.desired)
        }
        return plan
    }

    @Synchronized fun discardPending(context: Context, expected: SearchSystemRefSnapshot, ref: Ref) {
        SearchImportPolicy.requireUnchanged(expected, restoreSnapshot(context))
        require(ref in expected.pending) { "此入口已处理，请重新打开" }
        val previous = expected.active.firstOrNull { it.key == ref.key }
        val desired = expected.desired.mapNotNull { if (it.key == ref.key) previous else it }
        write(context, expected.active, receipts(context), desired)
    }

    data class Audit(val refs: List<Ref>, val pins: Map<String, SearchPinnedShortcuts.Receipt>,
                     val observed: List<SearchPinnedShortcuts.ObservedPin>) {
        private fun proof(value: SearchPinnedShortcuts.Receipt) = "${value.signer}:${value.userSerial}"
        fun rows(): List<SearchPinAuditPolicy.Row> = SearchPinAuditPolicy.inspect(
            refs.map { SearchPinAuditPolicy.Local(it.key, it.label, pins[it.key]?.let(::proof)) },
            observed.map { SearchPinAuditPolicy.SystemPin(it.ref.key, it.ref.label, proof(it.receipt), it.enabled) })
    }
    @Synchronized fun audit(context: Context): Audit {
        background()
        val refs = load(context); val proofs = receipts(context)
        require(proofs.keys.all { key -> refs.any { it.key == key } }) { "回执缺少对应引用，请先保留原数据再人工核对" }
        return Audit(refs, proofs, SearchPinnedShortcuts.inspectOwnPins(context))
    }
    /** Explicit repair after preview. Does not call pinShortcuts, launch, or import authorization. */
    @Synchronized fun repair(context: Context, expected: Audit, key: String) {
        require(OmniUiPreferences.read(context).scopes.apps) { "本机应用搜索已关闭" }
        val latest = audit(context)
        require(latest == expected) { "清单或系统固定状态已变化，请重新核对并确认" }
        val row = latest.rows().singleOrNull { it.key == key } ?: error("待修复入口已不存在")
        if (SearchPinAuditPolicy.mayRecover(row)) {
            val observed = latest.observed.single { it.ref.key == key }
            val existing = latest.refs.any { it.key == key }
            require(existing || latest.refs.size < LIMIT) { "保存清单已满，请先整理" }
            val refs = if (existing) latest.refs.map { if (it.key == key) observed.ref else it }
                else latest.refs + observed.ref
            // A second read narrows the race; Android and local storage are not a shared transaction.
            require(SearchPinnedShortcuts.inspectOwnPins(context) == latest.observed) { "系统固定状态再次变化，未保存修复" }
            write(context, refs, latest.pins + (key to observed.receipt))
        } else {
            require(SearchPinAuditPolicy.mayClearProof(row)) { "此状态不允许修复；停用入口请先到目标应用处理" }
            require(SearchPinnedShortcuts.inspectOwnPins(context) == latest.observed) { "系统状态已变化，未清理回执" }
            write(context, latest.refs, latest.pins - key)
        }
    }

    fun openAsync(activity: Activity, ref: Ref, isCurrentSession: () -> Boolean, completed: (Result<Unit>) -> Unit) {
        val app = activity.applicationContext
        val ui = Handler(Looper.getMainLooper())
        val job = SearchAsyncWorker.submit {
            val prepared = runCatching {
                val epoch = revision
                require(ref in load(app)) { "收藏已变更或移除，请刷新清单" }
                require(OmniUiPreferences.read(app).scopes.apps) { "本机应用搜索已关闭" }
                val proof = receipts(app)[ref.key]
                if (proof == null) NativeShortcutSearch.requireCurrent(app, ref)
                else SearchPinnedShortcuts.validate(app, ref, proof)
                epoch to (proof != null)
            }
            ui.post {
                completed(prepared.mapCatching { (epoch, pinned) ->
                    require(epoch == revision && isCurrentSession() && SearchShortcutHost.isVisible(activity)) {
                        "清单或页面已改变，请重新选择快捷方式"
                    }
                    if (pinned) SearchPinnedShortcuts.launch(activity, ref)
                    else NativeShortcutSearch.openInSession(activity, ref.owner, ref.id) {
                        epoch == revision && isCurrentSession() && SearchShortcutHost.isVisible(activity)
                    }
                })
            }
        }
        if (job == null) completed(Result.failure(IllegalStateException("快捷方式正在处理，请重试")))
    }
}
