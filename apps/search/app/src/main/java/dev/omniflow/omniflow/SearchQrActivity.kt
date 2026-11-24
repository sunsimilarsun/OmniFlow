package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.TextureView
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Decoding presents inert text. Every outbound action requires a distinct visible button click. */
class SearchQrActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val loader = SearchLoadCoordinator("search-qr-image")
    private var camera: SearchQrCamera? = null
    private lateinit var preview: TextureView
    private lateinit var status: TextView
    private lateinit var text: TextView
    private lateinit var search: Button
    private lateinit var copy: Button
    private lateinit var link: Button
    private var decoded: String? = null
    private var resumed = false
    private var cameraWanted = false
    private var pendingImage: Uri? = null
    private var signal: CancellationSignal? = null
    private var epoch = 0L

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val palette = OmniPalette.current(this)
        val style = SearchProductStyle(this, palette.dark, SearchDisplayOptions.peek())
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(style.dp(14), style.dp(12), style.dp(14), style.dp(12))
            setBackgroundColor(style.screen)
        }
        body.addView(style.heading("扫描二维码", "在本机识别；识别后由你选择下一步", { finish() }))
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(style.button("开始扫码 / 重试相机", true) { requestCamera() })
        content.addView(style.button("选择图片识别") { chooseImage() })
        content.addView(style.button("相机权限设置") {
            stopWork(); cameraWanted = false
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
                .onFailure { status.text = "无法打开权限设置，请到系统设置中管理相机权限" }
        })
        preview = TextureView(this).apply {
            contentDescription = "二维码相机预览"
            visibility = View.GONE
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) { startCameraIfReady() }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) { camera?.transform() }
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { camera?.stop(); return true }
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
        content.addView(preview, LinearLayout.LayoutParams(-1, style.dp(280)))
        content.addView(style.button("停止相机") {
            cameraWanted = false; camera?.stop(); preview.visibility = View.GONE
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (decoded == null) status.text = "相机已停止，可重新扫码或选择图片"
        })
        status = style.label("选择相机或图片开始识别", 13f, style.sub).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        content.addView(status)
        text = style.label("", 16f).apply { setTextIsSelectable(true); setPadding(0, style.dp(12), 0, style.dp(12)) }
        content.addView(text)
        search = style.button("搜索识别内容", true) {
            decoded?.let { value ->
                runCatching {
                    startActivity(Intent(this, SearchMainActivity::class.java).setAction(Intent.ACTION_SEND)
                        .setType("text/plain").putExtra(Intent.EXTRA_TEXT, value))
                    finish()
                }.onFailure { status.text = "无法打开搜索，请重试或复制内容" }
            }
        }
        copy = style.button("复制内容") {
            decoded?.let { value ->
                runCatching { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("二维码内容", value)) }
                    .onSuccess { status.text = "已复制内容" }.onFailure { status.text = "无法复制，请长按文字复制" }
            }
        }
        link = style.button("打开网页链接") {
            decoded?.let(SearchQrDecoder::webUrl)?.let { url ->
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) }
                    .onFailure { status.text = "没有应用可以打开这个网页链接，可复制内容" }
            }
        }
        content.addView(search); content.addView(copy); content.addView(link)
        body.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(body)
        OmniNativeUi.applySystemBarContrast(window, palette.dark)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            body.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(style.dp(14) + bars.left, style.dp(12) + bars.top,
                    style.dp(14) + bars.right, style.dp(12) + bars.bottom)
                WindowInsets.CONSUMED
            }
        }
        decoded = state?.getString("qrText")?.let { runCatching { SearchQrDecoder.checkedText(it) }.getOrNull() }
        cameraWanted = state?.getBoolean("qrCamera") == true && decoded == null
        pendingImage = state?.getString("qrImage")?.let(Uri::parse)?.takeIf { it.scheme == "content" }
        renderResult()
        if (decoded != null) status.text = "已识别，请选择搜索、复制或打开网页链接"
    }

    override fun onResume() {
        super.onResume(); resumed = true
        if (pendingImage != null) decodeImage() else if (cameraWanted) {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                preview.visibility = View.VISIBLE; startCameraIfReady()
            } else { cameraWanted = false; status.text = "相机权限未开启，可重试授权或选择图片" }
        }
    }

    override fun onPause() { resumed = false; stopWork(); super.onPause() }
    override fun onDestroy() { camera?.close(); loader.close(); ui.removeCallbacksAndMessages(null); super.onDestroy() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("qrText", decoded); outState.putBoolean("qrCamera", cameraWanted)
        outState.putString("qrImage", pendingImage?.toString()); super.onSaveInstanceState(outState)
    }

    private fun stopWork() {
        epoch++; signal?.cancel(); signal = null; loader.cancel(); camera?.stop()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun requestCamera() {
        stopWork(); pendingImage = null; decoded = null; renderResult(); cameraWanted = true
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION)
        } else { preview.visibility = View.VISIBLE; startCameraIfReady() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != CAMERA_PERMISSION || isFinishing || isDestroyed) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            cameraWanted = true; preview.visibility = View.VISIBLE; startCameraIfReady()
        } else {
            cameraWanted = false
            status.text = "未允许相机，仍可选择图片识别；需要时可重试或打开相机权限设置"
        }
    }

    private fun startCameraIfReady() {
        if (!resumed || !cameraWanted || !preview.isAvailable || decoded != null) return
        if (camera == null) camera = SearchQrCamera(this, preview, { value ->
            if (resumed && cameraWanted) showDecoded(value)
        }, { message ->
            if (resumed) {
                cameraWanted = false; status.text = message
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        })
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status.text = "对准二维码，尽量保持清晰；未识别时可调整距离或选择图片"
        camera?.start()
    }

    private fun chooseImage() {
        stopWork(); pendingImage = null; cameraWanted = false; preview.visibility = View.GONE
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), IMAGE_PICK)
        }.onFailure { status.text = "没有可用的系统选图器，请重试" }
    }

    @Deprecated("Platform result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != IMAGE_PICK) return
        if (resultCode != RESULT_OK) { status.text = "已取消选图，可重新选择"; return }
        val uri = data?.data
        if (uri?.scheme != "content") { status.text = "未收到有效图片，请重新选择"; return }
        pendingImage = uri
        if (resumed) decodeImage()
    }

    private fun decodeImage() {
        val uri = pendingImage ?: return
        stopWork(); cameraWanted = false; preview.visibility = View.GONE
        decoded = null; renderResult(); status.text = "正在识别图片…"
        val token = epoch
        val cancellation = CancellationSignal().also { signal = it }
        loader.submit { current ->
            val value = SearchQrDecoder.attempt { SearchQrImages.decode(contentResolver, uri, cancellation, current) }
            if (!current()) return@submit
            ui.post {
                if (!resumed || isDestroyed || isFinishing || token != epoch) return@post
                pendingImage = null; signal = null
                value.onSuccess { result ->
                    if (result == null) status.text = "未找到二维码，可裁剪二维码区域后重新选择图片或使用相机"
                    else showDecoded(result)
                }.onFailure { status.text = it.message ?: "图片识别失败，请重新选择" }
            }
        }
    }

    internal fun showDecoded(value: String) {
        if (!resumed || isFinishing || isDestroyed) return
        val checked = runCatching { SearchQrDecoder.checkedText(value) }.getOrElse {
            status.text = it.message; return
        }
        stopWork(); cameraWanted = false; pendingImage = null; preview.visibility = View.GONE
        decoded = checked; renderResult()
        status.text = "已识别，请选择下一步；内容不会自动打开或执行"
    }

    private fun renderResult() {
        text.text = decoded.orEmpty()
        search.isEnabled = decoded != null; copy.isEnabled = decoded != null
        link.visibility = if (decoded?.let(SearchQrDecoder::webUrl) != null) View.VISIBLE else View.GONE
    }

    private companion object { const val CAMERA_PERMISSION = 7301; const val IMAGE_PICK = 7302 }
}
