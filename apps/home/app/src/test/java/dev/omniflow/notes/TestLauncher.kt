package dev.omniflow.notes

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.TextView

/** Exists only in the host-side test source set, never in the Home APK. */
class TestLauncher : Activity() {
    var receivedCleanLaunch: Boolean = false
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receivedCleanLaunch = intent.action == Intent.ACTION_MAIN &&
            intent.hasCategory(Intent.CATEGORY_LAUNCHER) && intent.extras == null &&
            intent.data == null && intent.clipData == null
        setContentView(TextView(this).apply { text = if (receivedCleanLaunch) "已打开测试目标" else "参数异常" })
    }
}
