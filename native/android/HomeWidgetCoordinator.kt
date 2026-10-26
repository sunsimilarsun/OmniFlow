package dev.omniflow.omniflow

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import java.util.concurrent.Executors

/** Lazy Home-only IO queue. Not initialized by Router, Flutter bootstrap or application startup. */
internal object HomeIo {
    val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "omniflow-home-state").apply { isDaemon = true }
    }
}

/** Bind/configure uses a persistent, single outstanding transaction; no bulk host deletion. */
internal class HomeWidgetCoordinator(
    private val activity: Activity,
    private val store: HomeLayoutStore,
    private val host: AppWidgetHost,
    private val manager: AppWidgetManager,
    private val allowSystemUi: () -> Boolean,
    private val changed: (HomeLayoutSnapshot?) -> Unit,
    private val notice: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val users = activity.getSystemService(Context.USER_SERVICE) as UserManager
    var pending: HomeWidgetTransaction? = null; private set
    var busy = false; private set
    private var detached = false
    fun detach() { detached = true }
    private fun alive() = !detached && !activity.isFinishing && !activity.isDestroyed
    fun attach(value: HomeWidgetTransaction?) { if (!busy) pending = value }
    private fun <T> io(block: () -> T, done: (T) -> Unit, failed: (() -> Unit)? = null) {
        busy = true
        HomeIo.executor.execute {
            val result = runCatching(block)
            main.post {
                busy = false
                if (!alive()) return@post // committed journal remains for next Home instance
                result.onSuccess(done).onFailure {
                    notice("组件状态未完成保存，原布局保留；可重新打开桌面后重试")
                    failed?.invoke(); changed(null)
                }
            }
        }
    }
    fun begin(provider: AppWidgetProviderInfo, pageId: String, heightDp: Int) {
        if (busy || pending != null) { notice("请先处理上一次组件添加"); return }
        val serial = users.getSerialNumberForUser(provider.profile)
        if (serial < 0) { notice("无法确认组件所属资料空间"); return }
        io({ store.beginWidget(pageId, provider.provider.flattenToString(), serial, heightDp) }, { planned ->
            pending = planned
            if (!allowSystemUi()) { changed(null); return@io }
            // Allocate only after PLANNED is durable. Do not allocate another ID on recovery.
            val id = runCatching { host.allocateAppWidgetId() }.getOrElse {
                notice("系统无法分配组件编号"); cancel(); return@io
            }
            // Unlike the generic helper, a failed ID journal write must release this exact allocation,
            // even if the Activity was destroyed before delivery. Unknown host IDs are never swept.
            busy = true
            HomeIo.executor.execute {
                val recorded = runCatching { store.updateWidget(planned.token) { HomeWidgetState.allocate(it, id) } }
                main.post {
                    busy = false
                    if (recorded.isFailure) {
                        runCatching { host.deleteAppWidgetId(id) }
                        if (alive()) { notice("编号记录失败，未启动系统绑定；请处理待恢复记录"); changed(null) }
                    } else if (alive()) {
                        pending = recorded.getOrThrow(); bind(); changed(null)
                    }
                }
            }
        })
    }
    private fun profile(t: HomeWidgetTransaction) = users.getUserForSerialNumber(t.userSerial)
    private fun matches(info: AppWidgetProviderInfo?, t: HomeWidgetTransaction): Boolean =
        info != null && info.provider.flattenToString() == t.provider &&
            users.getSerialNumberForUser(info.profile) == t.userSerial
    private fun boundInfo(t: HomeWidgetTransaction): AppWidgetProviderInfo? =
        runCatching { manager.getAppWidgetInfo(t.widgetId) }.getOrNull()?.takeIf { matches(it, t) }
    private fun stage(value: HomeWidgetPhase, then: (HomeWidgetTransaction) -> Unit) {
        val t = pending ?: return
        io({ store.updateWidget(t.token) {
            if (it != t) throw HomeStateException("STALE_BINDING")
            it.copy(phase = value)
        } }, {
            pending = it; then(it); changed(null)
        })
    }
    private fun bind() {
        val t = pending ?: return
        val user = profile(t)
        val component = ComponentName.unflattenFromString(t.provider)
        if (user == null || component == null) { notice("组件来源已不可用"); cancel(); return }
        val existing = runCatching { manager.getAppWidgetInfo(t.widgetId) }.getOrNull()
        if (existing != null) {
            if (matches(existing, t)) configure() else { notice("组件来源不匹配，已拒绝放置"); cancel() }
            return
        }
        stage(HomeWidgetPhase.WAITING_BIND) { current ->
            if (!allowSystemUi()) return@stage
            try {
                if (manager.bindAppWidgetIdIfAllowed(current.widgetId, user, component, null)) configure()
                else activity.startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, current.widgetId)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, component)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, user), current.bindRequest)
            } catch (_: Exception) { notice("无法打开系统组件授权"); cancel() }
        }
    }
    private fun configure() {
        val t = pending ?: return
        val info = boundInfo(t)
        if (info == null) { notice("系统尚未绑定所选组件"); cancel(); return }
        if (info.configure == null) { stage(HomeWidgetPhase.READY) { commitReady() }; return }
        stage(HomeWidgetPhase.WAITING_CONFIGURE) { current ->
            if (!allowSystemUi()) return@stage
            try { host.startAppWidgetConfigureActivityForResult(activity, current.widgetId, 0,
                current.configureRequest, null) }
            catch (_: Exception) { notice("组件配置页面无法打开"); cancel() }
        }
    }
    /** Returns false for unrelated/stale results; never accepts an ID supplied by another transaction. */
    fun onResult(requestCode: Int, resultCode: Int, returnedId: Int?): Boolean {
        val t = pending ?: return false
        val expected = when (t.phase) {
            HomeWidgetPhase.WAITING_BIND -> t.bindRequest
            HomeWidgetPhase.WAITING_CONFIGURE -> t.configureRequest
            else -> return false
        }
        if (requestCode != expected || busy) return false
        if (resultCode != Activity.RESULT_OK || !HomeWidgetState.accepts(t, requestCode, returnedId)) {
            cancel(); return true
        }
        if (boundInfo(t) == null) { notice("授权结果与系统绑定状态不一致"); cancel(); return true }
        if (t.phase == HomeWidgetPhase.WAITING_BIND) configure()
        else stage(HomeWidgetPhase.READY) { commitReady() }
        return true
    }
    fun resumePending() {
        if (busy) return
        val t = pending ?: return
        when (t.phase) {
            HomeWidgetPhase.PLANNED -> notice("上次在编号记录前中断；取消此记录后重新添加，不推测或删除其他编号")
            HomeWidgetPhase.ALLOCATED, HomeWidgetPhase.WAITING_BIND -> bind()
            HomeWidgetPhase.WAITING_CONFIGURE -> configure() // explicit user retry; never infer success
            HomeWidgetPhase.READY -> commitReady()
            HomeWidgetPhase.ABORTING -> releasePending(t)
        }
    }
    fun reconcile(layout: HomeLayoutSnapshot) {
        if (busy) return
        val t = pending ?: return
        when (HomeWidgetState.recover(t, layout)) {
            "CLEAR_COMMITTED_JOURNAL" -> io({ store.clearWidget(t.token) }, { pending = null; changed(null) })
            "COMMIT_READY" -> commitReady()
            "RELEASE_OWNED_PENDING" -> releasePending(t)
            // Lost page/bind/configuration requires user choice; no automatic external activity.
            else -> Unit
        }
    }
    private fun commitReady() {
        val t = pending ?: return
        if (t.phase != HomeWidgetPhase.READY) return
        if (boundInfo(t) == null) { notice("组件已被系统移除或不可用，未提交布局"); cancel(); return }
        io({ store.commitReadyWidget(t.token)
        }, { (state, journal) -> pending = journal; changed(state) })
    }
    fun cancel() {
        if (busy) { notice("正在保存组件状态，请稍后重试"); return }
        val t = pending ?: return
        if (t.widgetId == 0) {
            io({ store.clearWidget(t.token, expected = t) }, { pending = null; changed(null) }); return
        }
        stage(HomeWidgetPhase.ABORTING) { releasePending(it) }
    }
    private fun releasePending(t: HomeWidgetTransaction) {
        io({ store.load() }, { state ->
            if (state.containsWidget(t.widgetId)) {
                io({ store.clearWidget(t.token) }, { pending = null; changed(state) }); return@io
            }
            if (!HomeWidgetState.canRelease(state, t)) return@io
            try { host.deleteAppWidgetId(t.widgetId) }
            catch (_: Exception) { notice("系统暂时无法回收此组件编号，待恢复记录已保留"); return@io }
            io({ store.clearWidget(t.token) }, { pending = null; changed(state) })
        })
    }
    /** Called only after layout removal is committed. Deletes only queued, unreferenced IDs. */
    fun drainReleases() {
        if (busy) return
        io({ store.load() }, { state ->
            val id = state.releaseWidgetIds.firstOrNull() ?: return@io
            if (state.containsWidget(id)) { notice("组件仍被布局引用，拒绝回收"); return@io }
            try { host.deleteAppWidgetId(id) }
            catch (_: Exception) { notice("组件编号待回收，布局移除已保存"); return@io }
            io({
                val current = store.load()
                store.mutate(current.revision) { HomeLayoutPolicy.acknowledgeRelease(it, id) }
            }, { next -> changed(next); if (next.releaseWidgetIds.isNotEmpty()) drainReleases() })
        })
    }
}
