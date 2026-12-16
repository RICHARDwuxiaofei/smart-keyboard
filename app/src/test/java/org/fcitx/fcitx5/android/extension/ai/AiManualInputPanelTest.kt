/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AiManualInputPanelTest {
    @After
    fun tearDown() {
        AiManualInputPanel.clear()
    }

    @Test
    fun editorTextIsUsedAsRequestText() {
        AiManualInputPanel.show("旧内容")

        AiManualInputPanel.updateTextFromEditor("编辑后的问题")

        assertEquals("编辑后的问题", AiManualInputPanel.currentText())
    }

    @Test
    fun backspaceRemovesWholeUnicodeCodePoint() {
        AiManualInputPanel.show("问题😀")

        AiManualInputPanel.backspace()

        assertEquals("问题", AiManualInputPanel.currentText())
    }

    @Test
    fun panicStyleClearHidesAndClearsPanel() {
        AiManualInputPanel.show("敏感内容")

        AiManualInputPanel.hide(clearText = true)

        assertFalse(AiManualInputPanel.isVisible())
        assertEquals("", AiManualInputPanel.currentText())
    }
}
