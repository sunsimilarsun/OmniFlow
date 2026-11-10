package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.media3.session.SessionResult
import java.util.concurrent.Executors

/** Shared native queue/playlist actions for the library and the one existing player. */
internal object MediaPlaylistUi {
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "media-saved-playlists").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private fun alive(activity: Activity) = !activity.isFinishing && !activity.isDestroyed
    private fun toast(activity: Activity, message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    private fun <T> work(activity: Activity, action: () -> T, complete: (T) -> Unit) {
        io.execute {
            val result = runCatching(action)
            main.post {
                if (!alive(activity)) return@post
                result.onSuccess(complete).onFailure {
                    // Store failures contain fixed local messages; never print media URLs/headers.
                    toast(activity, when (it) {
                        is IllegalArgumentException, is IllegalStateException -> it.message ?: "歌单操作未完成，原记录已保留"
                        else -> "歌单操作未完成，原记录已保留"
                    })
                }
            }
        }
    }

    fun showSelection(activity: Activity, items: List<MediaPlaylistStore.Item>) {
        val checked = runCatching { MediaPlaylistStore.validateItems(items.distinctBy { it.id }) }.getOrElse {
            toast(activity, "请选择 1–${MediaPlaylistStore.MAX_ITEMS} 项有效媒体；超出上限不会截断"); return
        }
        AlertDialog.Builder(activity).setTitle("已选 ${checked.size} 项")
            .setItems(arrayOf("播放所选（替换播放队列）", "加入当前队列（保留当前播放）", "保存为新歌单", "加入已有歌单")) { _, index ->
                when (index) {
                    0 -> play(activity, checked)
                    1 -> appendToCurrent(activity, checked)
                    2 -> saveAs(activity, checked)
                    3 -> chooseExisting(activity, checked)
                }
            }.setNegativeButton("取消", null).show()
    }

    fun play(activity: Activity, items: List<MediaPlaylistStore.Item>) {
        work(activity, { MediaPlaylistStore.publishOrdered(activity.applicationContext, items) }) { token ->
            val item = items.first()
            activity.startActivity(Intent(activity, MediaPlayerActivity::class.java)
                .putExtra(MediaPlayerActivity.EXTRA_URL, item.url)
                .putExtra(MediaPlayerActivity.EXTRA_KIND, item.kind)
                .putExtra(MediaPlayerActivity.EXTRA_TITLE, item.title)
                .putExtra(MediaPlayerActivity.EXTRA_REFERER, item.referer)
                .putExtra(MediaPlayerActivity.EXTRA_USER_AGENT, item.userAgent)
                .putExtra(MediaPlayerActivity.EXTRA_PLAYLIST_TOKEN, token))
        }
    }

    /** A live session owns its queue beyond the temporary launch token's lifetime. */
    internal fun loadQueue(context: Context, token: String?, currentId: String?): List<MediaPlaylistStore.Item>? {
        return liveQueue(token, currentId) ?: MediaPlaylistStore.load(context, token)
    }

    private fun liveQueue(token: String?, currentId: String?): List<MediaPlaylistStore.Item>? {
        val live = MediaPlaybackRuntime.currentState()
        if (currentId != null && live != null && live.item?.id == currentId && live.playlistToken == token &&
            live.playlistItems.any { it.id == currentId }) return live.playlistItems.toList()
        // A cold start or a different selection still needs a valid private snapshot.
        return null
    }

    private fun appendToCurrent(activity: Activity, items: List<MediaPlaylistStore.Item>) {
        PlaybackSessionClient.connect(activity.applicationContext) { connected ->
            if (!alive(activity)) { connected.getOrNull()?.close(); return@connect }
            val client = connected.getOrElse { toast(activity, "无法连接当前播放会话"); return@connect }
            val current = client.selection
            if (current == null) {
                client.close()
                AlertDialog.Builder(activity).setMessage("当前没有播放会话，开始播放所选媒体？")
                    .setPositiveButton("开始播放") { _, _ -> play(activity, items) }.setNegativeButton("取消", null).show()
                return@connect
            }
            val oldToken = MediaPlaybackRuntime.currentPlaylistToken()
            val liveItems = liveQueue(oldToken, current.id)
            io.execute {
                val prepared = runCatching {
                    val previous = liveItems ?: if (oldToken == null) listOf(current)
                        else loadQueue(activity.applicationContext, oldToken, current.id)
                            ?: error("当前队列已失效，请从播放器重新选择；未覆盖原队列")
                    val merged = (previous + current + items).distinctBy { it.id }
                    MediaPlaylistStore.publishOrdered(activity.applicationContext, merged)
                }
                main.post {
                    if (!alive(activity)) { client.close(); return@post }
                    val token = prepared.getOrElse { client.close(); toast(activity, "加入失败：队列无效或超过 ${MediaPlaylistStore.MAX_ITEMS} 项，原播放未变"); return@post }
                    val receipt = client.updateQueue(token, current.id, oldToken)
                    receipt.addListener({
                        val success = runCatching { receipt.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
                        client.close()
                        if (alive(activity)) toast(activity, if (success) "已加入当前队列，保留播放位置" else "当前播放已变化，未覆盖队列；请重试")
                    }, { task -> main.post(task) })
                }
            }
        }
    }

    fun saveAs(activity: Activity, items: List<MediaPlaylistStore.Item>) {
        askName(activity, "保存为新歌单", "") { name ->
            work(activity, { MediaSavedPlaylistStore.save(activity.applicationContext, name, items) }) { toast(activity, "已保存歌单「${it.name}」") }
        }
    }

    private fun chooseExisting(activity: Activity, items: List<MediaPlaylistStore.Item>) {
        work(activity, { MediaSavedPlaylistStore.list(activity.applicationContext) }) { lists ->
            if (lists.isEmpty()) { toast(activity, "尚无歌单，请先保存为新歌单"); return@work }
            AlertDialog.Builder(activity).setTitle("加入哪个歌单")
                .setItems(lists.map { "${it.name} · ${it.items.size} 项" }.toTypedArray()) { _, index ->
                    work(activity, { MediaSavedPlaylistStore.append(activity.applicationContext, lists[index].id, items) }) {
                        toast(activity, "已加入「${it.name}」，相同媒体不重复加入")
                    }
                }.setNegativeButton("取消", null).show()
        }
    }

    fun showLibrary(activity: Activity) {
        work(activity, { MediaSavedPlaylistStore.list(activity.applicationContext) }) { lists ->
            if (lists.isEmpty()) { toast(activity, "暂无永久歌单；可从媒体库多选或播放器队列保存"); return@work }
            AlertDialog.Builder(activity).setTitle("永久歌单")
                .setItems(lists.map { "${it.name} · ${it.items.size} 项" }.toTypedArray()) { _, index -> showSaved(activity, lists[index]) }
                .setNegativeButton("关闭", null).show()
        }
    }

    private fun showSaved(activity: Activity, playlist: MediaSavedPlaylistStore.Playlist) {
        AlertDialog.Builder(activity).setTitle(playlist.name)
            .setItems(arrayOf("播放歌单", "加入当前队列", "编辑顺序与移除", "重命名", "删除歌单（保留媒体与下载）")) { _, index ->
                when (index) {
                    0 -> play(activity, playlist.items)
                    1 -> appendToCurrent(activity, playlist.items)
                    2 -> editItems(activity, playlist.name, playlist.items) { edited ->
                        work(activity, { MediaSavedPlaylistStore.edit(activity.applicationContext, playlist, edited) }) {
                            toast(activity, "歌单已更新")
                        }
                    }
                    3 -> askName(activity, "重命名歌单", playlist.name) { name ->
                        work(activity, { MediaSavedPlaylistStore.rename(activity.applicationContext, playlist.id, name) }) { toast(activity, "歌单已重命名") }
                    }
                    4 -> AlertDialog.Builder(activity).setMessage("删除歌单「${playlist.name}」？媒体文件和下载任务保留。")
                        .setPositiveButton("删除歌单") { _, _ ->
                            work(activity, { MediaSavedPlaylistStore.remove(activity.applicationContext, playlist.id) }) { toast(activity, "已删除歌单") }
                        }.setNegativeButton("取消", null).show()
                }
            }.setNegativeButton("关闭", null).show()
    }

    private fun askName(activity: Activity, title: String, initial: String, save: (String) -> Unit) {
        val input = EditText(activity).apply { setSingleLine(); setText(initial); hint = "歌单名称（最多 80 字）"; filters = arrayOf(android.text.InputFilter.LengthFilter(80)) }
        val dialog = AlertDialog.Builder(activity).setTitle(title).setView(input).setPositiveButton("保存", null).setNegativeButton("取消", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                if (name.isBlank()) input.error = "请输入歌单名称" else { dialog.dismiss(); save(name) }
            }
        }
        dialog.show()
    }

    fun editItems(activity: Activity, title: String, original: List<MediaPlaylistStore.Item>,
                  lockedId: String? = null, apply: (List<MediaPlaylistStore.Item>) -> Unit) {
        val items = original.toMutableList()
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(activity).apply { addView(content) }
        val dialog = AlertDialog.Builder(activity).setTitle(title).setView(scroll)
            .setPositiveButton("应用", null).setNegativeButton("取消", null).create()
        fun render() {
            content.removeAllViews()
            content.addView(TextView(activity).apply {
                text = if (lockedId == null) "修改歌单不改变当前播放。至少保留一项；删除歌单请返回上一页。"
                    else "排序不会重置播放。当前播放项需先切换或停止后才能移除。"
                setPadding(24, 16, 24, 16)
            })
            items.forEachIndexed { index, item ->
                val row = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 8, 16, 8) }
                row.addView(TextView(activity).apply { text = "${index + 1}. ${item.displayTitle()}${if (item.id == lockedId) " · 当前播放" else ""}"; textSize = 16f })
                val actions = LinearLayout(activity)
                fun action(label: String, enabled: Boolean, click: () -> Unit) {
                    actions.addView(Button(activity).apply { text = label; isEnabled = enabled; setOnClickListener { click() } }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
                action("上移", index > 0) { java.util.Collections.swap(items, index, index - 1); render() }
                action("下移", index < items.lastIndex) { java.util.Collections.swap(items, index, index + 1); render() }
                action("移除", items.size > 1 && item.id != lockedId) { items.removeAt(index); render() }
                row.addView(actions); content.addView(row)
            }
        }
        render()
        dialog.setOnShowListener {
            val available = activity.window.decorView.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
            scroll.layoutParams = scroll.layoutParams.apply { height = (available * .6f).toInt().coerceAtLeast(96) }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val checked = runCatching { MediaPlaylistStore.validateItems(items) }.getOrElse { toast(activity, "队列无效，未应用"); return@setOnClickListener }
                dialog.dismiss(); apply(checked)
            }
        }
        dialog.show()
    }
}
