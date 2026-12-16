/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

sealed class AnswerResolution {
    data class Resolved(
        val text: String,
        val fromLocalSkill: Boolean,
        val requestId: String = ""
    ) : AnswerResolution()

    data class Failed(
        val userMessage: String,
        val logDetail: String
    ) : AnswerResolution()
}

/**
 * Pure, testable orchestration for resolving an OCR or manual question:
 * 1. Local enterprise Skill lookup (if enabled).
 * 2. Cloud LLM request (streaming with automatic non-streaming fallback).
 * 3. Automatic single retry if the LLM echoes the original question verbatim.
 */
class AiAnswerResolver(
    private val localLookup: suspend (String) -> SkillEntity?,
    private val cloudRequest: suspend (
        systemPrompt: String,
        userText: String,
        useStreaming: Boolean,
        onDelta: (String) -> Unit
    ) -> LlmResult,
    private val logger: (String) -> Unit = {}
) {
    data class RequestOptions(
        val source: String,
        val preferLocalSkills: Boolean,
        val apiKeyConfigured: Boolean,
        val configuredPrompt: String,
        val useStreaming: Boolean
    )

    suspend fun resolve(
        rawQuestion: String,
        options: RequestOptions,
        onStatus: (String) -> Unit = {},
        onStreamDelta: (String) -> Unit = {}
    ): AnswerResolution {
        val question = rawQuestion.trim()
        if (question.isBlank()) {
            return AnswerResolution.Failed("输入内容为空", "${options.source} rejected: blank question")
        }

        if (options.preferLocalSkills) {
            onStatus("⏳ 检索本地知识库...")
            val localHit = runCatching { localLookup(question) }
                .onFailure { logger("${options.source} LOCAL_SKILL lookup error: ${it.message}") }
                .getOrNull()
            if (localHit != null && localHit.answer.isNotBlank()) {
                val answer = localHit.answer.trim()
                logger("${options.source} LOCAL_SKILL hit id=${localHit.id} answerLength=${answer.length}")
                return AnswerResolution.Resolved(answer, fromLocalSkill = true)
            }
            logger("${options.source} LOCAL_SKILL miss; falling back to cloud LLM")
        }

        if (!options.apiKeyConfigured) {
            return AnswerResolution.Failed(
                userMessage = "本地未命中且未填写 API Key，请先在 AI 设置中配置",
                logDetail = "${options.source} blocked: API key is blank"
            )
        }

        onStatus("⏳ AI 思考中...")
        val systemPrompt = buildEffectiveSystemPrompt(options.configuredPrompt, question, options.source)
        val firstResult = cloudRequest(systemPrompt, question, options.useStreaming, onStreamDelta)
        if (firstResult !is LlmResult.Success) {
            val failure = firstResult as LlmResult.Failure
            return AnswerResolution.Failed(
                userMessage = "AI 请求失败：${failure.userSummary()}",
                logDetail = "${options.source} failed code=${failure.httpCode} msg=${failure.message}"
            )
        }

        val firstAnswer = firstResult.text.trim()
        val echoed = isEchoOfQuestion(question, firstAnswer)
        logger("${options.source} first response length=${firstAnswer.length} echo=$echoed")
        if (!echoed) {
            return AnswerResolution.Resolved(
                text = firstAnswer,
                fromLocalSkill = false,
                requestId = firstResult.requestId
            )
        }

        logger("${options.source} echo detected; retrying once")
        onStatus("⏳ 检测到复读原题，重试中...")
        val strictPrompt = AsyncLlmClient.DefaultSystemPrompt +
            " The previous response incorrectly repeated the question. Provide the actual answer now."
        val retryResult = cloudRequest(strictPrompt, question, false) {}
        return when (retryResult) {
            is LlmResult.Success -> {
                val retryAnswer = retryResult.text.trim()
                val retryEcho = isEchoOfQuestion(question, retryAnswer)
                logger("${options.source} retry response length=${retryAnswer.length} echo=$retryEcho")
                if (retryEcho || retryAnswer.isBlank()) {
                    AnswerResolution.Failed(
                        userMessage = "AI 两次原样返回了题目，已拒绝写入结果",
                        logDetail = "${options.source} retry still echoed or blank"
                    )
                } else {
                    AnswerResolution.Resolved(
                        text = retryAnswer,
                        fromLocalSkill = false,
                        requestId = retryResult.requestId
                    )
                }
            }
            is LlmResult.Failure -> AnswerResolution.Failed(
                userMessage = "AI 重试失败：${retryResult.userSummary()}",
                logDetail = "${options.source} retry failed code=${retryResult.httpCode} msg=${retryResult.message}"
            )
        }
    }

    companion object {
        fun buildEffectiveSystemPrompt(
            configuredPrompt: String,
            userText: String,
            source: String
        ): String {
            val trimmed = configuredPrompt.trim()
            if (trimmed.isBlank()) {
                return if (source == "OCR") {
                    AsyncLlmClient.DefaultSystemPrompt +
                        " The user input is extracted from screen OCR and may contain UI chrome. Identify the core question or field to fill and output only the final plain-text answer."
                } else {
                    AsyncLlmClient.DefaultSystemPrompt
                }
            }
            return if (trimmed.contains("[OCR_RESULT]", ignoreCase = true)) {
                if (source == "OCR") {
                    trimmed.replace("[OCR_RESULT]", userText, ignoreCase = true)
                } else {
                    AsyncLlmClient.DefaultSystemPrompt
                }
            } else if (source == "OCR") {
                "$trimmed The input comes from offline screen OCR; ignore irrelevant UI labels and return only the final plain-text answer."
            } else {
                trimmed
            }
        }

        fun isEchoOfQuestion(question: String, answer: String?): Boolean {
            if (answer.isNullOrBlank()) return false
            fun normalize(value: String) = value
                .trim()
                .trim('"', '\'', '“', '”', '‘', '’')
                .replace(Regex("\\s+"), "")
                .trimEnd('?', '？', '.', '。', '!', '！')
                .lowercase()
            return normalize(question) == normalize(answer)
        }
    }
}
