package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * App-wide browser-only subscription owner. Disk/network/parse/compile work is
 * serialized on ONE background worker; WebView IO threads read a volatile,
 * immutable snapshot. Neither RouterEntry nor app startup references this.
 *
 * The older successfully compiled data is retained if an update fails.
 */
internal class BrowserSubscriptionManager private constructor(context: Context) {
    companion object {
        @Volatile private var singleton: BrowserSubscriptionManager? = null

        fun get(context: Context): BrowserSubscriptionManager =
            singleton ?: synchronized(this) {
                singleton ?: BrowserSubscriptionManager(context.applicationContext).also {
                    singleton = it
                }
            }

        private const val PREF_KEY = "subscriptions"
        private const val MAX_REDIRECTS = 3
        private const val UPDATE_INTERVAL_MS = 24L * 60 * 60 * 1000
        private const val MAX_ACTIVE_NETWORK_RULES = 400_000
        private const val MAX_ACTIVE_COSMETIC_RULES = 100_000
    }

    data class Item(
        val id: String,
        val title: String,
        val url: String?,
        val enabled: Boolean,
        val updatedAt: Long = 0,
        val checkedAt: Long = 0,
        val supported: Int = 0,
        val skipped: Int = 0,
        val lastError: String = ""
    ) {
        val local: Boolean get() = url == null
    }

    data class OperationResult(val success: Boolean, val message: String)

    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences(
        "omniflow_browser_subscriptions_b21", Context.MODE_PRIVATE
    )
    private val directory = java.io.File(app.filesDir, "browser_filter_subscriptions")
    // Reuse the old Browser ZIP fix: one serialized worker, without a permanent
    // idle thread. Explicit user updates can safely finish after a screen closes.
    private val worker = ThreadPoolExecutor(
        1, 1, 15L, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>(),
        { action -> Thread(action, "omniflow-abp-subscriptions").apply { isDaemon = true } }
    ).apply { allowCoreThreadTimeOut(true) }
    private val main = Handler(Looper.getMainLooper())
    private val refreshQueued = AtomicBoolean(false)
    private val screenLock = Any()
    private val screens = HashSet<Any>()
    private var screenGeneration = 0L
    private val automaticCheck = Runnable { checkOnBrowserOpened() }

