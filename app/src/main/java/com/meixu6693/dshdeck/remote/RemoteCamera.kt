package com.meixu6693.dshdeck.remote

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.components.TopBar
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

@Composable
internal fun RemoteCamera(typing: Boolean, enterAddress: () -> Unit, onBack: () -> Unit, onCode: (String) -> Unit) {
    val context = LocalContext.current
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val accept by rememberUpdatedState(onCode)
    var allowed by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var failed by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) request.launch(Manifest.permission.CAMERA) }
    BackHandler(onBack = onBack)
    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
            TopBar(tr(R.string.remote_scan), left = DeckIcons.Back, onLeft = onBack, leftLabel = tr(R.string.back))
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                val message = when {
                    !allowed -> R.string.remote_camera_permission
                    failed -> R.string.remote_camera_failed
                    else -> R.string.remote_scan_help
                }
                Text(tr(message), Modifier.fillMaxWidth().padding(bottom = 18.dp), textAlign = TextAlign.Center,
                    style = DeckType.Value, color = DeckTheme.colors.ink2)
                if (!allowed || failed) {
                    DeckButton(tr(R.string.remote_camera_retry), {
                        if (!allowed) request.launch(Manifest.permission.CAMERA) else failed = false
                    }, Modifier.fillMaxWidth())
                } else if (!typing && state == Lifecycle.State.RESUMED) {
                    val preview = remember { TextureView(context) }
                    AndroidView(factory = { preview }, modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                        .clip(DeckShapes.Card).background(Color.Black))
                    DisposableEffect(preview) {
                        val scanner = CameraReader(preview, { accept(it) }, { failed = true })
                        scanner.start()
                        onDispose { scanner.close() }
                    }
                }
                DeckButton(tr(R.string.remote_address), enterAddress, Modifier.fillMaxWidth(),
                    com.meixu6693.dshdeck.ui.components.ButtonKind.Text)
            }
        }
    }
}

/** Preview frames stay on the phone. Only the first decoded QR text leaves the camera reader. */
private class CameraReader(
    private val preview: TextureView, private val onCode: (String) -> Unit, private val onFailure: () -> Unit,
) : TextureView.SurfaceTextureListener {
    private val worker = HandlerThread("DeckQr").apply { start() }
    private val handler = Handler(worker.looper)
    private val decoder = QRCodeReader()
    private var camera: CameraDevice? = null
    private var surface: Surface? = null
    private var images: ImageReader? = null
    @Volatile private var closed = false
    private var delivered = false
    private var lastFrame = 0L

    fun start() {
        preview.surfaceTextureListener = this
        preview.surfaceTexture?.let { onSurfaceTextureAvailable(it, preview.width, preview.height) }
    }

    private fun fail() { preview.post { if (!closed) onFailure() } }

    @SuppressLint("MissingPermission")
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (closed || surface != null) return
        try {
            val manager = preview.context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = manager.cameraIdList.first { manager.getCameraCharacteristics(it)
                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
            val info = manager.getCameraCharacteristics(id)
            val map = requireNotNull(info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP))
            val yuv = map.getOutputSizes(ImageFormat.YUV_420_888).toSet()
            val size = map.getOutputSizes(SurfaceTexture::class.java)
                .filter { it in yuv && it.width <= 1920 && it.height >= 480 }
                .minBy { kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 960) }
            texture.setDefaultBufferSize(size.width, size.height)
            val ratio = size.width.toFloat() / size.height
            val portrait = info.get(CameraCharacteristics.SENSOR_ORIENTATION)?.rem(180) == 90
            preview.setTransform(Matrix().apply {
                setScale(if (portrait) 1f else ratio, if (portrait) ratio else 1f, width / 2f, height / 2f)
            })
            val output = Surface(texture).also { surface = it }
            val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
            images = reader
            reader.setOnImageAvailableListener(::read, handler)
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                @Suppress("DEPRECATION")
                override fun onOpened(device: CameraDevice) {
                    if (closed) { device.close(); return }
                    camera = device
                    try {
                        val outputs = listOf(output, reader.surface)
                        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            outputs.forEach { addTarget(it) }
                            if (info.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(
                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true) {
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }
                        }.build()
                        device.createCaptureSession(outputs, object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                if (closed) { session.close(); return }
                                try { session.setRepeatingRequest(request, null, handler) } catch (_: Exception) { fail() }
                            }
                            override fun onConfigureFailed(session: CameraCaptureSession) = fail()
                        }, handler)
                    } catch (_: Exception) { fail() }
                }
                override fun onDisconnected(device: CameraDevice) { device.close(); fail() }
                override fun onError(device: CameraDevice, error: Int) { device.close(); fail() }
            }, handler)
        } catch (_: Exception) { fail() }
    }

    private fun read(reader: ImageReader) {
        if (closed) return
        try {
            reader.acquireLatestImage()?.use { image ->
                val now = SystemClock.elapsedRealtime()
                if (delivered || now - lastFrame < 190) return
                lastFrame = now
                val plane = image.planes[0]
                val side = minOf(image.width, image.height)
                val pixels = ByteArray(side * side)
                val offset = (image.height - side) / 2 * plane.rowStride + (image.width - side) / 2
                val buffer = plane.buffer
                for (row in 0 until side) {
                    buffer.position(offset + row * plane.rowStride)
                    buffer.get(pixels, row * side, side)
                }
                val input = PlanarYUVLuminanceSource(pixels, side, side, 0, 0, side, side, false)
                val text = decoder.decode(BinaryBitmap(HybridBinarizer(input))).text
                if (!text.isNullOrEmpty() && text.length <= 2331) {
                    delivered = true
                    preview.post { if (!closed) onCode(text) }
                }
            }
        } catch (_: ReaderException) {
            // Keep looking for a complete code in the next frame.
        } catch (_: IllegalStateException) {
            if (!closed) fail()
        } finally { decoder.reset() }
    }

    fun close() {
        if (closed) return
        closed = true
        preview.surfaceTextureListener = null
        handler.post {
            camera?.close()
            images?.close()
            surface?.release()
            worker.quitSafely()
        }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { close(); return true }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
}
