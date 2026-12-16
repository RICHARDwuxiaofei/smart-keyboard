/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AiDebugLogActivity : Activity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var logText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "AI 运行日志"
        setContentView(createContentView())
    }

    override fun onResume() {
        super.onResume()
        refreshLog()
    }

    override fun onDestroy() {
        activityScope.cancel()
        super.onDestroy()
    }

    private fun createContentView(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))

            addView(TextView(this@AiDebugLogActivity).apply {
                text = "日志不会记录 API Key，也不会记录问题和答案正文。复现问题后点击刷新。"
                textSize = 13f
                setPadding(0, 0, 0, dp(8))
            })

            addView(LinearLayout(this@AiDebugLogActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(actionButton("刷新") { refreshLog() }, weightedButtonParams())
                addView(actionButton("复制日志") { copyLog() }, weightedButtonParams())
                addView(actionButton("清空") { clearLog() }, weightedButtonParams())
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            logText = TextView(this@AiDebugLogActivity).apply {
                typeface = Typeface.MONOSPACE
                textSize = 11f
                setTextIsSelectable(true)
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            addView(ScrollView(this@AiDebugLogActivity).apply {
                addView(logText, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    private fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    private fun weightedButtonParams() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun refreshLog() {
        activityScope.launch {
            val content = withContext(Dispatchers.IO) { AiDebugLog.read(this@AiDebugLogActivity) }
            logText.text = content.ifBlank { "暂无日志" }
        }
    }

    private fun copyLog() {
        val content = logText.text?.toString().orEmpty()
        if (content.isBlank() || content == "暂无日志") return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AI 运行日志", content))
        Toast.makeText(this, "日志已复制", Toast.LENGTH_SHORT).show()
    }

    private fun clearLog() {
        activityScope.launch {
            withContext(Dispatchers.IO) { AiDebugLog.clear(this@AiDebugLogActivity) }
            logText.text = "暂无日志"
            Toast.makeText(this@AiDebugLogActivity, "日志已清空", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