    /**
     * Acquire in Activity.onStart and close in onStop (onDestroy is a fallback).
     * The lease is idempotent and never retains the Activity. An old queued
     * check cannot become eligible merely because a different screen reopened.
     */
    fun attachScreen(): AutoCloseable {
        val token = Any()
        synchronized(screenLock) { screens.add(token) }
        main.post { scheduleAutomaticCheck() }
        val closed = AtomicBoolean(false)
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) {
                val lastClosed = synchronized(screenLock) {
                    screens.remove(token)
                    screens.isEmpty().also { if (it) screenGeneration++ }
                }
                if (lastClosed) main.removeCallbacks(automaticCheck)
            }
        }
    }

    private fun activeScope(): Long? = synchronized(screenLock) {
        if (screens.isEmpty()) null else screenGeneration
    }

    private fun requireAutomaticScope(scope: Long?) {
        if (scope != null && activeScope() != scope) throw AutomaticCheckCancelled()
    }

    private class AutomaticCheckCancelled : java.io.InterruptedIOException("Automatic check closed")

    private fun scheduleAutomaticCheck() {
        main.removeCallbacks(automaticCheck)
        if (activeScope() != null) main.postDelayed(automaticCheck, 5000)
    }

    // Accessed exclusively by worker.
    private var items = mutableListOf<Item>()
    private val compiled = LinkedHashMap<String, BrowserAbpRules.Compiled>()

    @Volatile private var live: List<BrowserAbpRules.Compiled> = emptyList()
    @Volatile private var visible: List<Item> = emptyList()
    @Volatile private var initialized = false

    init {
        worker.execute {
            try {
                items = loadMetadata().toMutableList()
                for (index in items.indices) {
                    val item = items[index]
                    val raw = readContent(item.id)
                    val result = raw?.let { BrowserAbpRules.compile(it) }
                    if (result != null && result.fatalError == null) {
                        compiled[item.id] = result.compiled
                    } else {
                        items[index] = item.copy(
                            lastError = result?.fatalError ?: "本地规则缓存不可用"
                        )
                    }
                }
                publish()
            } finally {
                initialized = true
            }
            // Do not delay the first browser layout or subscriptions screen
            // for a potentially slow automatic network update.
            main.post { scheduleAutomaticCheck() }
        }
    }

    fun summaries(callback: (List<Item>) -> Unit) {
        // From browser UI: return the currently published immutable list
        // without waiting behind long-running subscription network updates.
        if (initialized) {
            val list = visible
            main.post { callback(list) }
        } else {
            worker.execute {
                val list = visible
                main.post { callback(list) }
            }
        }
    }

    /** Called when the browser becomes visible; no background service needed. */
    fun checkOnBrowserOpened() {
        if (!initialized) return
        val scope = activeScope() ?: return
        // Reserve before submitting, so repeated onResume callbacks cannot queue
        // unbounded automatic checks behind a slow explicit subscription update.
        if (!refreshQueued.compareAndSet(false, true)) return
        worker.execute {
            try {
                requireAutomaticScope(scope)
                checkDueSubscriptions(scope)
            } catch (_: AutomaticCheckCancelled) {
                // Closing the UI is not a failed subscription or a checkedAt update.
            } finally {
                refreshQueued.set(false)
                if (activeScope()?.let { it != scope } == true) {
                    main.post { scheduleAutomaticCheck() }
                }
            }
        }
    }

    fun snapshotGeneration(): Long = generation

    @Volatile private var generation: Long = 0L

    fun decide(
        pageUrl: String?, requestUrl: String?, mainFrame: Boolean
    ): BrowserAbpRules.Decision {
        if (!initialized) return BrowserAbpRules.Decision.NONE
        var blocked = false
        for (rules in live) {
            when (rules.decide(pageUrl, requestUrl, mainFrame)) {
                BrowserAbpRules.Decision.ALLOW -> return BrowserAbpRules.Decision.ALLOW
                BrowserAbpRules.Decision.BLOCK -> blocked = true
                BrowserAbpRules.Decision.NONE -> Unit
            }
        }
        return if (blocked) BrowserAbpRules.Decision.BLOCK
        else BrowserAbpRules.Decision.NONE
    }

    fun selectors(pageUrl: String?): List<String> {
        if (!initialized) return emptyList()
        val selectors = LinkedHashSet<String>()
        // Exception rules across lists must win over ordinary rules.
        val active = live
        val exceptions = HashSet<String>()
        for (rules in active) exceptions.addAll(rules.cosmeticExceptions(pageUrl))
        for (rules in active) {
            for (selector in rules.selectors(pageUrl)) {
                if (selector !in exceptions) selectors.add(selector)
                if (selectors.size >= BrowserAbpRules.MAX_CSS_PER_PAGE) {
                    return selectors.toList()
                }
            }
        }
        return selectors.toList()
    }

    fun addHttpsSubscription(
        rawUrl: String, displayName: String? = null,
        callback: (OperationResult) -> Unit
    ) {
        worker.execute {
            val uri = safeHttpsUri(rawUrl)
            if (uri == null) {
                respond(callback, false, "仅支持无账号密码的 HTTPS 订阅地址")
                return@execute
            }
            if (items.size >= BrowserAbpRules.MAX_SUBSCRIPTIONS) {
                respond(callback, false, "最多添加 5 条订阅")
                return@execute
            }
            if (items.any { it.url == uri.toString() }) {
                respond(callback, false, "此订阅已经添加")
                return@execute
            }
            val content = try { download(uri) } catch (e: Exception) {
                respond(callback, false, "订阅下载失败：" + (e.message ?: "网络错误"))
                return@execute
            }
            val rules = BrowserAbpRules.compile(content)
            val error = rules.fatalError ?: if (rules.compiled.supported == 0) {
                "未识别可用的 ABP 规则"
            } else null
            if (error != null) {
                respond(callback, false, error)
                return@execute
            }
            val next = Item(
                id = UUID.randomUUID().toString(),
                title = displayName?.take(100)?.takeIf { it.isNotBlank() }
                    ?: uri.host ?: "HTTPS 订阅",
                url = uri.toString(),
                enabled = true,
                updatedAt = System.currentTimeMillis(),
                checkedAt = System.currentTimeMillis(),
                supported = rules.compiled.supported,
                skipped = rules.compiled.skipped
            )
            addValidated(next, content, rules.compiled, callback)
        }
    }

    fun importLocalText(uri: Uri, callback: (OperationResult) -> Unit) {
        worker.execute {
            if (items.size >= BrowserAbpRules.MAX_SUBSCRIPTIONS) {
                respond(callback, false, "最多添加 5 条订阅")
                return@execute
            }
            val content = try {
                app.contentResolver.openInputStream(uri)?.use { readTextBounded(it) }
                    ?: throw IllegalArgumentException("无法读取本地文件")
            } catch (e: Exception) {
                respond(callback, false, "读取 TXT 失败：" + (e.message ?: "无读取权限"))
                return@execute
            }
            val parsed = BrowserAbpRules.compile(content)
            val error = parsed.fatalError ?: if (parsed.compiled.supported == 0) {
                "文件中没有可用的 ABP 规则"
            } else null
            if (error != null) {
                respond(callback, false, error)
                return@execute
            }
            val item = Item(
                id = UUID.randomUUID().toString(),
                title = "本地 TXT " + (items.count { it.local } + 1),
                url = null,
                enabled = true,
                updatedAt = System.currentTimeMillis(),
                supported = parsed.compiled.supported,
                skipped = parsed.compiled.skipped
            )
            addValidated(item, content, parsed.compiled, callback)
        }
    }

    private fun addValidated(
        item: Item, text: String, rules: BrowserAbpRules.Compiled,
        callback: (OperationResult) -> Unit
    ) {
        if (!withinBudget(item.id, rules, newEnabled = true)) {
            respond(callback, false, "启用规则超过总预算（40 万网络 / 10 万元素），请先禁用其他订阅")
            return
        }
        try {
            writeContent(item.id, text)
            val next = items + item
            if (!saveMetadata(next)) {
                fileFor(item.id).delete()
                throw IllegalStateException("保存订阅配置失败")
            }
            items.add(item)
            compiled[item.id] = rules
            publish()
            respond(callback, true,
                "已导入：${rules.supported} 条可用、${rules.skipped} 条跳过")
        } catch (e: Exception) {
            respond(callback, false, "导入失败：" + (e.message ?: "存储错误"))
        }
    }

    fun setEnabled(id: String, enabled: Boolean, callback: (OperationResult) -> Unit) {
        worker.execute {
            val idx = items.indexOfFirst { it.id == id }
            if (idx == -1) {
                respond(callback, false, "订阅不存在")
                return@execute
            }
            val current = items[idx]
            if (enabled) {
                val rules = compiled[id]
                if (rules == null) {
                    respond(callback, false, "订阅缓存不可用，请更新或重新导入")
                    return@execute
                }
                if (!withinBudget(id, rules, newEnabled = true)) {
                    respond(callback, false, "启用后超过总预算（40 万网络 / 10 万元素）")
                    return@execute
                }
            }
            val next = items.toMutableList()
            next[idx] = current.copy(enabled = enabled)
            if (!saveMetadata(next)) {
                respond(callback, false, "订阅状态未保存")
                return@execute
            }
            items = next
            publish()
            respond(callback, true, if (enabled) "已启用订阅" else "已停用订阅")
        }
    }

    fun remove(id: String, callback: (OperationResult) -> Unit) {
        worker.execute {
            if (items.none { it.id == id }) {
                respond(callback, false, "订阅不存在")
                return@execute
            }
            val next = items.filterNot { it.id == id }
            if (!saveMetadata(next)) {
                respond(callback, false, "删除失败：配置无法保存")
                return@execute
            }
            items.removeAll { it.id == id }
            compiled.remove(id)
            publish()
            // Metadata is already committed, so a stale orphan file is harmless.
            fileFor(id).delete()
            respond(callback, true, "已删除订阅")
        }
    }

    fun updateOne(id: String, callback: (OperationResult) -> Unit) {
        worker.execute {
            val index = items.indexOfFirst { it.id == id }
            if (index < 0 || items[index].url == null) {
                respond(callback, false, "仅 HTTPS 订阅可在线更新")
                return@execute
            }
            val result = updateAt(index)
            publish()
            respond(callback, result.success, result.message)
        }
    }

    fun updateAll(callback: (OperationResult) -> Unit) {
        worker.execute {
            var ok = 0
            var failures = 0
            for (idx in items.indices) {
                if (items[idx].url == null || !items[idx].enabled) continue
                val result = updateAt(idx)
                if (result.success) ok++ else failures++
            }
            publish()
            respond(callback, failures == 0,
                "已更新 $ok 条订阅，失败 $failures 条；失败时保留旧规则")
        }
    }

    private fun checkDueSubscriptions(scope: Long) {
        try {
            for (idx in items.indices) {
                requireAutomaticScope(scope)
                val item = items[idx]
                if (!item.enabled || item.url == null) continue
                if (System.currentTimeMillis() - item.checkedAt < UPDATE_INTERVAL_MS) continue
                updateAt(idx, scope)
            }
        } finally {
            // Earlier completed updates remain visible if closing cancels a later one.
            publish()
        }
    }

    private fun updateAt(index: Int, automaticScope: Long? = null): OperationResult {
        requireAutomaticScope(automaticScope)
        val old = items[index]
        val uri = safeHttpsUri(old.url) ?: return OperationResult(false, "订阅 URL 不符合 HTTPS 限制")
        val now = System.currentTimeMillis()
        val result = try {
            val text = download(uri, automaticScope)
            requireAutomaticScope(automaticScope)
            val parsed = BrowserAbpRules.compile(text)
            val reason = parsed.fatalError ?: if (parsed.compiled.supported == 0) {
                "订阅内容没有可用规则"
            } else null
            if (reason != null) throw IllegalArgumentException(reason)
            if (!withinBudget(old.id, parsed.compiled, old.enabled)) {
                throw IllegalArgumentException("启用规则超过总预算（40 万网络 / 10 万元素）")
            }
            val previousText = readContent(old.id)
            writeContent(old.id, text)
            val newer = old.copy(
                updatedAt = now, checkedAt = now,
                supported = parsed.compiled.supported,
                skipped = parsed.compiled.skipped,
                lastError = ""
            )
            val nextMetadata = items.toMutableList().apply { this[index] = newer }
            if (!saveMetadata(nextMetadata)) {
                // AtomicFile protects interrupted writes; rollback also handles
                // a metadata commit failure without losing the prior filters.
                if (previousText != null) writeContent(old.id, previousText)
                else fileFor(old.id).delete()
                throw IllegalStateException("无法保存更新信息")
            }
            items = nextMetadata
            compiled[old.id] = parsed.compiled
            OperationResult(true, "更新成功：${parsed.compiled.supported} 条可用规则")
        } catch (error: Exception) {
            if (error is AutomaticCheckCancelled) throw error
            requireAutomaticScope(automaticScope)
            // Previous compiled snapshot stays active on network/parse failure.
            items[index] = items[index].copy(
                checkedAt = now,
                lastError = (error.message ?: "更新失败").take(160)
            )
            saveMetadata(items)
            OperationResult(false, "更新失败，已保留旧规则：" +
                (error.message ?: "网络/格式错误"))
        }
        return result
    }

    private fun withinBudget(
        id: String, replacement: BrowserAbpRules.Compiled, newEnabled: Boolean
    ): Boolean {
        var networkCount = if (newEnabled) replacement.supportedNetworkCount() else 0
        var cosmeticCount = if (newEnabled) replacement.supportedCosmeticCount() else 0
        for (item in items) {
            if (item.enabled && item.id != id) {
                networkCount += compiled[item.id]?.supportedNetworkCount() ?: 0
                cosmeticCount += compiled[item.id]?.supportedCosmeticCount() ?: 0
            }
        }
        return networkCount <= MAX_ACTIVE_NETWORK_RULES &&
            cosmeticCount <= MAX_ACTIVE_COSMETIC_RULES
    }

    private fun publish() {
        var networkCount = 0
        var cosmeticCount = 0
        val accepted = ArrayList<BrowserAbpRules.Compiled>()
        for (item in items) {
            if (!item.enabled) continue
            val list = compiled[item.id] ?: continue
            val nextNetwork = networkCount + list.supportedNetworkCount()
            val nextCosmetic = cosmeticCount + list.supportedCosmeticCount()
            if (nextNetwork > MAX_ACTIVE_NETWORK_RULES ||
                nextCosmetic > MAX_ACTIVE_COSMETIC_RULES) continue
            networkCount = nextNetwork
            cosmeticCount = nextCosmetic
            accepted.add(list)
        }
        live = accepted.toList()
        visible = items.toList()
        generation++
    }

    private fun loadMetadata(): List<Item> {
        return try {
            val array = JSONArray(preferences.getString(PREF_KEY, "[]"))
            buildList {
                for (i in 0 until array.length().coerceAtMost(BrowserAbpRules.MAX_SUBSCRIPTIONS)) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id")
                    if (!id.matches(Regex("[a-f0-9-]{36}"))) continue
                    val url = obj.optString("url").ifBlank { null }
                    if (url != null && safeHttpsUri(url) == null) continue
                    add(Item(
                        id = id,
                        title = obj.optString("title").take(100),
                        url = url,
                        enabled = obj.optBoolean("enabled", true),
                        updatedAt = obj.optLong("updated", 0),
                        checkedAt = obj.optLong("checked", 0),
                        supported = obj.optInt("supported", 0),
                        skipped = obj.optInt("skipped", 0),
                        lastError = obj.optString("error").take(160)
                    ))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveMetadata(value: List<Item>): Boolean {
        val array = JSONArray()
        for (item in value) {
            array.put(JSONObject().apply {
                put("id", item.id)
                put("title", item.title)
                put("url", item.url ?: "")
                put("enabled", item.enabled)
                put("updated", item.updatedAt)
                put("checked", item.checkedAt)
                put("supported", item.supported)
                put("skipped", item.skipped)
                put("error", item.lastError)
            })
        }
        return preferences.edit().putString(PREF_KEY, array.toString()).commit()
    }

    private fun fileFor(id: String): java.io.File =
        java.io.File(directory, "abp_$id.txt")

    private fun readContent(id: String): String? {
        return try {
            // openRead may recover the last good .bak after an interrupted
            // write. A base-file existence check would bypass that recovery.
            AtomicFile(fileFor(id)).openRead().use { readTextBounded(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun writeContent(id: String, text: String) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("无法创建规则目录")
        }
        val file = AtomicFile(fileFor(id))
        val output = file.startWrite()
        try {
            output.write(text.toByteArray(StandardCharsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    private fun download(initial: URI, automaticScope: Long? = null): String {
        var next = initial
        repeat(MAX_REDIRECTS + 1) { redirect ->
            requireAutomaticScope(automaticScope)
            val connection = (URL(next.toString()).openConnection()
                as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("Accept", "text/plain, */*;q=0.2")
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", "OmniFlow-Filter/0.3")
            }
            try {
                requireAutomaticScope(automaticScope)
                val status = connection.responseCode
                requireAutomaticScope(automaticScope)
                if (status in 300..399 && status != 304) {
                    if (redirect >= MAX_REDIRECTS) {
                        throw IllegalArgumentException("订阅重定向次数过多")
                    }
                    val location = connection.getHeaderField("Location")
                        ?: throw IllegalArgumentException("重定向缺少位置")
                    next = safeHttpsUri(next.resolve(location).toString())
                        ?: throw IllegalArgumentException("订阅跳转到非 HTTPS 地址")
                    return@repeat
                }
                if (status != 200) throw IllegalArgumentException("HTTP $status")
                if (connection.contentLengthLong > BrowserAbpRules.MAX_BYTES) {
                    throw IllegalArgumentException("远程订阅超过 32 MiB")
                }
                return connection.inputStream.use { readTextBounded(it, automaticScope) }
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalArgumentException("订阅重定向失败")
    }

    private fun readTextBounded(input: java.io.InputStream, automaticScope: Long? = null): String {
        val buffer = ByteArray(16 * 1024)
        val out = ByteArrayOutputStream()
        var length = 0
        while (true) {
            requireAutomaticScope(automaticScope)
            val count = input.read(buffer)
            if (count < 0) break
            length += count
            if (length > BrowserAbpRules.MAX_BYTES) {
                throw IllegalArgumentException("订阅超过 32 MiB 文件上限")
            }
            out.write(buffer, 0, count)
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString()
            .removePrefix("\uFEFF")
    }

    private fun safeHttpsUri(value: String?): URI? {
        if (value.isNullOrBlank() || value.length > 2048) return null
        return try {
            val uri = URI(value.trim())
            if (!uri.scheme.equals("https", ignoreCase = true) ||
                uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
                uri.fragment != null || uri.port !in listOf(-1, 443)) return null
            uri
        } catch (_: Exception) {
            null
        }
    }

    private fun respond(
        callback: (OperationResult) -> Unit, success: Boolean, message: String
    ) {
        main.post { callback(OperationResult(success, message)) }
    }
}
