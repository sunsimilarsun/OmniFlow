package dev.omniflow.omniflow

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import android.view.TextureView
import java.util.concurrent.atomic.AtomicLong

/** Camera state belongs to the main thread; image copying and QR decoding never do. */
internal class SearchQrCamera(private val context: Context, private val texture: TextureView,
                              private val result: (String) -> Unit, private val reportError: (String) -> Unit) {
    private val ui = Handler(Looper.getMainLooper())
    private val images = HandlerThread("search-qr-frames").apply { start() }
    private val frames = Handler(images.looper)
    private val decoder = SearchLoadCoordinator("search-qr-decode")
    private val decoding = AtomicLong(-1)
    @Volatile private var generation = 0L
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var preview: Surface? = null
    private var closed = false
    private var size: Size? = null
    private var sensorOrientation = 0
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private var listening = false
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (!closed && displayId == texture.display?.displayId) transform()
        }
    }

    @SuppressLint("MissingPermission") // Rechecked here as well as by the explicit Activity permission flow.
    fun start() {
        check(Looper.myLooper() == Looper.getMainLooper())
        stop()
        if (closed || !texture.isAvailable) return
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            reportError("尚未允许相机；可重试授权或选择图片识别")
            return
        }
        val token = generation
        try {
            val manager = context.getSystemService(CameraManager::class.java) ?: error("本机没有相机服务")
            val choices = manager.cameraIdList.map { it to manager.getCameraCharacteristics(it) }
            val selected = choices.firstOrNull { it.second.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                ?: choices.firstOrNull() ?: error("本机没有可用相机，请选择图片")
            val properties = selected.second
            val outputs = properties.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: error("相机未提供预览格式")
            val previewSizes = outputs.getOutputSizes(android.graphics.SurfaceTexture::class.java)?.toSet().orEmpty()
            val compatible = outputs.getOutputSizes(ImageFormat.YUV_420_888).orEmpty().filter {
                it in previewSizes && it.width in 1..SearchQrDecoder.MAX_EDGE && it.height in 1..SearchQrDecoder.MAX_EDGE
            }
            val chosen = compatible.filter { it.width.toLong() * it.height <= 1280L * 720 }
                .maxByOrNull { it.width * it.height } ?: compatible.minByOrNull { it.width * it.height }
                ?: error("相机没有支持的扫码预览尺寸，请选择图片")
            size = chosen
            sensorOrientation = properties.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            texture.surfaceTexture?.setDefaultBufferSize(chosen.width, chosen.height)
            preview = Surface(texture.surfaceTexture ?: error("相机预览尚未就绪"))
            displayManager?.registerDisplayListener(displayListener, ui)
            listening = true
            transform()
            val output = ImageReader.newInstance(chosen.width, chosen.height, ImageFormat.YUV_420_888, 2)
            reader = output
            var lastFrameAt = 0L
            output.setOnImageAvailableListener({ source ->
                val image = try { source.acquireLatestImage() } catch (_: IllegalStateException) { null } ?: return@setOnImageAvailableListener
                try {
                    val now = SystemClock.elapsedRealtime()
                    if (token != generation || now - lastFrameAt < 250 || !decoding.compareAndSet(-1, token)) return@setOnImageAvailableListener
                    lastFrameAt = now
                    val width = chosen.width; val height = chosen.height
                    val prepared = SearchQrDecoder.attempt {
                        val plane = image.planes[0]
                        SearchQrDecoder.plane(plane.buffer, width, height, plane.rowStride, plane.pixelStride)
                    }
                    if (prepared.isFailure) {
                        decoding.compareAndSet(token, -1)
                        ui.post { failed(token, prepared.exceptionOrNull()?.message ?: "相机帧无法读取，请重试或选择图片") }
                        return@setOnImageAvailableListener
                    }
                    val frame = prepared.getOrThrow()
                    val accepted = decoder.submit { current ->
                        try {
                            if (token != generation || !current()) return@submit
                            val decoded = SearchQrDecoder.attempt { SearchQrDecoder.luminance(frame, width, height) }
                            if (token != generation || !current()) return@submit
                            ui.post {
                                if (!closed && token == generation) decoded.fold({ text ->
                                    if (text != null) { stop(); result(text) }
                                }, { failure -> stop(); reportError(failure.message ?: "二维码内容无法读取，请重试") })
                            }
                        } finally { decoding.compareAndSet(token, -1) }
                    }
                    if (!accepted) decoding.compareAndSet(token, -1)
                } finally { image.close() }
            }, frames)
            manager.openCamera(selected.first, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (closed || token != generation) { device.close(); return }
                    camera = device
                    try {
                        val surfaces = listOf(preview ?: error("预览已关闭"), output.surface)
                        @Suppress("DEPRECATION")
                        device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(value: CameraCaptureSession) {
                                if (closed || token != generation) { value.close(); return }
                                session = value
                                try {
                                    val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        surfaces.forEach(::addTarget)
                                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                        val focusModes = properties.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
                                        val mode = listOf(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO).firstOrNull { it in focusModes }
                                        if (mode != null) set(CaptureRequest.CONTROL_AF_MODE, mode)
                                    }.build()
                                    value.setRepeatingRequest(request, null, ui)
                                } catch (_: OutOfMemoryError) { failed(token, SearchQrDecoder.MEMORY_MESSAGE) }
                                catch (failure: Exception) { failed(token, failure.message ?: "无法开始相机预览") }
                            }
                            override fun onConfigureFailed(value: CameraCaptureSession) {
                                value.close(); failed(token, "相机预览配置失败，请重试或选择图片")
                            }
                        }, ui)
                    } catch (_: OutOfMemoryError) { failed(token, SearchQrDecoder.MEMORY_MESSAGE) }
                    catch (failure: Exception) { failed(token, failure.message ?: "相机预览失败") }
                }
                override fun onDisconnected(device: CameraDevice) {
                    device.close(); failed(token, "相机已断开，请重试或选择图片")
                }
                override fun onError(device: CameraDevice, code: Int) {
                    device.close(); failed(token, "相机暂不可用（$code），请关闭其他相机应用后重试")
                }
            }, ui)
        } catch (_: OutOfMemoryError) { failed(token, SearchQrDecoder.MEMORY_MESSAGE) }
        catch (failure: Exception) { failed(token, failure.message ?: "无法打开相机，请重试或选择图片") }
    }

    private fun failed(token: Long, message: String) {
        if (closed || token != generation) return
        stop(); reportError(message)
    }

    @Suppress("DEPRECATION")
    fun transform() {
        val buffer = size ?: return
        if (texture.width <= 0 || texture.height <= 0) return
        val rotation = when (texture.display?.rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
        texture.setTransform(previewTransform(buffer.width, buffer.height, texture.width, texture.height,
            sensorOrientation, rotation))
    }

    fun stop() {
        generation++
        decoder.cancel()
        decoding.set(-1)
        if (listening) displayManager?.unregisterDisplayListener(displayListener)
        listening = false
        session?.let { runCatching { it.stopRepeating() }; runCatching { it.close() } }; session = null
        camera?.let { runCatching { it.close() } }; camera = null
        reader?.let { runCatching { it.close() } }; reader = null
        preview?.release(); preview = null
        size = null
    }

    fun close() {
        if (closed) return
        closed = true; stop(); decoder.close(); images.quitSafely()
    }

    internal companion object {
        /** TextureView already applies the camera's sensor orientation/mirroring. Undo only its
         * aspect stretch, compensate display rotation, then center-crop with one uniform scale.
         * See developer.android.com/media/camera/camera2/camera-preview#textureview. */
        fun previewTransform(bufferWidth: Int, bufferHeight: Int, viewWidth: Int, viewHeight: Int,
                             sensorDegrees: Int, displayDegrees: Int): Matrix {
            require(bufferWidth > 0 && bufferHeight > 0 && viewWidth > 0 && viewHeight > 0)
            require(sensorDegrees in setOf(0, 90, 180, 270) && displayDegrees in setOf(0, 90, 180, 270))
            val naturalWidth = if (sensorDegrees % 180 == 0) bufferWidth else bufferHeight
            val naturalHeight = if (sensorDegrees % 180 == 0) bufferHeight else bufferWidth
            val rotatedWidth = if (displayDegrees % 180 == 0) naturalWidth else naturalHeight
            val rotatedHeight = if (displayDegrees % 180 == 0) naturalHeight else naturalWidth
            val w = viewWidth.toFloat(); val h = viewHeight.toFloat()
            val scale = maxOf(w / rotatedWidth, h / rotatedHeight)
            return Matrix().apply {
                setScale(naturalWidth / w, naturalHeight / h, w / 2, h / 2)
                postRotate(-displayDegrees.toFloat(), w / 2, h / 2)
                postScale(scale, scale, w / 2, h / 2)
            }
        }
    }
}
