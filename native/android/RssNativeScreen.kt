package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Native-only RSS workspace. A signed ZIP cannot carry Dart AOT screens.
 * No Browser, Notes or Home implementation is linked into this module.
 */
class RssNativeScreen(host: ModuleHostActivity, private val route: String) : HostedModuleScreen(host) {
    companion object {
        const val EXTRA_ARTICLE_ID = "omniflow.rss.articleId"
        private const val IMPORT_OPML = 7017
        private const val EXPORT_OPML = 7018
        private const val MAX_OPML_BYTES = 256 * 1024
        private val noteLock = Any()
    }
    private val store = RssStateStore(host.applicationContext)
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "rss-screen-task").apply { isDaemon = true }
    }
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val periodicRefresh = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            schedule("auto_${System.currentTimeMillis()}")
            refreshHandler.postDelayed(this, 15 * 60_000L)
        }
    }
    private var selectedFolder = "全部"
    private var query = ""
    private var unreadOnly = false
    private var starredOnly = false
    private var editingId: String? = null
    private var articleId: String = ""
    private var status = ""

    private fun title(text: String): TextView = TextView(host).apply {
        this.text = text
        textSize = 20f
        setTextColor(Color.rgb(23, 37, 48))
        setPadding(8, 18, 8, 10)
    }
    private fun line(text: String): TextView = TextView(host).apply {
        this.text = text
        textSize = 15f
        setTextColor(Color.rgb(49, 62, 73))
        setPadding(8, 8, 8, 8)
    }
    private fun field(hint: String, value: String = ""): EditText = EditText(host).apply {
        setSingleLine(true)
        this.hint = hint
        setText(value)
        textSize = 15f
    }
    private fun button(label: String, action: () -> Unit): Button = Button(host).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }
    private fun row(vararg views: View): LinearLayout = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { view -> addView(view, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) }
    }
    private fun navigation(destination: String, article: String? = null) {
        val outgoing = ModuleHostActivity.intentFor(host, "rss", destination)
        if (article != null) outgoing.putExtra(EXTRA_ARTICLE_ID, article)
        try { host.startActivity(outgoing) }
        catch (_: Exception) { toast("MODULE_ROUTE_UNAVAILABLE") }
    }
    private fun toast(message: String) {
        if (!host.isFinishing && !host.isDestroyed)
            Toast.makeText(host, message.take(90), Toast.LENGTH_SHORT).show()
    }
    private fun schedule(token: String) {
        try {
            host.startService(ModuleHostService.intentFor(host, "rss", "refresh", token))
            status = "已请求刷新；实际结果以来源状态为准。"
        } catch (_: Exception) { status = "REFRESH_HOST_UNAVAILABLE" }
        toast(status)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        articleId = state?.getString(EXTRA_ARTICLE_ID)
            ?: intent.getStringExtra(EXTRA_ARTICLE_ID).orEmpty()
        render()
    }
    override fun onResume() {
        if (route in setOf("feeds", "cards")) {
            refreshHandler.removeCallbacks(periodicRefresh)
            schedule("auto_${System.currentTimeMillis()}")
            refreshHandler.postDelayed(periodicRefresh, 15 * 60_000L)
        }
        render()
    }
    override fun onPause() {
        refreshHandler.removeCallbacks(periodicRefresh)
        super.onPause()
    }
    override fun onSaveInstanceState(state: Bundle) {
        state.putString(EXTRA_ARTICLE_ID, articleId)
    }
    override fun onDestroy() {
        refreshHandler.removeCallbacks(periodicRefresh)
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun render() {
        if (isFinishing || isDestroyed) return
        val scroll = ScrollView(host)
        val column = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(247, 249, 251))
            setPadding(16, 20, 16, 32)
        }
        scroll.addView(column)
        column.addView(title("OmniFlow · RSS / 信息卡"))
        column.addView(row(
            button("订阅") { navigation("feeds") },
            button("来源") { navigation("sources") },
            button("信息卡") { navigation("cards") }))
        try {
            if (status.isNotEmpty()) column.addView(line(status))
            when (route) {
                "feeds" -> feeds(column)
                "sources" -> sources(column)
                "article" -> article(column)
                "cards" -> cards(column)
                else -> column.addView(line("UNSUPPORTED_RSS_ROUTE"))
            }
        } catch (error: RssDomainFailure) {
            column.addView(line("数据异常：${error.code}。原始文件未被覆盖。"))
        } catch (_: Exception) {
            column.addView(line("数据读取失败，请检查存储权限或恢复备份。"))
        }
        setContentView(scroll)
    }

    private fun feeds(root: LinearLayout) {
        val config = store.config()
        val cache = store.cache()
        val folders = listOf("全部") + config.sources.map { it.folder }.distinct().sorted()
        val search = field("搜索标题、正文", query)
        root.addView(search)
        root.addView(row(button("搜索") { query = search.text.toString().trim().take(100); render() },
            button("清空") { query = ""; render() }))
        root.addView(row(button("未读：${if (unreadOnly) "开" else "关"}") {
            unreadOnly = !unreadOnly; render()
        }, button("收藏：${if (starredOnly) "开" else "关"}") {
            starredOnly = !starredOnly; render()
        }))
        root.addView(button("分类：$selectedFolder（切换）") {
            val index = folders.indexOf(selectedFolder).coerceAtLeast(0)
            selectedFolder = folders[(index + 1) % folders.size]
            render()
        })
        root.addView(row(button("刷新") {
            schedule("manual_${System.currentTimeMillis()}"); render()
        }, button("导入 OPML") { pickOpml() }, button("导出 OPML") { exportOpml() }))
        val selectedIds = config.sources.filter {
            selectedFolder == "全部" || it.folder == selectedFolder
        }.map { it.id }.toSet()
        val sourcesById = config.sources.associateBy { it.id }
        val filtered = cache.articles.asReversed().filter {
            it.sourceId in selectedIds &&
                (!unreadOnly || it.id !in config.read) &&
                (!starredOnly || it.id in config.favorites) &&
                (query.isEmpty() || it.title.contains(query, true) ||
                    it.body.contains(query, true))
        }.take(200)
        root.addView(line("订阅 ${config.sources.count { it.kind == "rss" }} · 文章 ${filtered.size}（本地缓存）"))
        if (filtered.isNotEmpty()) root.addView(button("将当前筛选结果批量标记已读") {
            store.markRead(filtered.map { it.id }); render()
        })
        if (config.sources.isEmpty()) root.addView(line("尚无订阅，请进入「来源」添加 HTTPS RSS/Atom。"))
        if (filtered.isEmpty() && config.sources.isNotEmpty()) root.addView(line(
            "暂无匹配文章。可手动刷新；离线时会保留上次成功的内容。"))
        for (item in filtered) {
            val read = item.id in config.read
            val starred = item.id in config.favorites
            root.addView(button(
                "${if (read) "○" else "●"} ${item.title}\n" +
                    "${sourcesById[item.sourceId]?.title ?: "未知来源"} · ${item.published}"
            ) { navigation("article", item.id) })
            root.addView(row(button(if (starred) "取消收藏" else "收藏") {
                store.markRead(listOf(item.id), !starred); render()
            }, button("标记已读") {
                store.markRead(listOf(item.id)); render()
            }))
        }
        for (source in config.sources) {
            if (source.id !in selectedIds) continue
            val s = cache.status[source.id]
            val error = when {
                s == null -> "尚未刷新"
                s.inFlight && !RssRefresh.isBusy() -> "INTERRUPTED：上次刷新未完成"
                s.inFlight -> "正在刷新"
                s.error.isNotBlank() -> s.error
                else -> "已更新"
            }
            root.addView(line("${source.title} · $error · ${s?.fetchedAt ?: 0}"))
        }
    }

    private fun sources(root: LinearLayout) {
        val config = store.config()
        root.addView(title(if (editingId == null) "添加来源" else "编辑来源"))
        val old = config.sources.firstOrNull { it.id == editingId }
        val name = field("名称", old?.title.orEmpty())
        val url = field("HTTPS RSS/API 地址", old?.endpoint.orEmpty())
        val folder = field("分类（可自定义）", old?.folder ?: "未分类")
        val interval = field("刷新分钟：0 / 15 / 30 / 60", (old?.refreshMinutes ?: 30).toString())
        val include = field("包含关键词（逗号分隔）", old?.include.orEmpty())
        val exclude = field("排除关键词（逗号分隔）", old?.exclude.orEmpty())
        val kind = field("类型：rss 或 api", old?.kind ?: "rss")
        val metric = field("API 指标路径，如 data.remaining", old?.metricPath ?: "data.remaining")
        listOf(name,url,folder,interval,include,exclude,kind,metric).forEach(root::addView)
        root.addView(row(button("保存来源") {
            try {
                val endpoint = RssDomain.publicHttps(url.text.toString()).toASCIIString()
                if (editingId == null && config.sources.any { it.endpoint == endpoint })
                    throw RssDomainFailure("SUBSCRIPTION_DUPLICATE")
                val item = RssSubscription(
                    id = editingId ?: RssDomain.identity(endpoint),
                    title = name.text.toString(), endpoint = endpoint,
                    folder = folder.text.toString(),
                    refreshMinutes = interval.text.toString().toIntOrNull() ?: -1,
                    include = include.text.toString(), exclude = exclude.text.toString(),
                    kind = kind.text.toString().trim().lowercase(),
                    metricPath = metric.text.toString().trim())
                store.upsert(item)
                editingId = null
                status = "来源已保存（本地数据）。"
                render()
            } catch (error: RssDomainFailure) { toast(error.code) }
        }, button("取消编辑") { editingId = null; render() }))
        root.addView(title("已有来源 · ${config.sources.size}"))
        for (source in config.sources) {
            root.addView(line("${source.title} · ${source.kind} · ${source.folder}\n" +
                "每 ${source.refreshMinutes} 分钟（0 关闭自动）"))
            root.addView(row(button("编辑") { editingId = source.id; render() },
                button("删除") {
                    AlertDialog.Builder(host).setTitle("删除「${source.title}」？")
                        .setMessage("将删除此来源及其可重建缓存，不影响其他订阅。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除") { _, _ ->
                            try { store.remove(source.id); editingId = null; render() }
                            catch (error: RssDomainFailure) { toast(error.code) }
                        }.show()
                }))
        }
    }

    private fun cards(root: LinearLayout) {
        val config = store.config()
        val cache = store.cache()
        root.addView(line("卡片由 RSS 模块维护。Home 缺失时仍可使用。"))
        root.addView(button("刷新卡片") {
            schedule("manual_${System.currentTimeMillis()}"); render()
        })
        if (config.sources.isEmpty()) root.addView(line("暂无卡片。先到「来源」添加 RSS 或公开 HTTPS API。"))
        for (source in config.sources) {
            val s = cache.status[source.id]
            root.addView(title(source.title + if (source.kind == "api") " · API" else " · RSS"))
            root.addView(line("分类：${source.folder} · 更新时间：${s?.fetchedAt ?: 0}"))
            val code = when {
                s == null -> "NOT_REFRESHED"
                s.inFlight && !RssRefresh.isBusy() -> "INTERRUPTED"
                s.inFlight -> "REFRESHING"
                else -> s.error
            }
            if (code.isNotBlank()) root.addView(line("状态：$code"))
            if (source.kind == "api") {
                root.addView(line("指标（${source.metricPath}）：${s?.value ?: "—"}"))
            } else {
                for (item in cache.articles.filter { it.sourceId == source.id }.take(3))
                    root.addView(button(item.title) { navigation("article", item.id) })
            }
            if (s != null && s.history.isNotEmpty()) {
                root.addView(line("最近成功记录：\n" + s.history.joinToString("\n")))
            }
        }
    }

    private fun article(root: LinearLayout) {
        val config = store.config()
        val item = store.cache().articles.firstOrNull { it.id == articleId }
        if (item == null) { root.addView(line("ARTICLE_NOT_FOUND：文章已从缓存清理。")); return }
        if (item.id !in config.read) store.markRead(listOf(item.id))
        root.addView(title(item.title))
        root.addView(line("来源：${config.sources.firstOrNull { it.id == item.sourceId }?.title ?: "已移除"}"))
        root.addView(line("发布时间：${item.published}"))
        root.addView(line(item.body.ifBlank { "此信息源未提供正文摘要，可以选择在浏览器打开原文。" }))
        root.addView(row(button("复制") { copy(item.body.ifBlank { item.url }) },
            button("分享") { share(item) }))
        root.addView(row(button("打开原文") { openArticle(item, false) },
            button("Browser Reader") { openArticle(item, true) }))
        root.addView(button("保存到 Notes（需要已安装并确认）") {
            AlertDialog.Builder(host).setTitle("保存文章到笔记？")
                .setMessage("保存当前已获取的正文或链接，不会在后台抓取原文。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认保存") { _, _ -> saveNote(item) }.show()
        })
        val favorite = item.id in config.favorites
        root.addView(button(if (favorite) "取消收藏" else "收藏") {
            store.markRead(listOf(item.id), !favorite); render()
        })
    }

    private fun copy(content: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("RSS", content))
        toast("已复制到剪贴板")
    }
    private fun share(item: RssArticle) {
        val text = listOf(item.title, item.url, item.body.take(5000))
            .filter { it.isNotEmpty() }.joinToString("\n\n")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
        }
        try { host.startActivity(Intent.createChooser(intent, "分享文章")) }
        catch (_: Exception) { toast("SHARE_UNAVAILABLE") }
    }
    private fun openArticle(item: RssArticle, reader: Boolean) {
        if (item.url.isEmpty()) { toast("此条目没有安全的 HTTPS 链接"); return }
        val uri = try { RssDomain.publicHttps(item.url) }
            catch (_: RssDomainFailure) { toast("INVALID_ARTICLE_URL"); return }
        try {
            if (ModulePreferences.isEnabled(host, "browser")) {
                host.startActivity(Intent(host, BrowserHostActivity::class.java).apply {
                    putExtra("omniflow.browserUrl", uri.toASCIIString())
                    putExtra("omniflow.browser.openReader", reader)
                })
            } else {
                host.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW,
                    Uri.parse(uri.toASCIIString())), "选择浏览器"))
            }
        } catch (_: Exception) { toast("BROWSER_UNAVAILABLE：可复制链接") }
    }

    private fun saveNote(item: RssArticle) {
        if (!ModulePreferences.isEnabled(host, "notes")) {
            toast("NOTES_NOT_INSTALLED：请复制或分享")
            return
        }
        val app = host.applicationContext
        worker.execute {
            synchronized(noteLock) {
            val pref = app.getSharedPreferences("omniflow_rss_note_outbox_v1", Context.MODE_PRIVATE)
            val id: String
            val timestamp: Long
            synchronized(noteLock) {
                id = pref.getString(item.id + "_id", null) ?: UUID.randomUUID().toString()
                timestamp = pref.getLong(item.id + "_time", 0L).takeIf { it > 0 }
                    ?: System.currentTimeMillis()
                if (!pref.edit().putString(item.id + "_id", id)
                        .putLong(item.id + "_time", timestamp).commit()) {
                    host.runOnUiThread { toast("SAVE_INTENT_NOT_DURABLE") }
                    return@execute
                }
                if (pref.getBoolean(item.id + "_saved", false)) {
                    host.runOnUiThread { toast("此文章已提交过笔记保存") }
                    return@execute
                }
            }
            val result = try {
                if (!ModulePreferences.isEnabled(app, "notes")) throw ModulePortFailure("MODULE_DISABLED")
                OptionalFeaturePorts.notes(app).saveUserConfirmed(
                    app, id, timestamp, item.title,
                    if (item.body.isNotBlank())
                        "${item.body}\n\n原始来源：${item.url}"
                    else item.url, item.body.isBlank())
                if (!pref.edit().putBoolean(item.id + "_saved", true).commit())
                    "SAVE_COMMITTED_RECEIPT_UNCERTAIN"
                else "SAVE_CONFIRMED"
            } catch (failure: ModulePortFailure) { failure.code }
              catch (_: Exception) { "SAVE_UNCERTAIN_CHECK_NOTES" }
            host.runOnUiThread { if (!isDestroyed) toast(result) }
            }
        }
    }

    private fun pickOpml() {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "text/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/xml",
                    "application/xml", "text/x-opml", "text/plain"))
            }, IMPORT_OPML)
        } catch (_: Exception) { toast("PICKER_UNAVAILABLE") }
    }
    private fun exportOpml() {
        try {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = "text/xml"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_TITLE, "omniflow-subscriptions.opml")
            }, EXPORT_OPML)
        } catch (_: Exception) { toast("EXPORT_PICKER_UNAVAILABLE") }
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode !in listOf(IMPORT_OPML, EXPORT_OPML) ||
            resultCode != RESULT_OK || data?.data?.scheme != "content") return
        val uri = data.data ?: return
        worker.execute {
            val result = try {
                if (requestCode == IMPORT_OPML) {
                    val bytes = contentResolver.openInputStream(uri)?.use { stream ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw RssDomainFailure("CANCELLED")
                            val count = stream.read(buffer)
                            if (count < 0) break
                            if (output.size() + count > MAX_OPML_BYTES)
                                throw RssDomainFailure("OPML_TOO_LARGE")
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    } ?: throw RssDomainFailure("OPML_READ_FAILED")
                    val (added, duplicates) = store.importOpml(String(bytes, Charsets.UTF_8))
                    "已导入 $added 个订阅；重复 $duplicates 个"
                } else {
                    val sources = store.config().sources
                    val skipped = sources.count { it.kind == "rss" &&
                        RssDomain.publicHttps(it.endpoint).rawQuery != null }
                    val contents = RssDomain.encodeOpml(sources)
                    if (contents.toByteArray(Charsets.UTF_8).size > MAX_OPML_BYTES)
                        throw RssDomainFailure("OPML_TOO_LARGE")
                    contentResolver.openOutputStream(uri, "wt")?.use {
                        it.write(contents.toByteArray(Charsets.UTF_8))
                        it.flush()
                    } ?: throw RssDomainFailure("OPML_WRITE_FAILED")
                    if (skipped == 0) "OPML 已导出" else
                        "OPML 已导出；$skipped 个含私密查询的源已跳过"
                }
            } catch (failure: RssDomainFailure) { failure.code }
            catch (_: Exception) { "OPML_OPERATION_FAILED" }
            host.runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    status = result
                    render()
                }
            }
        }
    }
}
