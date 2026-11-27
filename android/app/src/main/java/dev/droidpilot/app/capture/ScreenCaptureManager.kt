package dev.droidpilot.app.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import dev.droidpilot.app.accessibility.PilotAccessibilityService
import dev.droidpilot.app.protocol.ScreenInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min

data class CapturedScreen(
    val pngBytes: ByteArray,
    val method: String,
    val screen: ScreenInfo,
)

class MediaProjectionRequiredException(message: String) : IllegalStateException(message)

object ScreenCaptureManager {
    private var mediaProjection: MediaProjection? = null

    private val _hasProjection = MutableStateFlow(false)
    val hasProjection: StateFlow<Boolean> = _hasProjection.asStateFlow()

    fun setProjectionGrant(context: Context, resultCode: Int, data: Intent) {
        releaseProjection()
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = runCatching { mgr.getMediaProjection(resultCode, data) }.getOrNull()
        proj?.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    mediaProjection = null
                    _hasProjection.value = false
                }
            },
            Handler(Looper.getMainLooper()),
        )
        mediaProjection = proj
        _hasProjection.value = proj != null
    }

    fun getActiveProjection(): MediaProjection? = mediaProjection

    fun releaseProjection() {
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        _hasProjection.value = false
    }

    @Suppress("DEPRECATION")
    fun getScreenInfo(context: Context): ScreenInfo {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val densityDpi = context.resources.displayMetrics.densityDpi

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val rotation = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
            val bounds = wm.maximumWindowMetrics.bounds
            ScreenInfo(
                width = bounds.width(),
                height = bounds.height(),
                densityDpi = densityDpi,
                rotation = rotation,
            )
        } else {
            val rotation = wm.defaultDisplay.rotation
            val metrics = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(metrics)
            ScreenInfo(
                width = metrics.widthPixels,
                height = metrics.heightPixels,
                densityDpi = metrics.densityDpi,
                rotation = rotation,
            )
        }
    }

    suspend fun capturePng(
        context: Context,
        method: String = "auto",
        accessibilityService: PilotAccessibilityService? = PilotAccessibilityService.instance,
    ): CapturedScreen {
        val screen = getScreenInfo(context)
        val useAccessibility = when (method) {
            "accessibility" -> true
            "projection" -> false
            else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && accessibilityService != null
        }

        if (useAccessibility) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                throw MediaProjectionRequiredException("Accessibility screenshot requires Android 11+; grant Screen Capture.")
            }
            val service = accessibilityService
                ?: throw IllegalStateException("AccessibilityService is disabled.")
            val png = withTimeout(10_000L) { service.captureScreenshotPng() }
            return CapturedScreen(pngBytes = png, method = "accessibility", screen = screen)
        }

        val proj = mediaProjection
            ?: throw MediaProjectionRequiredException("Screen Capture (MediaProjection) grant required.")
        val png = captureViaProjection(proj, screen)
        return CapturedScreen(pngBytes = png, method = "projection", screen = screen)
    }

    private suspend fun captureViaProjection(projection: MediaProjection, screen: ScreenInfo): ByteArray {
        val width = screen.width.coerceAtLeast(1)
        val height = screen.height.coerceAtLeast(1)
        val densityDpi = screen.densityDpi.coerceAtLeast(1)
        val thread = HandlerThread("DroidPilotProjection").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        var virtualDisplay: VirtualDisplay? = null

        return try {
            withTimeout(5_000L) {
                suspendCancellableCoroutine { cont ->
                    reader.setOnImageAvailableListener({ r ->
                        val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                        if (!cont.isActive) {
                            image.close()
                            return@setOnImageAvailableListener
                        }
                        try {
                            val plane = image.planes[0]
                            val buffer = plane.buffer
                            val pixelStride = plane.pixelStride.coerceAtLeast(1)
                            val rowStride = plane.rowStride
                            val rowPadding = (rowStride - pixelStride * width).coerceAtLeast(0)
                            val paddedWidth = width + rowPadding / pixelStride

                            val paddedBitmap = Bitmap.createBitmap(
                                paddedWidth,
                                height,
                                Bitmap.Config.ARGB_8888,
                            )
                            paddedBitmap.copyPixelsFromBuffer(buffer)
                            val finalBitmap = if (paddedWidth == width) {
                                paddedBitmap
                            } else {
                                val cropW = min(paddedBitmap.width, width)
                                val cropH = min(paddedBitmap.height, height)
                                Bitmap.createBitmap(paddedBitmap, 0, 0, cropW, cropH).also {
                                    paddedBitmap.recycle()
                                }
                            }

                            val bytes = try {
                                ByteArrayOutputStream().use { out ->
                                    finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                                    out.toByteArray()
                                }
                            } finally {
                                finalBitmap.recycle()
                            }
                            r.setOnImageAvailableListener(null, null)
                            if (cont.isActive) cont.resume(bytes)
                        } catch (t: Throwable) {
                            if (cont.isActive) cont.resumeWithException(t)
                        } finally {
                            image.close()
                        }
                    }, handler)

                    try {
                        virtualDisplay = projection.createVirtualDisplay(
                            "DroidPilotCapture",
                            width,
                            height,
                            densityDpi,
                            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                            reader.surface,
                            null,
                            handler,
                        )
                    } catch (se: SecurityException) {
                        releaseProjection()
                        if (cont.isActive) {
                            cont.resumeWithException(
                                MediaProjectionRequiredException("MediaProjection expired or revoked; please re-grant Screen Capture."),
                            )
                        }
                    } catch (ise: IllegalStateException) {
                        releaseProjection()
                        if (cont.isActive) {
                            cont.resumeWithException(
                                MediaProjectionRequiredException("MediaProjection is no longer active; please re-grant Screen Capture."),
                            )
                        }
                    }
                }
            }
        } finally {
            runCatching { reader.setOnImageAvailableListener(null, null) }
            runCatching { virtualDisplay?.release() }
            runCatching { reader.close() }
            thread.quitSafely()
        }
    }
}
