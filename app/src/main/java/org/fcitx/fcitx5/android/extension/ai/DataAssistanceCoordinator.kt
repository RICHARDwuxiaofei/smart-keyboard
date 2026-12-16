/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.content.ClipData
import android.media.projection.MediaProjection
import android.os.SystemClock
import android.view.inputmethod.ExtractedTextRequest
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.utils.clipboardManager
import timber.log.Timber
import java.util.concurrent.atomic.AtomicLong

class DataAssistanceCoordinator private constructor(
    private val service: FcitxInputMethodService
) {
    private val skillDao by lazy { LocalSkillDatabase.getInstance(service).skillDao() }
    private val configStore by lazy { AiConfigStore(service) }
    private val injector by lazy { SmoothTextInjector(service, service.lifecycleScope) }
    private val ocrPipeline by lazy { ScreenCaptureOcrPipeline(service) }
    private val generationCounter = AtomicLong(0L)

    @Volatile
    private var mediaProjection: MediaProjection? = null

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var cachedRawText: String = ""

    @Volatile
    private var cachedFinalResult: String = ""

    fun setMediaProjection(projection: MediaProjection?) {
        mediaProjection = projection
    }

    fun isAiEnabled(): Boolean = configStore.enabled

    fun isManualModeEnabled(): Boolean {
        return configStore.enabled && configStore.triggerMode == AiTriggerMode.ManualInput
    }

    /**
     * Triggered by Space key long-press.
     * Returns true if handled by AI assistance, false if caller should fall back to default IME behavior.
     */
    fun triggerSpaceLongPress(): Boolean {
        if (!configStore.enabled) return false
        if (AiManualInputPanel.isVisible()) {
            triggerManualInputAssistance()
            return true
        }
        triggerDataAssistance(configStore.triggerMode)
        return true
    }

    fun triggerDataAssistance() {
        if (!configStore.enabled) {
            notifyUser("AI 模式未开启，请在右上角“三个点”菜单开启")
            return
        }
        triggerDataAssistance(configStore.triggerMode)
    }

    fun triggerDataAssistance(mode: AiTriggerMode) {
        if (!configStore.enabled) {
            notifyUser("AI 模式未开启，请在右上角“三个点”菜单开启")
            return
        }
        when (mode) {
            AiTriggerMode.Screenshot -> triggerScreenshotOcrAssistance()
            AiTriggerMode.ManualInput -> triggerCurrentInputAssistance()
        }
    }

    fun triggerScreenshotOcrAssistance() {
        if (!configStore.enabled) {
            notifyUser("AI 模式未开启，请在右上角“三个点”菜单开启")
            return
        }
        val projection = mediaProjection ?: AiMediaProjectionStore.currentProjection()
        if (projection == null) {
            log("OCR permission required; requesting MediaProjection")
            notifyUser("请授权屏幕捕获用于本地离线 OCR")
            AiMediaProjectionStore.requestPermission(
                context = service,
                afterGrant = {
                    service.lifecycleScope.launch {
                        delay(350L)
                        triggerScreenshotOcrAssistance()
                    }
                },
                afterDeny = { reason ->
                    log("OCR permission denied: $reason")
                    notifyUser(reason)
                }
            )
            return
        }

        val sequence = generationCounter.incrementAndGet()
        activeJob?.cancel()
        activeJob = service.lifecycleScope.launch {
            try {
                AiCandidateOverlay.setLoading("⏳ 本地 OCR 识别中...")
                val excludeFromY = service.getKeyboardTopYOnScreen()
                log("OCR capture start excludeBottomFromY=$excludeFromY")
                val ocrText = ocrPipeline.extractTextOnce(projection, excludeBottomFromY = excludeFromY).trim()
                if (sequence != generationCounter.get()) return@launch
                if (ocrText.isBlank()) {
                    log("OCR completed with empty text")
                    AiCandidateOverlay.clear()
                    notifyUser("未识别到有效屏幕文字，请确认画面后重试")
                    return@launch
                }
                log("OCR extracted textLength=${ocrText.length}")
                resolveAndPublishInCoroutine(rawText = ocrText, sequence = sequence, source = "OCR")
            } catch (e: CancellationException) {
                log("OCR request cancelled")
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "Screenshot OCR assistance workflow failed")
                log("OCR failure ${e.javaClass.simpleName}: ${e.message}")
                AiCandidateOverlay.clear()
                AiInlinePanel.clear()
                notifyUser("OCR 处理失败：${e.message ?: "未知错误"}")
            }
        }
    }

    fun openManualInputFromPeriodKey() {
        if (!configStore.enabled) {
            log("PERIOD long-press ignored: AI mode disabled")
            notifyUser("AI 模式未开启，请在右上角“三个点”菜单开启")
            return
        }
        clearStaleCandidateOverlayForTyping()
        resetFcitxComposing()
        AiManualInputPanel.show(replace = false)
        log("MANUAL panel opened via period key")
    }

    fun openManualInput(initialText: String = "", replace: Boolean = true) {
        if (!configStore.enabled) return
        clearStaleCandidateOverlayForTyping()
        resetFcitxComposing()
        AiManualInputPanel.show(initialText, replace)
    }

    fun closeManualInputPanel(clearText: Boolean = false) {
        resetFcitxComposing()
        if (activeJob?.isActive == true) {
            generationCounter.incrementAndGet()
            activeJob?.cancel()
            activeJob = null
            if (AiCandidateOverlay.isLoading()) {
                AiCandidateOverlay.clear()
            }
            log("MANUAL panel closed and in-flight request cancelled")
        } else {
            log("MANUAL panel closed")
        }
        AiManualInputPanel.hide(clearText = clearText)
    }

    fun captureCurrentInputForManualMode() {
        if (!configStore.enabled) {
            notifyUser("请先开启 AI 模式")
            return
        }
        val captured = extractCurrentInputText()
        if (captured.isBlank()) {
            log("CURRENT_INPUT capture empty")
            notifyUser("当前目标输入框没有可读取的内容")
            return
        }
        clearStaleCandidateOverlayForTyping()
        resetFcitxComposing()
        AiManualInputPanel.setText(captured)
        log("CURRENT_INPUT captured length=${captured.length}")
        notifyUser("已抓取当前输入框文本")
    }

    fun triggerCurrentInputAssistance() {
        if (!configStore.enabled) return
        val extracted = extractCurrentInputText()
        if (extracted.isBlank()) {
            openManualInput(replace = false)
            notifyUser("当前输入框为空，请在此输入题目后点击发送")
            return
        }
        log("CURRENT_INPUT send length=${extracted.length}")
        triggerAssistanceWithText(extracted, source = "INPUT")
    }

    fun triggerManualInputAssistance() {
        if (!configStore.enabled) {
            notifyUser("请先开启 AI 模式")
            return
        }
        resetFcitxComposing()
        val manualText = AiManualInputPanel.currentText().trim()
        if (manualText.isBlank()) {
            log("MANUAL send rejected: empty question")
            notifyUser("请先输入问题")
            return
        }
        log("MANUAL send questionLength=${manualText.length}")
        triggerAssistanceWithText(manualText, source = "MANUAL")
    }

    fun triggerAssistanceWithText(rawText: String, source: String = "MANUAL") {
        val sequence = generationCounter.incrementAndGet()
        activeJob?.cancel()
        activeJob = service.lifecycleScope.launch {
            try {
                resolveAndPublishInCoroutine(rawText = rawText, sequence = sequence, source = source)
            } catch (e: CancellationException) {
                log("$source request cancelled")
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "Data assistance workflow failed ($source)")
                log("$source failure ${e.javaClass.simpleName}: ${e.message}")
                AiCandidateOverlay.clear()
                AiInlinePanel.clear()
                notifyUser("AI 处理失败：${e.message ?: "未知错误"}")
            }
        }
    }

    private suspend fun resolveAndPublishInCoroutine(
        rawText: String,
        sequence: Long,
        source: String
    ) {
        val text = rawText.trim()
        if (text.isBlank() || sequence != generationCounter.get()) return
        cachedRawText = text

        val client = AsyncLlmClient(
            apiKey = configStore.apiKey,
            baseUrl = configStore.baseUrl,
            model = configStore.model,
            logger = { log("$source HTTP $it") }
        )
        val resolver = AiAnswerResolver(
            localLookup = { query ->
                withContext(Dispatchers.IO) { LocalSkillDatabase.findBestAnswer(skillDao, query) }
            },
            cloudRequest = { systemPrompt, userText, useStreaming, onDelta ->
                client.streamOrFetchAnswer(
                    systemPrompt = systemPrompt,
                    userText = userText,
                    useStreaming = useStreaming,
                    onDelta = onDelta
                )
            },
            logger = ::log
        )

        val streamBuffer = StringBuilder()
        var lastStreamUiUpdateMs = 0L
        val resolution = resolver.resolve(
            rawQuestion = text,
            options = AiAnswerResolver.RequestOptions(
                source = source,
                preferLocalSkills = configStore.preferLocalSkills,
                apiKeyConfigured = configStore.apiKey.isNotBlank(),
                configuredPrompt = configStore.systemPrompt,
                useStreaming = configStore.useStreaming
            ),
            onStatus = { status ->
                if (sequence == generationCounter.get()) {
                    AiCandidateOverlay.setLoading(status)
                }
            },
            onStreamDelta = { delta ->
                if (sequence != generationCounter.get()) return@resolve
                streamBuffer.append(delta)
                val now = SystemClock.uptimeMillis()
                if (now - lastStreamUiUpdateMs >= StreamUiThrottleMs) {
                    lastStreamUiUpdateMs = now
                    val partial = streamBuffer.toString().trim()
                    if (partial.isNotBlank()) {
                        cachedFinalResult = partial
                        AiCandidateOverlay.setSuggestion(partial)
                        updateInlinePanel(partial)
                    }
                }
            }
        )

        if (sequence != generationCounter.get()) return
        when (resolution) {
            is AnswerResolution.Resolved -> {
                cachedFinalResult = resolution.text
                log("$source answer accepted answerLength=${resolution.text.length} local=${resolution.fromLocalSkill}")
                publishResult(resolution.text, fromLocalSkill = resolution.fromLocalSkill)
            }
            is AnswerResolution.Failed -> {
                log(resolution.logDetail)
                AiCandidateOverlay.clear()
                AiInlinePanel.clear()
                notifyUser(resolution.userMessage)
            }
        }
    }

    fun injectCandidateOverlayText() {
        val text = AiCandidateOverlay.currentText() ?: cachedFinalResult
        if (text.isBlank()) return
        injectTextToTargetField(text)
    }

    fun injectInlinePanelText() {
        val text = AiInlinePanel.currentText().ifBlank { AiCandidateOverlay.currentText() ?: cachedFinalResult }
        if (text.isBlank()) return
        injectTextToTargetField(text)
    }

    fun copyLatestResultToClipboard() {
        val text = AiInlinePanel.currentText()
            .ifBlank { AiCandidateOverlay.currentText() ?: cachedFinalResult }
        if (text.isBlank()) return
        copyResultToClipboard(text)
        notifyUser("AI 结果已复制到剪贴板")
    }

    private fun injectTextToTargetField(text: String) {
        if (injector.isInjecting()) {
            injector.cancel()
            log("INJECT cancelled previous injection")
        }
        if (AiManualInputPanel.isVisible()) {
            resetFcitxComposing()
            AiManualInputPanel.hide(clearText = false)
        }
        log("INJECT start textLength=${text.length}")
        val job = injector.inject(text) { succeeded ->
            log("INJECT finished succeeded=$succeeded")
            if (succeeded) {
                AiCandidateOverlay.clear()
                AiInlinePanel.clear()
            }
        }
        if (job == null) {
            log("INJECT skipped: currentInputConnection is null")
            notifyUser("当前没有可输入的目标文本框，已保存在剪贴板")
        }
    }

    fun panicReset(forceStopProjection: Boolean = false) {
        val jobToCancel = activeJob
        generationCounter.incrementAndGet()
        activeJob = null
        cachedRawText = ""
        cachedFinalResult = ""
        AiCandidateOverlay.clear()
        AiInlinePanel.clear()
        AiManualInputPanel.hide(clearText = true)
        injector.cancel()
        resetFcitxComposing()
        val shouldStopProjection = forceStopProjection || configStore.stopProjectionOnReset
        if (shouldStopProjection) {
            mediaProjection?.stop()
            mediaProjection = null
            AiMediaProjectionStore.clearSession(service, stopProjection = true)
        } else {
            AiMediaProjectionStore.clearSession(service, stopProjection = false)
        }
        log("RESET completed stopProjection=$shouldStopProjection")
        service.lifecycleScope.launch {
            jobToCancel?.cancelAndJoin()
        }
    }

    private fun clearStaleCandidateOverlayForTyping() {
        if (!AiCandidateOverlay.isLoading()) {
            AiCandidateOverlay.clear()
        }
    }

    private fun extractCurrentInputText(): String {
        val connection = service.currentInputConnection ?: return ""
        val extracted = runCatching {
            connection.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString()
        }.getOrNull()
        if (!extracted.isNullOrBlank()) return extracted.trim()

        val before = runCatching {
            connection.getTextBeforeCursor(4096, 0)?.toString()
        }.getOrNull().orEmpty()
        val after = runCatching {
            connection.getTextAfterCursor(4096, 0)?.toString()
        }.getOrNull().orEmpty()
        return (before + after).trim()
    }

    private fun publishResult(text: String, fromLocalSkill: Boolean) {
        AiCandidateOverlay.setSuggestion(text)
        updateInlinePanel(text)
        copyResultToClipboard(text)
        val sourceHint = if (fromLocalSkill) "本地知识库命中" else "AI 结果已就绪"
        notifyUser("$sourceHint：已放入候选栏第 1 项并复制")
    }

    private fun copyResultToClipboard(text: String) {
        if (text.isBlank()) return
        runCatching {
            service.clipboardManager.setPrimaryClip(
                ClipData.newPlainText("AI 数据辅助", text)
            )
            log("CLIPBOARD write success textLength=${text.length}")
        }.onFailure {
            Timber.w(it, "Failed to copy AI result to clipboard")
            log("CLIPBOARD write failed ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun updateInlinePanel(text: String) {
        if (AiInlinePanel.shouldShow(text)) {
            AiInlinePanel.setText(text)
        } else {
            AiInlinePanel.clear()
        }
    }

    private fun resetFcitxComposing() {
        runCatching {
            service.postFcitxJob { reset() }
        }
    }

    private fun notifyUser(message: String) {
        runCatching {
            Toast.makeText(service, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun log(message: String) {
        AiDebugLog.append(service, message)
    }

    private fun dispose() {
        generationCounter.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        injector.cancel()
        AiCandidateOverlay.clear()
        AiInlinePanel.clear()
        AiManualInputPanel.hide(clearText = true)
        ocrPipeline.close()
        AiMediaProjectionStore.clearSession(service, stopProjection = true)
    }

    companion object {
        private const val StreamUiThrottleMs = 80L

        @Volatile
        private var instance: DataAssistanceCoordinator? = null

        internal fun buildEffectiveSystemPrompt(
            configuredPrompt: String,
            userText: String,
            source: String
        ): String = AiAnswerResolver.buildEffectiveSystemPrompt(configuredPrompt, userText, source)

        internal fun isEchoOfQuestion(question: String, answer: String?): Boolean =
            AiAnswerResolver.isEchoOfQuestion(question, answer)

        fun getInstance(service: FcitxInputMethodService): DataAssistanceCoordinator {
            return instance?.takeIf { it.service === service } ?: synchronized(this) {
                instance?.takeIf { it.service === service } ?: DataAssistanceCoordinator(service).also {
                    instance = it
                }
            }
        }

        fun release(service: FcitxInputMethodService) {
            synchronized(this) {
                if (instance?.service === service) {
                    instance?.dispose()
                    instance = null
                }
            }
        }
    }
}
