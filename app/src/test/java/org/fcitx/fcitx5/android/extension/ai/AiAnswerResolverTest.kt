/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiAnswerResolverTest {

    @Test
    fun localSkillHitShortCircuitsCloudCall() = runBlocking {
        var cloudCalls = 0
        val resolver = AiAnswerResolver(
            localLookup = { SkillEntity(id = 7, keyword = "VPN619", answer = "检查证书并切 UDP 443") },
            cloudRequest = { _, _, _, _ ->
                cloudCalls++
                LlmResult.Success("should not be called")
            }
        )

        val result = resolver.resolve(
            rawQuestion = "登录失败 VPN619",
            options = AiAnswerResolver.RequestOptions(
                source = "OCR",
                preferLocalSkills = true,
                apiKeyConfigured = true,
                configuredPrompt = "",
                useStreaming = true
            )
        )

        assertTrue(result is AnswerResolution.Resolved)
        val resolved = result as AnswerResolution.Resolved
        assertTrue(resolved.fromLocalSkill)
        assertEquals("检查证书并切 UDP 443", resolved.text)
        assertEquals(0, cloudCalls)
    }

    @Test
    fun echoResponseTriggersSingleStrictRetryAndAcceptsRealAnswer() = runBlocking {
        var calls = 0
        val resolver = AiAnswerResolver(
            localLookup = { null },
            cloudRequest = { _, _, _, _ ->
                calls++
                if (calls == 1) {
                    LlmResult.Success("12乘以13等于多少？")
                } else {
                    LlmResult.Success("156")
                }
            }
        )

        val result = resolver.resolve(
            rawQuestion = "12乘以13等于多少？",
            options = AiAnswerResolver.RequestOptions(
                source = "MANUAL",
                preferLocalSkills = true,
                apiKeyConfigured = true,
                configuredPrompt = AsyncLlmClient.DefaultSystemPrompt,
                useStreaming = true
            )
        )

        assertEquals(2, calls)
        assertTrue(result is AnswerResolution.Resolved)
        val resolved = result as AnswerResolution.Resolved
        assertFalse(resolved.fromLocalSkill)
        assertEquals("156", resolved.text)
    }

    @Test
    fun doubleEchoIsRejectedAsFailure() = runBlocking {
        var calls = 0
        val resolver = AiAnswerResolver(
            localLookup = { null },
            cloudRequest = { _, _, _, _ ->
                calls++
                LlmResult.Success("天空为什么是蓝色的？")
            }
        )

        val result = resolver.resolve(
            rawQuestion = "天空为什么是蓝色的",
            options = AiAnswerResolver.RequestOptions(
                source = "MANUAL",
                preferLocalSkills = false,
                apiKeyConfigured = true,
                configuredPrompt = "",
                useStreaming = true
            )
        )

        assertEquals(2, calls)
        assertTrue(result is AnswerResolution.Failed)
    }

    @Test
    fun missingApiKeyReturnsClearFailureWhenLocalMisses() = runBlocking {
        val resolver = AiAnswerResolver(
            localLookup = { null },
            cloudRequest = { _, _, _, _ -> LlmResult.Success("unexpected") }
        )

        val result = resolver.resolve(
            rawQuestion = "未知问题",
            options = AiAnswerResolver.RequestOptions(
                source = "OCR",
                preferLocalSkills = true,
                apiKeyConfigured = false,
                configuredPrompt = "",
                useStreaming = true
            )
        )

        assertTrue(result is AnswerResolution.Failed)
        assertTrue((result as AnswerResolution.Failed).userMessage.contains("API Key"))
    }
}
