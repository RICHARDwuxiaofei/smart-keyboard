/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import java.util.concurrent.CopyOnWriteArraySet

object AiManualInputPanel {
    private val lock = Any()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val builder = StringBuilder()

    @Volatile
    private var visible = false

    @Volatile
    private var composingText = ""

    fun show(initialText: String = "", replace: Boolean = true) {
        synchronized(lock) {
            if (replace) {
                builder.clear()
                builder.append(initialText)
            }
            composingText = ""
            visible = true
        }
        notifyChanged()
    }

    fun hide(clearText: Boolean = false) {
        synchronized(lock) {
            visible = false
            composingText = ""
            if (clearText) builder.clear()
        }
        notifyChanged()
    }

    fun isVisible(): Boolean = visible

    fun currentText(): String = synchronized(lock) { builder.toString() }

    fun currentComposingText(): String = composingText

    fun setComposing(text: String) {
        if (composingText == text) return
        composingText = text
        notifyChanged()
    }

    fun setText(text: String) {
        synchronized(lock) {
            builder.clear()
            builder.append(text)
            composingText = ""
            visible = true
        }
        notifyChanged()
    }

    fun updateTextFromEditor(text: String) {
        val changed = synchronized(lock) {
            if (builder.toString() == text) {
                false
            } else {
                builder.clear()
                builder.append(text)
                true
            }
        }
        if (changed) notifyChanged()
    }

    fun append(text: String) {
        if (text.isEmpty()) return
        synchronized(lock) {
            composingText = ""
            builder.append(text)
            visible = true
        }
        notifyChanged()
    }

    fun backspace(count: Int = 1) {
        if (count <= 0) return
        val changed = synchronized(lock) {
            var removed = false
            repeat(count) {
                if (builder.isNotEmpty()) {
                    val lastCodePoint = Character.codePointBefore(builder, builder.length)
                    builder.delete(builder.length - Character.charCount(lastCodePoint), builder.length)
                    removed = true
                }
            }
            removed
        }
        if (changed) notifyChanged()
    }

    fun clear() {
        val changed = synchronized(lock) {
            if (builder.isEmpty() && !visible && composingText.isEmpty()) {
                false
            } else {
                builder.clear()
                composingText = ""
                visible = false
                true
            }
        }
        if (changed) notifyChanged()
    }

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun notifyChanged() {
        listeners.forEach { it.invoke() }
    }
}
