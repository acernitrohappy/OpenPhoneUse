package com.phoneuse.ui.settings

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.phoneuse.i18n.tr
import com.phoneuse.pc.QrFrameReader
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.pu
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.max

/** Whether the app may use the camera now (asked only when the owner taps "Scan QR"). */
internal fun cameraGranted(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/**
 * GOLOS K79: the camera preview that reads ГОЛОС ПК's pairing QR code: the platform camera (Camera2, no camera
 * library) and ZXing's reader ([QrFrameReader], com.google.zxing:core, Apache 2.0). [accept] decides whether a read
 * text is the one wanted (a golos-pc:// link); anything else is ignored and scanning goes on. The camera closes when
 * the owner leaves the screen or the app, and when a code is accepted. Nothing read is logged.
 */
@Composable
internal fun QrScanner(accept: (String) -> Boolean, onResult: (String) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val c = pu
    val context = LocalContext.current
    val lifecycle = (LocalActivity.current as? LifecycleOwner)?.lifecycle
    val latestAccept by rememberUpdatedState(accept)
    val latestResult by rememberUpdatedState(onResult)
    val latestClose by rememberUpdatedState(onClose)
    var aspect by remember { mutableStateOf(3f / 4f) }
    var failed by remember { mutableStateOf(false) }
    val camera = remember {
        QrCamera(
            context.applicationContext,
            accept = { latestAccept(it) },
            onFound = { text -> latestResult(text) },
            onFailed = { failed = true },
        )
    }
    DisposableEffect(camera, lifecycle) {
        // Leaving the app closes the camera (Android takes it away from a background app anyway).
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) latestClose()
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            camera.close()
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            tr("Point the camera at the QR code in the Lucirion Voice PC window or page.", "Lucirion Voice PC 창이나 페이지의 QR 코드에 카메라를 맞추세요."),
            fontSize = 13.sp, color = c.textSub,
        )
        Box(Modifier.fillMaxWidth().aspectRatio(aspect).clip(RoundedCornerShape(14.dp)).background(Color.Black)) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { view ->
                        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                                val rotation = runCatching { ctx.display?.rotation }.getOrNull() ?: Surface.ROTATION_0
                                val size = camera.start(surface)
                                if (size == null) {
                                    failed = true
                                } else {
                                    val portrait = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180
                                    aspect = if (portrait) size.height.toFloat() / size.width else size.width.toFloat() / size.height
                                    transform(view, size, rotation)
                                }
                            }

                            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                                val rotation = runCatching { ctx.display?.rotation }.getOrNull() ?: Surface.ROTATION_0
                                camera.size?.let { transform(view, it, rotation) }
                            }

                            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                camera.close()
                                return true
                            }

                            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().aspectRatio(aspect),
            )
        }
        if (failed) {
            Text(
                tr(
                    "The camera did not open. Use \"Paste the pairing link\" below, or type the address and the code.",
                    "카메라가 열리지 않았어요. 아래 '페어링 링크 붙여넣기'를 쓰거나 주소와 코드를 입력하세요.",
                ),
                fontSize = 13.sp, color = c.accentText,
            )
        }
        PuButton(tr("Cancel", "취소"), onClose, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
    }
}

/** The preview upright in the view (as in Android's Camera2 sample): rotated for landscape, turned for upside down. */
private fun transform(view: TextureView, size: Size, rotation: Int) {
    val w = view.width.toFloat()
    val h = view.height.toFloat()
    if (w <= 0f || h <= 0f) return
    val m = Matrix()
    val viewRect = RectF(0f, 0f, w, h)
    val cx = viewRect.centerX()
    val cy = viewRect.centerY()
    if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
        val buffer = RectF(0f, 0f, size.height.toFloat(), size.width.toFloat())
        buffer.offset(cx - buffer.centerX(), cy - buffer.centerY())
        m.setRectToRect(viewRect, buffer, Matrix.ScaleToFit.FILL)
        val scale = max(h / size.height, w / size.width)
        m.postScale(scale, scale, cx, cy)
        m.postRotate(90f * (rotation - 2), cx, cy)
    } else if (rotation == Surface.ROTATION_180) {
        m.postRotate(180f, cx, cy)
    }
    view.setTransform(m)
}

