package dev.omniflow.omniflow

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/** One-time destination selection for Android 7–9; subsequent videos save without another picker. */
class MediaAutoSaveLocationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION), PICK)
            } catch (_: RuntimeException) {
                Toast.makeText(this, "无法打开目录选择器，保存请求已保留", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    @Deprecated("Legacy Activity result support for API 24")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK) return
        val uri = data?.data
        if (resultCode == RESULT_OK && uri != null) {
            runCatching { MediaAutoSave.rememberDestination(this, uri) }
                .onSuccess { MediaAutoSave.recover(applicationContext, foreground = true) }
                .onFailure { Toast.makeText(this, "无法保留文件夹写入授权，保存请求已保留", Toast.LENGTH_LONG).show() }
        }
        finish()
    }

    companion object { private const val PICK = 6320 }
}
