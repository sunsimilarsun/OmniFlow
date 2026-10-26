package dev.omniflow.omniflow

import android.app.Activity
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.util.Rational
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController

/** Window state only. Mode changes never create/release/prepare a Player. */
internal class PlayerModeController(private val activity: Activity, private val sessionToken: String, private val originalOrientation: Int) {
    private val originalFlags = activity.window.decorView.systemUiVisibility
    fun apply(mode: PlayerDisplayMode) {
        if (mode == PlayerDisplayMode.PIP || mode == PlayerDisplayMode.PIP_REQUESTED) return
        val full = mode != PlayerDisplayMode.NORMAL
        val direction = when(mode) {
            PlayerDisplayMode.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            PlayerDisplayMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> originalOrientation
        }
        runCatching { activity.requestedOrientation = direction }
        if (Build.VERSION.SDK_INT >= 30) activity.window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (full) hide(WindowInsets.Type.systemBars()) else show(WindowInsets.Type.systemBars())
        } else {
            @Suppress("DEPRECATION")
            activity.window.decorView.systemUiVisibility = if (full)
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                else originalFlags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }
    }
    fun supported() = Build.VERSION.SDK_INT >= 26 &&
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    fun request(rect: Rect, width: Int, height: Int, playing: Boolean): Boolean {
        if (!supported()) return false
        return try {
            if (Build.VERSION.SDK_INT >= 26) activity.enterPictureInPictureMode(parameters(rect,width,height,playing)) else false
        } catch (_: Exception) { false }
    }
    fun update(rect: Rect, width: Int, height: Int, playing: Boolean) {
        if (Build.VERSION.SDK_INT >= 26 && supported())
            runCatching { activity.setPictureInPictureParams(parameters(rect,width,height,playing)) }
    }
    @android.annotation.TargetApi(26)
    private fun parameters(rect: Rect, width: Int, height: Int, playing: Boolean): PictureInPictureParams {
        val ratio = if(width > 0 && height > 0) (width.toFloat()/height).coerceIn(.42f, 2.38f) else 16f/9f
        val operation = Intent(activity, PlayerPipActionReceiver::class.java)
            .setAction("dev.omniflow.omniflow.PLAYER_TOGGLE")
            .setData(Uri.parse("omniflow-player://control/$sessionToken"))
            .putExtra(PlayerPipActionReceiver.TOKEN,sessionToken)
        val pending = PendingIntent.getBroadcast(activity,0,operation,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val caption = if(playing) "暂停" else "播放"
        val icon = Icon.createWithResource(activity,if(playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
        return PictureInPictureParams.Builder().apply {
            setAspectRatio(Rational((ratio*1000).toInt(),1000))
            if(!rect.isEmpty) setSourceRectHint(rect)
            setActions(listOf(RemoteAction(icon,caption,caption,pending)))
            if(Build.VERSION.SDK_INT>=31) { setAutoEnterEnabled(false); setSeamlessResizeEnabled(true) }
        }.build()
    }
    fun restore() {
        runCatching { activity.requestedOrientation=originalOrientation }
        if(Build.VERSION.SDK_INT>=30) activity.window.insetsController?.show(WindowInsets.Type.systemBars())
        else { @Suppress("DEPRECATION") activity.window.decorView.systemUiVisibility=originalFlags }
    }
}