/** The back camera feeding the preview and a small YUV stream that ZXing reads, on a thread of its own. */
private class QrCamera(
    private val context: Context,
    private val accept: (String) -> Boolean,
    private val onFound: (String) -> Unit,
    private val onFailed: () -> Unit,
) {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var preview: Surface? = null
    @Volatile private var done = false
    private var autofocus = false
    var size: Size? = null
        private set

    private val frames = QrFrameReader()

    /** Opens the camera into [texture]; the size of the stream, or null when there is no usable camera. */
    @SuppressLint("MissingPermission") // cameraGranted() is checked right here; the screen asks before showing this.
    @Synchronized
    fun start(texture: SurfaceTexture): Size? {
        if (!cameraGranted(context)) return null
        close() // a surface made again (the view came back): start over
        done = false
        val manager = context.getSystemService(CameraManager::class.java) ?: return null
        return try {
            val id = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                ?: manager.cameraIdList.firstOrNull() ?: return null
            val chars = manager.getCameraCharacteristics(id)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
            autofocus = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                ?.contains(CameraCharacteristics.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true
            val yuv = map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
            val tex = map.getOutputSizes(SurfaceTexture::class.java)?.toSet().orEmpty()
            val chosen = pickSize(yuv.filter { it in tex }.ifEmpty { yuv }) ?: return null
            size = chosen
            val t = HandlerThread("golos-qr").also { it.start() }
            thread = t
            val h = Handler(t.looper)
            handler = h
            texture.setDefaultBufferSize(chosen.width, chosen.height)
            preview = Surface(texture)
            val r = ImageReader.newInstance(chosen.width, chosen.height, ImageFormat.YUV_420_888, 2)
            reader = r
            r.setOnImageAvailableListener({ read(it) }, h)
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (done) {
                        camera.close()
                        return
                    }
                    device = camera
                    configure(camera, h)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    device = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    device = null
                    onFailed()
                }
            }, h)
            chosen
        } catch (e: CameraAccessException) {
            close()
            null
        } catch (e: SecurityException) {
            close()
            null
        } catch (e: IllegalArgumentException) {
            close()
            null
        }
    }

    private fun configure(camera: CameraDevice, h: Handler) {
        val p = preview ?: return
        val r = reader ?: return
        val executor = Executor { h.post(it) }
        val config = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            listOf(OutputConfiguration(p), OutputConfiguration(r.surface)),
            executor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (done) {
                        s.close()
                        return
                    }
                    session = s
                    try {
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(p)
                            addTarget(r.surface)
                            if (autofocus) set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }.build()
                        s.setRepeatingRequest(request, null, h)
                    } catch (e: CameraAccessException) {
                        onFailed()
                    } catch (e: IllegalStateException) {
                        // closed meanwhile
                    }
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    onFailed()
                }
            },
        )
        try {
            camera.createCaptureSession(config)
        } catch (e: CameraAccessException) {
            onFailed()
        } catch (e: IllegalStateException) {
            // closed meanwhile
        }
    }

    /** One frame: the luminance plane to ZXing. Most frames hold no code; those pass silently. */
    private fun read(r: ImageReader) {
        val image = try {
            r.acquireLatestImage()
        } catch (e: IllegalStateException) {
            null
        } ?: return
        try {
            if (done) return
            decode(image)
        } catch (e: IllegalStateException) {
            // the reader closed under this frame (the screen went away)
        } finally {
            runCatching { image.close() }
        }
    }

    private fun decode(image: Image) {
        val plane = image.planes[0]
        val luma = QrFrameReader.luma(plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride)
        val text = frames.read(luma, image.width, image.height)
        if (text != null && accept(text)) {
            done = true
            handler?.post { close() }
            Handler(context.mainLooper).post { onFound(text) }
        }
    }

    @Synchronized
    fun close() {
        done = true
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        runCatching { reader?.close() }
        reader = null
        runCatching { preview?.release() }
        preview = null
        thread?.quitSafely()
        thread = null
        handler = null
    }

    /** About 1280×720: enough for a code on a monitor, light enough to read every frame. */
    private fun pickSize(sizes: List<Size>): Size? =
        sizes.filter { it.width <= 1920 && it.height <= 1080 }.ifEmpty { sizes }
            .minByOrNull { abs(it.width * it.height - 1280 * 720) }
}
