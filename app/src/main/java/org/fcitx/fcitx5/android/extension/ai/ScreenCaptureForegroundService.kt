/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.fcitx.fcitx5.android.R
import timber.log.Timber

/**
 * Lightweight foreground service required on Android 10+ (API 29+) for MediaProjection.
 * On API 28 and below this service is not started.
 */
class ScreenCaptureForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ActionStop) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        val started = runCatching {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NotificationId,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NotificationId, notification)
            }
        }.onFailure {
            Timber.w(it, "Failed to start MediaProjection foreground service")
            AiDebugLog.append(this, "CAPTURE_FGS start failed: ${it.javaClass.simpleName}: ${it.message}")
        }.isSuccess

        isRunning = started
        readySignal?.complete(started)
        if (!started) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        readySignal?.complete(false)
        readySignal = null
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(ChannelId) != null) return
        val channel = NotificationChannel(
            ChannelId,
            "AI 屏幕辅助 OCR",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "用于本地离线单帧 OCR 屏幕捕获，图像仅在本机处理"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, ChannelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("AI 离线 OCR 已就绪")
            .setContentText("仅在手动触发时本地捕获单帧，不上传截图")
            .setSmallIcon(R.drawable.ic_baseline_extension_24)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val ChannelId = "ai_screen_capture_ocr"
        private const val NotificationId = 0x514A
        private const val ActionStop = "org.fcitx.fcitx5.android.extension.ai.STOP_CAPTURE_FGS"

        @Volatile
        private var isRunning = false

        @Volatile
        private var readySignal: CompletableDeferred<Boolean>? = null

        fun isRequired(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        suspend fun ensureStarted(context: Context, timeoutMs: Long = 3000L): Boolean {
            if (!isRequired()) return true
            if (isRunning) return true
            val signal = CompletableDeferred<Boolean>()
            readySignal = signal
            val appContext = context.applicationContext
            val intent = Intent(appContext, ScreenCaptureForegroundService::class.java)
            val started = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appContext.startForegroundService(intent)
                } else {
                    appContext.startService(intent)
                }
            }.onFailure {
                Timber.w(it, "Failed to request startForegroundService")
                signal.complete(false)
            }.isSuccess
            if (!started) return false
            return withTimeoutOrNull(timeoutMs) { signal.await() } == true
        }

        fun stop(context: Context) {
            if (!isRunning) return
            val appContext = context.applicationContext
            runCatching {
                appContext.stopService(Intent(appContext, ScreenCaptureForegroundService::class.java))
            }
            isRunning = false
        }
    }
}
