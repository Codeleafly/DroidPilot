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
import android.util.DisplayMetrics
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
        val proj = mgr.getMediaProjection(resultCode, data)
        proj?.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    mediaProjection = null
                    _hasProjection.value = false
                }
            },
            null,
        )
        mediaProjection = proj
        _hasProjection.value = proj != null
    }

    fun getActiveProjection(): MediaProjection? = mediaProjection

    fun releaseProjection() {
        mediaProjection?.stop()
        mediaProjection = null
        _hasProjection.value = false
    }

    @Suppress("DEPRECATION")
    fun getScreenInfo(context: Context): ScreenInfo {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val densityDpi = context.resources.displayMetrics.densityDpi
        val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.display?.rotation ?: Surface.ROTATION_0
        } else {
            wm.defaultDisplay.rotation
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            ScreenInfo(
                width = bounds.width(),
                height = bounds.height(),
                densityDpi = densityDpi,
                rotation = rotation,
            )
        } else {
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
            val png = service.captureScreenshotPng()
            return CapturedScreen(pngBytes = png, method = "accessibility", screen = screen)
        }

        val proj = mediaProjection
            ?: throw MediaProjectionRequiredException("Screen Capture (MediaProjection) grant required.")
        val png = captureViaProjection(proj, screen)
        return CapturedScreen(pngBytes = png, method = "projection", screen = screen)
    }

    private suspend fun captureViaProjection(projection: MediaProjection, screen: ScreenInfo): ByteArray {
        val thread = HandlerThread("DroidPilotProjection").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(screen.width, screen.height, PixelFormat.RGBA_8888, 2)
        var virtualDisplay: VirtualDisplay? = null

        return try {
            withTimeout(5_000L) {
                suspendCancellableCoroutine { cont ->
                    reader.setOnImageAvailableListener({ r ->
                        val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                        try {
                            val plane = image.planes[0]
                            val buffer = plane.buffer
                            val pixelStride = plane.pixelStride
                            val rowStride = plane.rowStride
                            val rowPadding = rowStride - pixelStride * screen.width

                            val paddedBitmap = Bitmap.createBitmap(
                                screen.width + rowPadding / pixelStride,
                                screen.height,
                                Bitmap.Config.ARGB_8888,
                            )
                            paddedBitmap.copyPixelsFromBuffer(buffer)
                            val cropped = Bitmap.createBitmap(paddedBitmap, 0, 0, screen.width, screen.height)
                            paddedBitmap.recycle()

                            val bytes = ByteArrayOutputStream().use { out ->
                                cropped.compress(Bitmap.CompressFormat.PNG, 100, out)
                                out.toByteArray()
                            }
                            cropped.recycle()
                            r.setOnImageAvailableListener(null, null)
                            if (cont.isActive) cont.resume(bytes)
                        } catch (t: Throwable) {
                            if (cont.isActive) cont.resumeWithException(t)
                        } finally {
                            image.close()
                        }
                    }, handler)

                    virtualDisplay = projection.createVirtualDisplay(
                        "DroidPilotCapture",
                        screen.width,
                        screen.height,
                        screen.densityDpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        reader.surface,
                        null,
                        handler,
                    )
                }
            }
        } finally {
            virtualDisplay?.release()
            reader.close()
            thread.quitSafely()
        }
    }
}
