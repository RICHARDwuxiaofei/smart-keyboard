/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AiDebugLog {
    private const val FileName = "ai_manual_debug.log"
    private const val MaxFileBytes = 512 * 1024L
    private val lock = Any()
    private val timestamp = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    fun append(context: Context, message: String) {
        val safeMessage = message
            .replace(Regex("(?i)(api[-_ ]?key\\s*[=:]\\s*)\\S+"), "${'$'}1<redacted>")
            .replace('\r', ' ')
            .replace('\n', ' ')
            .take(4000)
        val formattedTime = timestamp.get()?.format(Date())
            ?: SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "$formattedTime [${Thread.currentThread().name}] $safeMessage\n"
        synchronized(lock) {
            runCatching {
                val file = logFile(context)
                if (file.length() >= MaxFileBytes) {
                    file.writeText("--- log rotated ---\n", Charsets.UTF_8)
                }
                file.appendText(line, Charsets.UTF_8)
            }
        }
    }

    fun read(context: Context): String = synchronized(lock) {
        runCatching {
            logFile(context).takeIf(File::exists)?.readText(Charsets.UTF_8).orEmpty()
        }.getOrElse { "读取日志失败：${it.message}" }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            runCatching { logFile(context).delete() }
        }
    }

    private fun logFile(context: Context): File = File(context.filesDir, FileName)
}
