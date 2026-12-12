package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import android.os.Process
import android.os.UserManager
import java.security.MessageDigest

/** Public LauncherApps pinning only. No reflection, hidden API, root or cross-profile lookup. */
internal object SearchPinnedShortcuts {
    data class Receipt(val signer: String, val userSerial: Long) {
        init { require(Regex("[0-9a-f]{64}").matches(signer) && userSerial >= 0) }
    }
    private fun service(context: Context): LauncherApps {
        require(Build.VERSION.SDK_INT >= 25) { "此系统不支持应用快捷方式" }
        return context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            ?: error("系统快捷方式服务不可用")
    }
    private fun ownPins(launcher: LauncherApps, owner: String): Set<String> {
        if (Build.VERSION.SDK_INT < 25) throw IllegalStateException("此系统不支持应用快捷方式")
        check(launcher.hasShortcutHostPermission()) { "固定或取消固定需要助手/桌面快捷方式资格" }
        // Never use PINNED_BY_ANY_LAUNCHER: pinShortcuts replaces THIS caller's whole set.
        val query = LauncherApps.ShortcutQuery().setPackage(owner)
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
        val shortcuts = launcher.getShortcuts(query, Process.myUserHandle())
            ?: error("系统未返回固定列表，不能当作空列表覆盖")
        val ids = shortcuts.filter { it.`package` == owner && it.isPinned }.map { it.id }.toSet()
        check(launcher.hasShortcutHostPermission()) { "固定访问资格已变化，未提交新的固定列表" }
        require(ids.size <= 2048) { "系统固定列表过大，未修改任何固定项" }
        return ids
    }
    @Suppress("DEPRECATION")
    private fun identity(context: Context, owner: String): Receipt {
        check(Looper.myLooper() != Looper.getMainLooper()) { "请在后台核验固定入口" }
        val info = context.packageManager.getPackageInfo(owner,
            if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
        require(info.applicationInfo?.enabled != false) { "目标应用已停用" }
        val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        require(!signatures.isNullOrEmpty()) { "无法核验目标应用签名" }
        fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val signer = digest(signatures.map { digest(it.toByteArray()) }.sorted().joinToString(":").toByteArray(Charsets.US_ASCII))
        val users = context.getSystemService(Context.USER_SERVICE) as? UserManager ?: error("用户资料服务不可用")
        require(users.isUserUnlocked) { "当前资料尚未解锁" }
        return Receipt(signer, users.getSerialNumberForUser(Process.myUserHandle()))
    }
    data class ObservedPin(val ref: NativeSystemShortcutStore.Ref, val receipt: Receipt, val enabled: Boolean)

    /** Full same-profile pins owned by this caller. Null/error is NEVER an empty list. */
    fun inspectOwnPins(context: Context): List<ObservedPin> {
        if (Build.VERSION.SDK_INT < 25) throw IllegalStateException("此系统不支持应用快捷方式")
        check(Looper.myLooper() != Looper.getMainLooper())
        val launcher = service(context)
        require(launcher.hasShortcutHostPermission()) { "需要助手/桌面资格才能核对系统固定状态；原记录未修改" }
        val values = launcher.getShortcuts(LauncherApps.ShortcutQuery()
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), Process.myUserHandle())
            ?: error("系统未返回固定列表；不能据此清理本地回执")
        require(values.size <= 2048) { "系统固定列表超过核对上限，未进行部分恢复" }
        val identities = mutableMapOf<String, Receipt>()
        val result = values.filter { it.isPinned }.map { shortcut ->
            if (Thread.currentThread().isInterrupted) throw android.os.OperationCanceledException()
            val proof = identities.getOrPut(shortcut.`package`) { identity(context, shortcut.`package`) }
            ObservedPin(NativeSystemShortcutStore.Ref(shortcut.`package`, shortcut.id,
                (shortcut.shortLabel ?: shortcut.longLabel ?: shortcut.id).toString().take(200)),
                proof, shortcut.isEnabled)
        }
        require(result.distinctBy { it.ref.key }.size == result.size) { "系统固定结果含重复身份，请重新核对" }
        require(launcher.hasShortcutHostPermission()) { "核对期间资格被撤销，未更新本地回执" }
        return result.sortedBy { it.ref.key }
    }

    fun pin(context: Context, ref: NativeSystemShortcutStore.Ref): Receipt {
        if (Build.VERSION.SDK_INT < 25) throw IllegalStateException("此系统不支持应用快捷方式")
        NativeShortcutSearch.requireCurrent(context, ref)
        val launcher = service(context)
        val beforeIdentity = identity(context, ref.owner)
        val before = ownPins(launcher, ref.owner)
        val desired = SearchPinPolicy.withTarget(before, ref.id)
        launcher.pinShortcuts(ref.owner, desired, Process.myUserHandle())
        val confirmed = ownPins(launcher, ref.owner)
        SearchPinPolicy.requireExactReceipt(desired.toSet(), confirmed)
        val afterIdentity = identity(context, ref.owner)
        check(afterIdentity == beforeIdentity) { "目标应用或资料已变化，请重新发现" }
        return afterIdentity
    }
    fun unpin(context: Context, ref: NativeSystemShortcutStore.Ref) {
        if (Build.VERSION.SDK_INT < 25) throw IllegalStateException("此系统不支持应用快捷方式")
        val launcher = service(context)
        val before = ownPins(launcher, ref.owner)
        if (ref.id !in before) return
        launcher.pinShortcuts(ref.owner, SearchPinPolicy.withoutTarget(before, ref.id), Process.myUserHandle())
        val confirmed = ownPins(launcher, ref.owner)
        SearchPinPolicy.requireExactReceipt(before - ref.id, confirmed)
    }
    fun validate(context: Context, ref: NativeSystemShortcutStore.Ref, receipt: Receipt) {
        if (Build.VERSION.SDK_INT < 25) throw IllegalStateException("此系统不支持应用快捷方式")
        check(identity(context, ref.owner) == receipt) { "目标签名或用户资料已变化，请重新授权并固定" }
        val launcher = service(context)
        if (launcher.hasShortcutHostPermission()) NativeShortcutSearch.requireCurrent(context, ref)
        // Without host access, getShortcuts is unavailable. Only Android can verify this pin on launch.
    }
    fun launch(activity: Activity, ref: NativeSystemShortcutStore.Ref) {
        if (Build.VERSION.SDK_INT < 25) throw IllegalStateException("此系统不支持应用快捷方式")
        try { service(activity).startShortcut(ref.owner, ref.id, null, null, Process.myUserHandle()) }
        catch (error: SecurityException) {
            throw IllegalStateException("系统不允许启动此固定入口；请恢复助手资格并重新固定", error)
        } catch (error: android.content.ActivityNotFoundException) {
            throw IllegalStateException("此快捷方式已失效、被停用或目标页面不存在，请重新发现", error)
        }
    }
}
