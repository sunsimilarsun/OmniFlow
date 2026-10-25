package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.app.role.RoleManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.util.LruCache
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Optional Android HOME entry; NEVER a second Router or an application-wide
 * launcher replacement. No Flutter, WebView, Media3 or networking on startup.
 * The old desktop's Home role remains unchanged until the user chooses us.
 */
class OmniHomeActivity : Activity() {
    companion object {
        const val EXTRA_PREVIEW = "dev.omniflow.home.PREVIEW"
        private const val REQUEST_BIND = 4101
        private const val REQUEST_CONFIGURE = 4102
        private const val REQUEST_HOME = 3101
    }
    private var isPreview = false
    private data class HomeApp(val info: LauncherActivityInfo, val label: String)
    private val main = Handler(Looper.getMainLooper())
    private val loader = Executors.newSingleThreadExecutor { r ->
        Thread(r, "omniflow-home-apps").apply { isDaemon = true }
    }
    private val layout by lazy { HomeLayoutStore(this) }
    private val launcher by lazy { getSystemService(LAUNCHER_APPS_SERVICE) as LauncherApps }
    private var apps: List<HomeApp> = emptyList()
    private var generation = 0
    private var drawerOpen = false
    private var lastRefreshAt = 0L
    // Cache only a limited number of requested icons, not all installed apps.
    private val iconCache = LruCache<String, Drawable>(64)
    private lateinit var root: LinearLayout
    private var adapter: AppListAdapter? = null
    private val widgetManager by lazy { AppWidgetManager.getInstance(this) }
    private val widgetHost by lazy { AppWidgetHost(this, 41201) }
    private var widgetListening = false
    private var pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var pendingWidgetPage = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isPreview = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(110, 14, 24, 32))
        }
        setContentView(root)
        pendingWidgetId = savedInstanceState?.getInt("pendingWidgetId",
            AppWidgetManager.INVALID_APPWIDGET_ID) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        pendingWidgetPage = savedInstanceState?.getInt("pendingWidgetPage", 0) ?: 0
        showHome()
        loadApps()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // A system HOME intent supersedes a previous settings preview.
        isPreview = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        showHome()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("pendingWidgetId", pendingWidgetId)
        outState.putInt("pendingWidgetPage", pendingWidgetPage)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        // No AppWidgetHost binder work on a Home that has no widgets.
        if ((0 until layout.pageCount).any { layout.widgets(it).isNotEmpty() }) {
            startWidgetListening()
        }
    }

    override fun onStop() {
        if (widgetListening) {
            widgetHost.stopListening()
            widgetListening = false
        }
        super.onStop()
    }

    private fun startWidgetListening() {
        if (widgetListening) return
        runCatching { widgetHost.startListening() }
            .onSuccess { widgetListening = true }
    }

    override fun onResume() {
        super.onResume()
        // Refresh only when returning after a reasonable interval; never
        // enumerate applications synchronously on Home's first frame.
        if (android.os.SystemClock.elapsedRealtime() - lastRefreshAt > 30000L) loadApps()
    }

    override fun onDestroy() {
        generation++
        loader.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Handled for compatibility with Android devices without predictive back.")
    override fun onBackPressed() {
        if (drawerOpen) {
            showHome()
        } else if (layout.currentPage != 0) {
            layout.currentPage = 0
            showHome()
        } else if (isPreview) {
            // Explicit preview must be escapable without changing HOME role.
            finish()
        } else {
            // Real HOME must not finish into a blank screen.
            showHome()
        }
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
    private fun button(text: String, action: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(14), dp(12), dp(14))
        setOnClickListener { action() }
    }
    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        textSize = 21f
        setTextColor(Color.WHITE)
        setPadding(dp(18), dp(12), dp(8), dp(12))
    }
    private fun message(text: String) = TextView(this).apply {
        this.text = text
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setPadding(dp(22), dp(25), dp(22), dp(25))
    }

    private fun showHome() {
        drawerOpen = false
        adapter = null
        root.removeAllViews()
        val bar = row()
        bar.addView(heading("OmniFlow Home"), LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Keep a narrow header usable on small-screen Android devices.
        if (isPreview) bar.addView(button("返回") { finish() })
        bar.addView(button("选项") { showHomeMenu() })
        root.addView(bar)

        val content = ScrollView(this).apply { isFillViewport = true }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        content.addView(body)
        root.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val nav = row()
        nav.addView(button("‹") {
            if (layout.currentPage > 0) { layout.currentPage--; showHome() }
        }, LinearLayout.LayoutParams(dp(52), dp(56)))
        nav.addView(message("桌面 ${layout.currentPage + 1} / ${layout.pageCount}"),
            LinearLayout.LayoutParams(0, dp(56), 1f))
        nav.addView(button("›") {
            if (layout.currentPage + 1 < layout.pageCount) { layout.currentPage++; showHome() }
        }, LinearLayout.LayoutParams(dp(52), dp(56)))
        body.addView(nav)

        val byKey = apps.associateBy { it.info.componentName.flattenToString() }
        val pinned = layout.pins(layout.currentPage).mapNotNull(byKey::get)
        if (pinned.isEmpty()) body.addView(message(
            "当前页面尚无固定应用。\n打开「全部应用」，长按应用即可固定到此页。"))
        val columns = layout.columns
        for (chunk in pinned.chunked(columns)) {
            val appRow = row()
            for (app in chunk) appRow.addView(tile(app), LinearLayout.LayoutParams(
                0, dp(114), 1f))
            repeat(columns - chunk.size) {
                appRow.addView(View(this), LinearLayout.LayoutParams(0, dp(114), 1f))
            }
            body.addView(appRow)
        }

        // These are actions, not first-frame mail/feed synchronization.
        val communication = row()
        communication.addView(button("邮件") { showMailOptions() },
            LinearLayout.LayoutParams(0, dp(54), 1f))
        communication.addView(button("RSS / 信息") { openInfoHub() },
            LinearLayout.LayoutParams(0, dp(54), 1f))
        body.addView(communication)
        val summary = HomeSnapshotStore.read(this)
        body.addView(heading("信息卡片 · 本地缓存"))
        body.addView(message(if (summary.rss.isEmpty()) "RSS：暂无缓存"
            else "RSS：\n" + summary.rss))
        body.addView(message("Gmail：" + if (summary.gmail < 0) "未连接"
            else "未读 " + summary.gmail))
        body.addView(message("Outlook：" + if (summary.outlook < 0) "未连接"
            else "未读 " + summary.outlook))
        body.addView(message(if (summary.lastUpdate <= 0L) "同步状态：尚无缓存"
            else "上次缓存更新：" + android.text.format.DateFormat.format(
                "yyyy-MM-dd HH:mm", summary.lastUpdate).toString()))
        renderWidgets(body)
        val dock = row().apply { setBackgroundColor(Color.argb(110, 18, 29, 38)) }
        dock.addView(button("搜索") { startActivity(Intent(this, RouterEntryActivity::class.java)) },
            LinearLayout.LayoutParams(0, dp(65), 1f))
        dock.addView(button("全部应用") { showDrawer() },
            LinearLayout.LayoutParams(0, dp(65), 1f))
        dock.addView(button("浏览器") {
            startActivity(Intent(this, BrowserActivity::class.java))
        }, LinearLayout.LayoutParams(0, dp(65), 1f))
        dock.addView(button("设置") {
            startActivity(Intent(this, MainActivity::class.java))
        }, LinearLayout.LayoutParams(0, dp(65), 1f))
        root.addView(dock)
    }

    private fun renderWidgets(body: LinearLayout) {
        for (id in layout.widgets(layout.currentPage)) {
            val widget = widgetManager.getAppWidgetInfo(id)
            val frame = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6), dp(8), dp(6), dp(8))
            }
            val top = row()
            top.addView(message(widget?.label ?: "组件暂时不可用"),
                LinearLayout.LayoutParams(0, dp(48), 1f))
            top.addView(button("移除") {
                AlertDialog.Builder(this).setTitle("移除桌面组件？")
                    .setMessage("只移除 OmniFlow 桌面上的此组件，不卸载来源应用。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("移除") { _, _ ->
                        layout.removeWidget(layout.currentPage, id)
                        runCatching { widgetHost.deleteAppWidgetId(id) }
                        showHome()
                    }.show()
            })
            frame.addView(top)
            if (widget != null) {
                val hosted = runCatching { widgetHost.createView(this, id, widget) }.getOrNull()
                if (hosted != null) {
                    frame.addView(hosted, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(175)))
                } else frame.addView(message("组件无法加载，可移除后重新添加"))
            }
            body.addView(frame)
        }
    }

    private fun selectWidget() {
        if (layout.widgets(layout.currentPage).size >= 3) {
            toast("当前页最多 3 个组件")
            return
        }
        val options = runCatching {
            widgetManager.getInstalledProvidersForProfile(Process.myUserHandle())
                .sortedBy { it.label.lowercase() }
        }.getOrElse {
            toast("无法获取系统组件目录")
            return
        }
        if (options.isEmpty()) { toast("系统中没有可用组件"); return }
        AlertDialog.Builder(this).setTitle("选择第三方 Widget")
            .setItems(options.map { it.label }.toTypedArray()) { _, which ->
                beginWidgetBinding(options[which])
            }.show()
    }

    private fun beginWidgetBinding(provider: AppWidgetProviderInfo) {
        pendingWidgetPage = layout.currentPage
        val id = runCatching { widgetHost.allocateAppWidgetId() }.getOrElse {
            toast("无法分配组件编号")
            return
        }
        pendingWidgetId = id
        try {
            if (widgetManager.bindAppWidgetIdIfAllowed(id, provider.profile,
                    provider.provider, null)) {
                configureWidget(id)
            } else {
                val bind = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider.provider)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, provider.profile)
                startActivityForResult(bind, REQUEST_BIND)
            }
        } catch (error: Exception) {
            discardPendingWidget()
            toast("系统不支持当前 Widget 绑定流程")
        }
    }

    private fun configureWidget(id: Int) {
        val info = widgetManager.getAppWidgetInfo(id)
        if (info == null) { discardPendingWidget(); toast("组件绑定失败"); return }
        if (info.configure != null) {
            try {
                widgetHost.startAppWidgetConfigureActivityForResult(
                    this, id, 0, REQUEST_CONFIGURE, null)
            } catch (error: Exception) {
                discardPendingWidget()
                toast("无法打开 Widget 配置页面")
            }
        } else commitWidget(id)
    }

    private fun commitWidget(id: Int) {
        if (!layout.addWidget(pendingWidgetPage, id)) {
            discardPendingWidget()
            toast("组件数量已满或桌面页已移除")
            return
        }
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        layout.currentPage = pendingWidgetPage
        startWidgetListening()
        showHome()
    }

    private fun discardPendingWidget() {
        val id = pendingWidgetId
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
            runCatching { widgetHost.deleteAppWidgetId(id) }
        }
    }

    @Deprecated("Legacy activity results used for platform Widget bind/configure UI.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_HOME) {
            showHome()
            return
        }
        if (requestCode != REQUEST_BIND && requestCode != REQUEST_CONFIGURE) return
        val id = pendingWidgetId
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
        // The pending host id is authoritative; never accept an unrelated id.
        if (resultCode != RESULT_OK ||
            (data?.hasExtra(AppWidgetManager.EXTRA_APPWIDGET_ID) == true &&
             data.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id) != id)) {
            discardPendingWidget()
            showHome()
            return
        }
        if (requestCode == REQUEST_BIND) configureWidget(id) else commitWidget(id)
    }

    private fun toast(text: String) = android.widget.Toast.makeText(
        this, text, android.widget.Toast.LENGTH_SHORT).show()

    private fun bindIcon(target: ImageView, app: HomeApp) {
        val key = app.info.componentName.flattenToString()
        target.tag = key
        val cached = iconCache.get(key)
        if (cached != null) {
            target.setImageDrawable(cached)
            return
        }
        target.setImageResource(android.R.drawable.sym_def_app_icon)
        loader.execute {
            val icon = runCatching { app.info.getIcon(0) }.getOrNull()
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (icon != null) iconCache.put(key, icon)
                // ListView may have recycled this icon slot.
                if (target.tag == key && icon != null) target.setImageDrawable(icon)
            }
        }
    }

    private fun tile(app: HomeApp): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(3), dp(6), dp(3), dp(6))
        addView(ImageView(this@OmniHomeActivity).apply {
            bindIcon(this, app)
        }, LinearLayout.LayoutParams(dp(47), dp(47)))
        addView(TextView(this@OmniHomeActivity).apply {
            text = app.label
            textSize = 12f
            maxLines = 2
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(5), 0, 0)
        })
        setOnClickListener { launch(app) }
        setOnLongClickListener {
            AlertDialog.Builder(this@OmniHomeActivity)
                .setTitle(app.label)
                .setItems(arrayOf("从当前桌面移除")) { _, _ ->
                    layout.unpin(layout.currentPage, app.info.componentName)
                    showHome()
                }.show()
            true
        }
    }

    private fun showDrawer() {
        drawerOpen = true
        root.removeAllViews()
        val topBar = row()
        topBar.addView(button("‹ 桌面") { showHome() })
        topBar.addView(heading("全部应用"))
        root.addView(topBar)
        val input = EditText(this).apply {
            hint = "查找应用"
            setSingleLine(true)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(Color.WHITE)
            setTextColor(Color.BLACK)
        }
        root.addView(input)
        val list = ListView(this).apply {
            dividerHeight = 0
            setBackgroundColor(Color.argb(235, 250, 250, 250))
        }
        val freshAdapter = AppListAdapter()
        adapter = freshAdapter
        list.adapter = freshAdapter
        list.setOnItemClickListener { _, _, position, _ ->
            freshAdapter.getItem(position)?.let(::launch)
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            val app = freshAdapter.getItem(position) ?: return@setOnItemLongClickListener true
            val added = layout.pin(layout.currentPage, app.info.componentName)
            android.widget.Toast.makeText(this,
                if (added) "已固定至第 NaN 页" else "已固定或当前页已满",
                android.widget.Toast.LENGTH_SHORT).show()
            true
        }
        root.addView(list, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, x: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                freshAdapter.filter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private inner class AppListAdapter : BaseAdapter() {
        private var filtered = apps
        private var term = ""
        override fun getCount(): Int = filtered.size
        override fun getItem(position: Int): HomeApp? = filtered.getOrNull(position)
        override fun getItemId(position: Int): Long = position.toLong()
        fun filter(text: String) {
            term = text.trim()
            filtered = if (term.isEmpty()) apps else apps.filter {
                it.label.contains(term, ignoreCase = true) ||
                    it.info.componentName.packageName.contains(term, ignoreCase = true)
            }
            notifyDataSetChanged()
        }
        fun refresh() = filter(term)
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val cell = (recycled as? LinearLayout) ?: LinearLayout(this@OmniHomeActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), dp(8), dp(18), dp(8))
                addView(ImageView(this@OmniHomeActivity), LinearLayout.LayoutParams(dp(42), dp(42)))
                addView(TextView(this@OmniHomeActivity).apply {
                    textSize = 16f
                    setTextColor(Color.rgb(28, 38, 49))
                    setPadding(dp(16), 0, 0, 0)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
            val app = filtered[position]
            bindIcon(cell.getChildAt(0) as ImageView, app)
            (cell.getChildAt(1) as TextView).text = app.label
            return cell
        }
    }

    private fun loadApps() {
        val token = ++generation
        lastRefreshAt = android.os.SystemClock.elapsedRealtime()
        loader.execute {
            val loaded = runCatching {
                launcher.getActivityList(null, Process.myUserHandle())
                    .map { info ->
                        HomeApp(info, info.label.toString())
                    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
            }
            main.post {
                if (isFinishing || isDestroyed || token != generation) return@post
                loaded.onSuccess { result ->
                    val changed = apps.size != result.size || apps.zip(result).any {
                        (a, b) -> a.label != b.label ||
                            a.info.componentName != b.info.componentName
                    }
                    apps = result
                    if (changed) iconCache.evictAll()
                    // Do not recreate hosted Widgets on a no-op foreground resume.
                    if (drawerOpen) adapter?.refresh() else if (changed) showHome()
                }.onFailure {
                    if (apps.isEmpty()) {
                        android.widget.Toast.makeText(this,
                            "读取应用列表失败，可在系统设置中切换桌面应用", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun launch(app: HomeApp) {
        try {
            launcher.startMainActivity(app.info.componentName, app.info.user, null, null)
        } catch (e: SecurityException) {
            showLaunchError(app.label)
        } catch (e: ActivityNotFoundException) {
            showLaunchError(app.label)
            loadApps()
        } catch (e: IllegalStateException) {
            showLaunchError(app.label)
        }
    }

    private fun showLaunchError(name: String) {
        AlertDialog.Builder(this).setTitle("无法打开应用")
            .setMessage("无法启动「$name」，不会自动改用其他应用。")
            .setPositiveButton("确定", null).show()
    }

    private fun openInfoHub() {
        try {
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_DESTINATION, "info_hub")
            })
        } catch (error: Exception) {
            toast("无法打开 RSS 信息面板")
        }
    }

    private fun showMailOptions() {
        AlertDialog.Builder(this)
            .setTitle("邮件")
            .setItems(arrayOf("打开邮件客户端", "撰写邮件", "只读聚合邮箱")) { _, choice ->
                if (choice == 2) {
                    try {
                        startActivity(Intent(this, MainActivity::class.java).apply {
                            putExtra(MainActivity.EXTRA_DESTINATION, "mail")
                        })
                    } catch (_: Exception) { toast("无法打开只读邮箱") }
                    return@setItems
                }
                try {
                    // System-chosen email handler; no implicit switch from a
                    // separately configured OmniFlow route.
                    startActivity(if (choice == 0) MailActions.inboxIntent()
                                  else MailActions.composeIntent())
                } catch (error: Exception) {
                    AlertDialog.Builder(this)
                        .setTitle("没有可用的邮件应用")
                        .setMessage("请先安装或配置能够处理此邮件操作的客户端。OmniFlow 不会自动选择其它操作。")
                        .setPositiveButton("确定", null).show()
                }
            }.show()
    }

    private fun showHomeMenu() {
        AlertDialog.Builder(this).setTitle("OmniFlow Home")
            .setItems(arrayOf("添加第三方 Widget", "调整页面与网格", "设为默认桌面")) {
                _, which ->
                when (which) {
                    0 -> selectWidget()
                    1 -> showLayoutOptions()
                    2 -> requestHomeRole()
                }
            }.show()
    }

    private fun showLayoutOptions() {
        val choices = arrayOf("3 列", "4 列", "5 列", "6 列", "新增桌面页（最多 5 页）",
            "删除最后一页（必须为空）")
        AlertDialog.Builder(this).setTitle("桌面布局")
            .setItems(choices) { _, which ->
                when (which) {
                    in 0..3 -> layout.columns = which + 3
                    4 -> if (!layout.addPage()) {
                        android.widget.Toast.makeText(this, "最多 5 页", 0).show()
                    }
                    5 -> if (!layout.removeLastPage()) {
                        android.widget.Toast.makeText(this, "最后一页非空或仅剩一页", 0).show()
                    }
                }
                showHome()
            }.show()
    }

    private fun requestHomeRole() {
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = getSystemService(RoleManager::class.java)
            if (roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
                if (roles.isRoleHeld(RoleManager.ROLE_HOME)) {
                    android.widget.Toast.makeText(this, "已是默认桌面", 0).show()
                    return
                }
                try {
                    startActivityForResult(
                        roles.createRequestRoleIntent(RoleManager.ROLE_HOME), REQUEST_HOME)
                    return
                } catch (_: ActivityNotFoundException) { /* OEM fallback below */ }
            }
        }
        try {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
