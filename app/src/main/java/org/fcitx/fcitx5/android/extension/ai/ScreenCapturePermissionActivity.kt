/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber

class ScreenCapturePermissionActivity : Activity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var projectionManager: MediaProjectionManager
    private var permissionRequestStarted = false
    private var resultDelivered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionRequestStarted = savedInstanceState?.getBoolean(KEY_REQUEST_STARTED) == true
        projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        if (!permissionRequestStarted) {
            permissionRequestStarted = true
            runCatching {
                @Suppress("DEPRECATION")
                startActivityForResult(
                    projectionManager.createScreenCaptureIntent(),
                    REQUEST_CAPTURE_PERMISSION
                )
            }.onFailure { throwable ->
                Timber.w(throwable, "Failed to start screen capture permission intent")
                resultDelivered = true
                AiMediaProjectionStore.onPermissionDenied("启动录屏授权失败：${throwable.message}")
                finish()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(KEY_REQUEST_STARTED, permissionRequestStarted)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE_PERMISSION) {
            finish()
            return
        }
        resultDelivered = true
        if (resultCode != RESULT_OK || data == null) {
            AiMediaProjectionStore.onPermissionDenied("用户取消了屏幕捕获授权")
            finish()
            return
        }

        activityScope.launch {
            val fgsReady = ScreenCaptureForegroundService.ensureStarted(this@ScreenCapturePermissionActivity)
            if (!fgsReady) {
                AiMediaProjectionStore.onPermissionDenied("无法启动屏幕捕获前台服务")
                finish()
                return@launch
            }
            runCatching {
                projectionManager.getMediaProjection(resultCode, data)
            }.onSuccess { projection ->
                if (projection != null) {
                    AiMediaProjectionStore.onPermissionGranted(this@ScreenCapturePermissionActivity, projection)
                } else {
                    Timber.w("MediaProjectionManager returned null projection")
                    AiMediaProjectionStore.onPermissionDenied("系统未返回有效的屏幕捕获会话")
                }
            }.onFailure { throwable ->
                Timber.w(throwable, "Failed to create MediaProjection")
                AiMediaProjectionStore.onPermissionDenied("创建屏幕捕获会话失败：${throwable.message}")
            }
            finish()
        }
    }

    override fun onDestroy() {
        if (!resultDelivered && isFinishing) {
            AiMediaProjectionStore.onPermissionDenied("屏幕捕获授权页面被提前关闭")
        }
        activityScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_CAPTURE_PERMISSION = 0x5149
        private const val KEY_REQUEST_STARTED = "request_started"
    }
}
