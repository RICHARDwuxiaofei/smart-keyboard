/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.updateLayoutParams
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import splitties.dimensions.dp
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent

/**
 * Encapsulates the keyboard-embedded AI UI panels (manual input bar and multi-line preview panel)
 * so InputView stays minimal and decoupled from AI extension internals.
 */
class AiKeyboardPanels(
    private val context: Context,
    private val service: FcitxInputMethodService,
    private val theme: Theme,
    private val onHeightChanged: () -> Unit
) {
    private var isSyncingManualEditor = false

    private val inlineTextView = TextView(context).apply {
        textSize = 13f
        includeFontPadding = false
        setLineSpacing(0f, 1.1f)
        setPadding(context.dp(10), context.dp(6), context.dp(6), context.dp(6))
        setTextColor(theme.keyTextColor)
    }

    private val inlineScrollView = ScrollView(context).apply {
        isFillViewport = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(inlineTextView, ViewGroup.LayoutParams(matchParent, wrapContent))
    }

    val inlinePanelView: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        visibility = View.GONE
        setBackgroundColor(theme.barColor)
        addView(inlineScrollView, LinearLayout.LayoutParams(0, matchParent, 1f))
        addView(createCompactButton("上屏") {
            DataAssistanceCoordinator.getInstance(service).injectInlinePanelText()
        }, LinearLayout.LayoutParams(context.dp(50), matchParent))
        addView(createCompactButton("复制") {
            DataAssistanceCoordinator.getInstance(service).copyLatestResultToClipboard()
        }, LinearLayout.LayoutParams(context.dp(50), matchParent))
        addView(createCompactButton("×") {
            AiInlinePanel.clear()
        }, LinearLayout.LayoutParams(context.dp(38), matchParent))
    }

    private val manualInputEdit = EditText(context).apply {
        textSize = 14f
        minLines = 1
        maxLines = 2
        isSingleLine = false
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        showSoftInputOnFocus = false
        setTextColor(theme.keyTextColor)
        setHintTextColor(theme.altKeyTextColor)
        setPadding(context.dp(10), context.dp(4), context.dp(8), context.dp(4))
        hint = "输入题目（支持拼音），回车或点发送"
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!isSyncingManualEditor) {
                    AiManualInputPanel.updateTextFromEditor(s?.toString().orEmpty())
                }
            }

            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    val manualInputPanelView: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        visibility = View.GONE
        setBackgroundColor(theme.barColor)
        addView(manualInputEdit, LinearLayout.LayoutParams(0, matchParent, 1f))
        addView(createCompactButton("抓取") {
            DataAssistanceCoordinator.getInstance(service).captureCurrentInputForManualMode()
        }, LinearLayout.LayoutParams(context.dp(52), matchParent))
        addView(createCompactButton("发送") {
            DataAssistanceCoordinator.getInstance(service).triggerManualInputAssistance()
        }, LinearLayout.LayoutParams(context.dp(54), matchParent))
        addView(createCompactButton("关闭") {
            DataAssistanceCoordinator.getInstance(service).closeManualInputPanel(clearText = false)
        }, LinearLayout.LayoutParams(context.dp(52), matchParent))
    }

    private val inlinePanelListener: () -> Unit = {
        inlinePanelView.post {
            applyInlinePanelLayout()
            onHeightChanged()
        }
        Unit
    }

    private val manualPanelListener: () -> Unit = {
        manualInputPanelView.post {
            applyManualInputPanelLayout()
            onHeightChanged()
        }
        Unit
    }

    fun attach() {
        syncLayoutOnly()
        AiInlinePanel.addListener(inlinePanelListener)
        AiManualInputPanel.addListener(manualPanelListener)
    }

    fun detach() {
        AiInlinePanel.removeListener(inlinePanelListener)
        AiManualInputPanel.removeListener(manualPanelListener)
    }

    fun syncLayoutOnly() {
        applyInlinePanelLayout()
        applyManualInputPanelLayout()
    }

    fun setSidePadding(sidePaddingPx: Int) {
        inlinePanelView.setPadding(sidePaddingPx, 0, sidePaddingPx, 0)
        manualInputPanelView.setPadding(sidePaddingPx, 0, sidePaddingPx, 0)
    }

    fun totalReservedHeightPx(): Int = inlinePanelHeightPx() + manualInputPanelHeightPx()

    private fun inlinePanelHeightPx(): Int = if (AiInlinePanel.shouldShow()) context.dp(58) else 0

    private fun manualInputPanelHeightPx(): Int = if (AiManualInputPanel.isVisible()) context.dp(50) else 0

    private fun applyInlinePanelLayout() {
        val text = AiInlinePanel.currentText()
        val visible = AiInlinePanel.shouldShow(text)
        inlineTextView.text = text
        inlineTextView.setTextColor(theme.keyTextColor)
        inlinePanelView.visibility = if (visible) View.VISIBLE else View.GONE
        inlinePanelView.updateLayoutParams {
            height = if (visible) inlinePanelHeightPx() else 0
        }
        inlinePanelView.requestLayout()
    }

    private fun applyManualInputPanelLayout() {
        val visible = AiManualInputPanel.isVisible()
        val committed = AiManualInputPanel.currentText()
        val composing = AiManualInputPanel.currentComposingText()
        val displayed = if (composing.isNotEmpty()) "$committed$composing" else committed
        manualInputPanelView.visibility = if (visible) View.VISIBLE else View.GONE
        if (manualInputEdit.text.toString() != displayed) {
            isSyncingManualEditor = true
            try {
                manualInputEdit.setText(displayed)
                manualInputEdit.setSelection(manualInputEdit.text.length)
            } finally {
                isSyncingManualEditor = false
            }
        }
        manualInputPanelView.updateLayoutParams {
            height = if (visible) manualInputPanelHeightPx() else 0
        }
        manualInputPanelView.requestLayout()
    }

    private fun createCompactButton(label: String, onClick: () -> Unit): Button {
        return Button(context).apply {
            text = label
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            setPadding(context.dp(4), 0, context.dp(4), 0)
            setTextColor(theme.keyTextColor)
            setOnClickListener { onClick() }
        }
    }
}
