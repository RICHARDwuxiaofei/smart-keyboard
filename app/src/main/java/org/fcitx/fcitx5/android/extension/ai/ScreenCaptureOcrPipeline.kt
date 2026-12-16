/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

class ScreenCaptureOcrPipeline(
    private val context: Context
) {
    private val recognizer: TextRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    data class CaptureDimensions(
        val width: Int,
        val height: Int,
        val densityDpi: Int
    )

    private fun resolveDisplayDimensions(): CaptureDimensions {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val resourcesMetrics = context.resources.displayMetrics
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            val width = bounds.width().coerceAtLeast(1)
            val height = bounds.height().coerceAtLeast(1)
            return CaptureDimensions(width, height, resourcesMetrics.densityDpi)
        }
        val realMetrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        val display = windowManager.defaultDisplay
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(realMetrics)
        }
        val width = realMetrics.widthPixels.takeIf { it > 0 } ?: resourcesMetrics.widthPixels
        val height = realMetrics.heightPixels.takeIf { it > 0 } ?: resourcesMetrics.heightPixels
        val density = realMetrics.densityDpi.takeIf { it > 0 } ?: resourcesMetrics.densityDpi
        return CaptureDimensions(width.coerceAtLeast(1), height.coerceAtLeast(1), density)
    }

    suspend fun captureSingleFrame(
        mediaProjection: MediaProjection?,
        excludeBottomFromY: Int? = null,
        timeoutMs: Long = DefaultCaptureTimeoutMs
    ): Bitmap? {
        val projection = mediaProjection ?: return null
        val dims = resolveDisplayDimensions()
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                val handlerThread = HandlerThread("ai-screen-capture").apply { start() }
                val handler = Handler(handlerThread.looper)
                val imageReader = ImageReader.newInstance(
                    dims.width,
                    dims.height,
                    PixelFormat.RGBA_8888,
                    2
                )
                val completed = AtomicBoolean(false)
                var virtualDisplay: VirtualDisplay? = null

                lateinit var projectionCallback: MediaProjection.Callback

                fun cleanup() {
                    runCatching { imageReader.setOnImageAvailableListener(null, null) }
                    runCatching { virtualDisplay?.release() }
                    virtualDisplay = null
                    runCatching { projection.unregisterCallback(projectionCallback) }
                    runCatching { imageReader.close() }
                    runCatching { handlerThread.quitSafely() }
                }

                fun finish(bitmap: Bitmap?) {
                    if (!completed.compareAndSet(false, true)) {
                        bitmap?.recycle()
                        return
                    }
                    cleanup()
                    if (continuation.isActive) {
                        continuation.resume(bitmap)
                    } else {
                        bitmap?.recycle()
                    }
                }

                projectionCallback = object : MediaProjection.Callback() {
                    override fun onStop() {
                        finish(null)
                    }
                }

                continuation.invokeOnCancellation {
                    if (completed.compareAndSet(false, true)) {
                        cleanup()
                    }
                }

                try {
                    projection.registerCallback(projectionCallback, handler)
                    imageReader.setOnImageAvailableListener({ reader ->
                        if (completed.get()) return@setOnImageAvailableListener
                        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                        val bitmap = runCatching {
                            image.use { img ->
                                val full = img.toBitmap(dims.width, dims.height)
                                cropExcludingKeyboard(full, excludeBottomFromY)
                            }
                        }.onFailure {
                            Timber.w(it, "Failed to convert screen capture frame to Bitmap")
                            AiDebugLog.append(context, "OCR bitmap conversion failed: ${it.message}")
                        }.getOrNull()
                        if (bitmap != null) {
                            finish(bitmap)
                        }
                    }, handler)

                    virtualDisplay = projection.createVirtualDisplay(
                        "ai-data-assistance-single-frame",
                        dims.width,
                        dims.height,
                        dims.densityDpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        imageReader.surface,
                        null,
                        handler
                    )
                } catch (e: Throwable) {
                    Timber.w(e, "Failed to create VirtualDisplay for OCR capture")
                    AiDebugLog.append(context, "OCR createVirtualDisplay failed: ${e.javaClass.simpleName}: ${e.message}")
                    if (e is SecurityException || e is IllegalStateException) {
                        AiMediaProjectionStore.invalidateProjection(context, stopProjection = true)
                    }
                    finish(null)
                }
            }
        }
    }

    suspend fun recognizeOffline(bitmap: Bitmap): String = suspendCancellableCoroutine { continuation ->
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(inputImage)
            .addOnSuccessListener { result ->
                if (continuation.isActive) {
                    continuation.resume(result.text.trim())
                }
            }
            .addOnFailureListener { throwable ->
                Timber.w(throwable, "Offline OCR failed")
                AiDebugLog.append(context, "OCR mlkit failure: ${throwable.javaClass.simpleName}: ${throwable.message}")
                if (continuation.isActive) {
                    continuation.resume("")
                }
            }
    }

    suspend fun extractTextOnce(
        mediaProjection: MediaProjection?,
        excludeBottomFromY: Int? = null
    ): String = withContext(Dispatchers.IO) {
        val bitmap = captureSingleFrame(mediaProjection, excludeBottomFromY) ?: return@withContext ""
        try {
            recognizeOffline(bitmap)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    fun close() {
        runCatching { recognizer.close() }
    }

    private fun Image.toBitmap(expectedWidth: Int, expectedHeight: Int): Bitmap {
        val plane = planes.first()
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * expectedWidth
        val paddedWidth = expectedWidth + rowPadding / pixelStride
        val paddedBitmap = Bitmap.createBitmap(paddedWidth, expectedHeight, Bitmap.Config.ARGB_8888)
        paddedBitmap.copyPixelsFromBuffer(buffer)
        if (paddedWidth == expectedWidth) {
            return paddedBitmap
        }
        val cropped = Bitmap.createBitmap(paddedBitmap, 0, 0, expectedWidth, expectedHeight)
        paddedBitmap.recycle()
        return cropped
    }

    private inline fun <T : AutoCloseable?, R> T.use(block: (T) -> R): R {
        try {
            return block(this)
        } finally {
            runCatching { this?.close() }
        }
    }

    companion object {
        private const val DefaultCaptureTimeoutMs = 3500L

        internal fun computeCropHeight(fullHeight: Int, excludeBottomFromY: Int?): Int {
            if (excludeBottomFromY == null) return fullHeight
            if (excludeBottomFromY <= 0 || excludeBottomFromY >= fullHeight) return fullHeight
            // Keep at least 25% of screen height; otherwise fall back to full screen.
            val minUsefulHeight = (fullHeight * 0.25f).toInt().coerceAtLeast(120)
            return if (excludeBottomFromY >= minUsefulHeight) excludeBottomFromY else fullHeight
        }

        private fun cropExcludingKeyboard(bitmap: Bitmap, excludeBottomFromY: Int?): Bitmap {
            val cropHeight = computeCropHeight(bitmap.height, excludeBottomFromY)
            if (cropHeight >= bitmap.height) return bitmap
            val cropped = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, cropHeight)
            bitmap.recycle()
            return cropped
        }
    }
}
