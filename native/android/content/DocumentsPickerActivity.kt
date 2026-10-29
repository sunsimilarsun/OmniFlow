package dev.omniflow.omniflow.content

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast

/** Non-exported picker trampoline; does not touch Flutter MainActivity. */
internal class DocumentsPickerActivity : Activity() {
    private val requestTree = 4601
    companion object { const val EXTRA_FRESH_WORKSPACE_SWITCH = "dev.omniflow.notes.FRESH_SWITCH" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val request = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
            if (Build.VERSION.SDK_INT >= 26) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                    Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADocuments"))
            }
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(request, requestTree)
        } catch (_: Exception) {
            Toast.makeText(this, "系统文件选择器不可用", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    @Deprecated("System SAF selection callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != requestTree) return
        if (resultCode == RESULT_OK && data?.data != null) {
            val message = try {
                DocumentsWorkspace(applicationContext).adoptTree(data.data!!, data.flags,
                    intent?.getBooleanExtra(EXTRA_FRESH_WORKSPACE_SWITCH, false) == true)
                "文件目录已授权，可返回 OmniFlow 刷新状态"
            } catch (e: DocumentsFailure) {
                when (e.code) {
                    "MIGRATION_REQUIRED" -> "存在其他模块数据或未完成写入，不能切换；旧目录保留"
                    "READ_ONLY" -> "该位置不可写，请重新授权"
                    else -> "授权失败：" + e.code + "；旧目录未改变"
                }
            } catch (_: Exception) {
                "文件提供方不可用，旧目录未改变"
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
