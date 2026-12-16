/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import org.fcitx.fcitx5.android.core.CandidateWord
import java.util.concurrent.CopyOnWriteArraySet

object AiCandidateOverlay {
    data class OverlayState(
        val displayText: String,
        val injectableText: String?,
        val isLoading: Boolean
    )

    @Volatile
    private var state: OverlayState? = null

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun setLoading(statusText: String = "⏳ AI 处理中...") {
        val text = statusText.trim().ifBlank { "⏳ AI 处理中..." }
        val next = OverlayState(displayText = text, injectableText = null, isLoading = true)
        if (state == next) return
        state = next
        notifyChanged()
    }

    fun setSuggestion(text: String) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) {
            clear()
            return
        }
        val preview = formatCandidatePreview(trimmed)
        val next = OverlayState(displayText = preview, injectableText = trimmed, isLoading = false)
        if (state == next) return
        state = next
        notifyChanged()
    }

    fun clear() {
        if (state == null) return
        state = null
        notifyChanged()
    }

    fun currentState(): OverlayState? = state

    fun currentText(): String? = state?.injectableText

    fun currentDisplayText(): String? = state?.displayText

    fun isLoading(): Boolean = state?.isLoading == true

    fun hasOverlay(): Boolean = state != null

    fun hasSuggestion(): Boolean = state?.injectableText != null

    fun applyTo(candidates: Array<CandidateWord>): Array<CandidateWord> {
        val current = state ?: return candidates
        return arrayOf(CandidateWord("", current.displayText, "", false)) + candidates
    }

    fun mapDisplayedIndexToFcitxIndex(displayedIndex: Int): Int? {
        return when {
            state == null -> displayedIndex
            displayedIndex == 0 -> null
            displayedIndex > 0 -> displayedIndex - 1
            else -> null
        }
    }

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    internal fun formatCandidatePreview(text: String, maxChars: Int = 60): String {
        val singleLine = text.replace(Regex("\\s+"), " ").trim()
        return if (singleLine.length <= maxChars) {
            singleLine
        } else {
            singleLine.take(maxChars - 1) + "…"
        }
    }

    private fun notifyChanged() {
        listeners.forEach { it.invoke() }
    }
}
