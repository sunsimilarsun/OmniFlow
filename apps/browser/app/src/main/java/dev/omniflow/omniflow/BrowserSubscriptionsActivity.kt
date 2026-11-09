package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.omniflow.browser.R

/** Native B2.1 UI, accessible only after an explicit Browser launch. */
class BrowserSubscriptionsActivity : Activity() {
    companion object { private const val PICK_TXT = 1417 }

    private lateinit var manager: BrowserSubscriptionManager
    private lateinit var listing: LinearLayout
    private lateinit var busyMessage: TextView
    private var busy = false
    private var screenLease: AutoCloseable? = null

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value + .5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manager = BrowserSubscriptionManager.get(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(248, 250, 249))
        }
        container.addView(TextView(this).apply {
            text = "过滤订阅"
            textSize = 22f
            setTextColor(Color.rgb(24, 73, 70))
            setPadding(dp(18), dp(20), dp(18), dp(12))
        })
        container.addView(TextView(this).apply {
            setText(R.string.browser_message_subscription_limits)
            textSize = 13f
            setPadding(dp(18), 0, dp(18), dp(16))
            setTextColor(Color.DKGRAY)
        })
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), 0, dp(9), dp(4))
        }
        controls.addView(button("添加 HTTPS") { promptHttps() },
            LinearLayout.LayoutParams(0, dp(50), 1f))
        controls.addView(button("导入 TXT") { selectLocalFile() },
            LinearLayout.LayoutParams(0, dp(50), 1f))
        controls.addView(button("更新全部") { updateAll() },
            LinearLayout.LayoutParams(0, dp(50), 1f))
        container.addView(controls)
        container.addView(button("从推荐订阅选择（用户确认后下载）") {
            showRecommendedLists()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        ).apply {
            leftMargin = dp(12)
            rightMargin = dp(12)
            bottomMargin = dp(6)
        })
        busyMessage = TextView(this).apply {
            setPadding(dp(18), dp(5), dp(18), dp(8))
            textSize = 13f
            setTextColor(Color.rgb(112, 75, 25))
        }
        container.addView(busyMessage)

        val scroll = ScrollView(this)
        listing = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(2), dp(12), dp(20))
        }
        scroll.addView(listing)
        container.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        container.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or
                    android.view.WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            } else {
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(container)
        container.requestApplyInsets()
        refresh()
    }

    override fun onStart() {
        super.onStart()
        if (screenLease == null) screenLease = manager.attachScreen()
    }

    override fun onStop() {
        screenLease?.close()
        screenLease = null
        super.onStop()
    }

    override fun onDestroy() {
        screenLease?.close()
        screenLease = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (this::listing.isInitialized) refresh()
    }

    private fun button(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            setOnClickListener { if (!busy) action() }
        }

    private fun text(message: String, size: Float = 14f): TextView =
        TextView(this).apply {
            this.text = message
            textSize = size
            setTextColor(Color.rgb(40, 58, 59))
            setPadding(dp(7), dp(8), dp(7), dp(8))
        }

    private fun refresh() {
        manager.summaries { items ->
            if (isFinishing || isDestroyed || !this::listing.isInitialized) return@summaries
            listing.removeAllViews()
            if (items.isEmpty()) {
                listing.addView(text("还没有订阅。可添加 HTTPS 地址或从本地导入 TXT。"))
            }
            for (item in items) addSubscriptionRow(item)
        }
    }

    private fun addSubscriptionRow(item: BrowserSubscriptionManager.Item) {
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        val enable = CheckBox(this).apply {
            text = item.title.ifBlank { "未命名订阅" }
            textSize = 16f
            isChecked = item.enabled
            isEnabled = !busy
            setOnClickListener {
                if (busy) return@setOnClickListener
                begin("正在保存订阅状态…")
                manager.setEnabled(item.id, isChecked) { finishOperation(it) }
            }
        }
        block.addView(enable)
        val info = if (item.local) "本地 TXT" else "HTTPS 订阅"
        block.addView(text(
            info + " · 可用 " + item.supported + " 条 · 跳过 " + item.skipped + " 条", 12f
        ))
        val whenUpdated = if (item.updatedAt == 0L) "尚未成功更新"
        else "上次成功：" + android.text.format.DateFormat.format(
            "yyyy-MM-dd HH:mm", item.updatedAt
        )
        block.addView(text(whenUpdated, 12f))
        if (item.lastError.isNotBlank()) {
            block.addView(text("上次更新问题：" + item.lastError.take(140), 12f))
        }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (!item.local) {
            buttons.addView(button("更新") {
                begin("正在下载和编译订阅…")
                manager.updateOne(item.id) { finishOperation(it) }
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        buttons.addView(button("删除") {
            AlertDialog.Builder(this)
                .setTitle("删除此订阅？")
                .setMessage("仅删除这份订阅与本地缓存，不影响其他规则。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认删除") { _, _ ->
                    begin("正在删除订阅…")
                    manager.remove(item.id) { finishOperation(it) }
                }.show()
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        block.addView(buttons)
        listing.addView(block, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(9) })
    }

    /** Official list URLs are suggestions, never fetched automatically. */
    private fun showRecommendedLists() {
        val titles = arrayOf(
            "EasyList · 通用广告过滤",
            "AdGuard 中文过滤"
        )
        val urls = arrayOf(
            "https://easylist.to/easylist/easylist.txt",
            "https://filters.adtidy.org/extension/chromium/filters/224.txt"
        )
        AlertDialog.Builder(this)
            .setTitle("选择推荐规则")
            .setItems(titles) { _, index ->
                val label = titles[index]
                val address = urls[index]
                AlertDialog.Builder(this)
                    .setTitle("确认下载此订阅？")
                    .setMessage(label + "\n\n" + address +
                        "\n\n规则将从提供方 HTTPS 服务器下载到应用私有存储。" +
                        "仅执行当前支持的 ABP 语法子集；文件超过 32 MiB 或有效规则超预算时会提示。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("下载并添加") { _, _ ->
                        begin("正在下载并编译：" + label)
                        manager.addHttpsSubscription(address, label) {
                            finishOperation(it)
                        }
                    }.show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptHttps() {
        val input = EditText(this).apply {
            hint = "https://example.org/filters.txt"
            setSingleLine(true)
            setText(R.string.browser_message_https_prefix)
            setSelection(text.length)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        AlertDialog.Builder(this)
            .setTitle("添加 Adblock 订阅")
            .setMessage("仅下载 HTTPS 文本规则，不执行远端脚本。单文件最多 32 MiB。")
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("下载并导入") { _, _ ->
                begin("正在下载 HTTPS 订阅…")
                manager.addHttpsSubscription(input.text.toString()) {
                    finishOperation(it)
                }
            }.show()
    }

    private fun selectLocalFile() {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/plain"
                putExtra(Intent.EXTRA_MIME_TYPES,
                    arrayOf("text/plain", "application/octet-stream"))
            }, PICK_TXT)
        } catch (e: Exception) {
            busyMessage.text = getString(R.string.browser_message_file_picker_failure,
                e.message ?: getString(R.string.browser_message_unknown_error))
        }
    }

    @Deprecated("Activity result API used for generated native host compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_TXT || resultCode != RESULT_OK || data?.data == null) return
        begin("正在解析本地 TXT…")
        manager.importLocalText(data.data!!) { finishOperation(it) }
    }

    private fun updateAll() {
        begin("正在逐一更新已启用的 HTTPS 订阅…")
        manager.updateAll { finishOperation(it) }
    }

    private fun begin(message: String) {
        busy = true
        busyMessage.text = message
        listing.alpha = .65f
    }

    private fun finishOperation(result: BrowserSubscriptionManager.OperationResult) {
        if (isFinishing || isDestroyed) return
        busy = false
        listing.alpha = 1f
        busyMessage.text = result.message
        refresh()
    }
}
