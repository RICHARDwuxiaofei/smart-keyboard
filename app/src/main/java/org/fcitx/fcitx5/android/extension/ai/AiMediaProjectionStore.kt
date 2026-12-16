/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

object AiMediaProjectionStore {
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val permissionInFlight = AtomicBoolean(false)

    @Volatile
    private var projection: MediaProjection? = null

    @Volatile
    private var projectionCallback: MediaProjection.Callback? = null

    @Volatile
    private var pendingAfterGrant: (() -> Unit)? = null

    @Volatile
    private var pendingAfterDeny: ((String) -> Unit)? = null

    @Volatile
    private var appContext: Context? = null

    fun currentProjection(): MediaProjection? = projection

    fun requestPermission(
        context: Context,
        afterGrant: () -> Unit,
        afterDeny: (String) -> Unit = {}
    ) {
        appContext = context.applicationContext
        synchronized(lock) {
            pendingAfterGrant = afterGrant
            pendingAfterDeny = afterDeny
        }
        if (!permissionInFlight.compareAndSet(false, true)) {
            AiDebugLog.append(context, "CAPTURE permission request already in flight")
            return
        }
        AiDebugLog.append(context, "CAPTURE launching ScreenCapturePermissionActivity")
        val intent = Intent(context.applicationContext, ScreenCapturePermissionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            context.applicationContext.startActivity(intent)
        }.onFailure {
            permissionInFlight.set(false)
            onPermissionDenied("无法打开屏幕捕获授权界面：${it.message}")
        }
    }

    fun onPermissionGranted(context: Context, mediaProjection: MediaProjection) {
        appContext = context.applicationContext
        val callbackToRun: (() -> Unit)?
        synchronized(lock) {
            releaseProjectionLocked(stopProjection = true)
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    synchronized(lock) {
                        if (projection === mediaProjection) {
                            projection = null
                            projectionCallback = null
                        }
                    }
                    appContext?.let { ScreenCaptureForegroundService.stop(it) }
                }
            }
            mediaProjection.registerCallback(callback, mainHandler)
            projection = mediaProjection
            projectionCallback = callback
            callbackToRun = pendingAfterGrant
            pendingAfterGrant = null
            pendingAfterDeny = null
            permissionInFlight.set(false)
        }
        AiDebugLog.append(context, "CAPTURE permission granted")
        if (callbackToRun != null) {
            mainHandler.post(callbackToRun)
        }
    }

    fun onPermissionDenied(reason: String = "屏幕捕获授权已取消") {
        val denyCallback: ((String) -> Unit)?
        synchronized(lock) {
            denyCallback = pendingAfterDeny
            pendingAfterGrant = null
            pendingAfterDeny = null
            permissionInFlight.set(false)
        }
        appContext?.let {
            AiDebugLog.append(it, "CAPTURE permission denied: $reason")
            ScreenCaptureForegroundService.stop(it)
        }
        if (denyCallback != null) {
            mainHandler.post { denyCallback.invoke(reason) }
        }
    }

    fun invalidateProjection(context: Context? = null, stopProjection: Boolean = true) {
        synchronized(lock) {
            releaseProjectionLocked(stopProjection)
        }
        (context ?: appContext)?.let { ScreenCaptureForegroundService.stop(it) }
    }

    fun clearSession(context: Context? = null, stopProjection: Boolean = false) {
        synchronized(lock) {
            pendingAfterGrant = null
            pendingAfterDeny = null
            permissionInFlight.set(false)
            if (stopProjection) {
                releaseProjectionLocked(stopProjection = true)
            }
        }
        if (stopProjection) {
            (context ?: appContext)?.let { ScreenCaptureForegroundService.stop(it) }
        }
    }

    private fun releaseProjectionLocked(stopProjection: Boolean) {
        val current = projection
        val callback = projectionCallback
        projection = null
        projectionCallback = null
        if (current != null) {
            if (callback != null) {
                runCatching { current.unregisterCallback(callback) }
            }
            if (stopProjection) {
                runCatching { current.stop() }
            }
        }
    }
}
