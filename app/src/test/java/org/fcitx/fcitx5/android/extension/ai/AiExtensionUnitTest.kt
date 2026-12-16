/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import org.fcitx.fcitx5.android.core.CandidateWord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiExtensionUnitTest {

    @After
    fun tearDown() {
        AiCandidateOverlay.clear()
        AiInlinePanel.clear()
        AiManualInputPanel.clear()
    }

    @Test
    fun localSkillMatcherHandlesChineseOcrNoise() {
        val skills = listOf(
            SkillEntity(id = 1, keyword = "重置密码", answer = "拨打分机 8801 申请密码重置"),
            SkillEntity(id = 2, keyword = "报销审批流程", answer = "OA -> 财务 -> 费用报销 -> 部门经理审批"),
            SkillEntity(id = 3, keyword = "VPN错误619", answer = "请检查内网证书是否过期并切换 UDP 端口 443")
        )

        val ocrScreen = "企业内网运维控制台\n状态：在线\n提示：用户登录失败，遇到 VPN 错误 619 请处理\n确定 取消"
        val hit = LocalSkillMatcher.selectBestHit(ocrScreen, skills)
        assertNotNull(hit)
        assertEquals(3, hit!!.id)

        val fuzzyQuery = "忘记了密码怎么重置密码啊"
        val hit2 = LocalSkillMatcher.selectBestHit(fuzzyQuery, skills)
        assertNotNull(hit2)
        assertEquals(1, hit2!!.id)

        val unrelated = "今天中午食堂有什么菜"
        assertNull(LocalSkillMatcher.selectBestHit(unrelated, skills))
    }

    @Test
    fun localSkillMatcherIgnoresSingleCharPartialHit() {
        val skills = listOf(SkillEntity(id = 1, keyword = "A", answer = "Alpha"))
        assertNull(LocalSkillMatcher.selectBestHit("ABCDE", skills))
        assertEquals(1, LocalSkillMatcher.selectBestHit("a", skills)?.id)
    }

    @Test
    fun skillImportManagerParsesJsonAndPlainTextFormats() {
        val jsonArray = """
            [
              {"keyword": "工单号规则", "answer": "WO-YYYYMMDD-001"},
              {"question": "打印机IP", "content": "10.0.12.88"}
            ]
        """.trimIndent()
        val parsedJson = SkillImportManager.parseJson(jsonArray)
        assertEquals(2, parsedJson.size)
        assertEquals("WO-YYYYMMDD-001", parsedJson[0].answer)
        assertEquals("10.0.12.88", parsedJson[1].answer)

        val wrappedJson = """{"skills":[{"key":"报修电话","value":"400-800-9999"}]}"""
        val parsedWrapped = SkillImportManager.parseJson(wrappedJson)
        assertEquals(1, parsedWrapped.size)
        assertEquals("报修电话", parsedWrapped[0].keyword)

        val txt = """
            # comment line
            网关地址=>192.168.10.1
            机房门禁|刷工牌+动态码
            值班热线：010-66668888
            SSH端口	2222
        """.trimIndent()
        val parsedTxt = SkillImportManager.parsePlainText(txt)
        assertEquals(4, parsedTxt.size)
        assertEquals("192.168.10.1", parsedTxt[0].answer)
        assertEquals("刷工牌+动态码", parsedTxt[1].answer)
        assertEquals("010-66668888", parsedTxt[2].answer)
        assertEquals("2222", parsedTxt[3].answer)
    }

    @Test
    fun llmClientResolvesFormatsAndEndpointsCleanly() {
        assertEquals(
            AsyncLlmClient.ApiFormat.Anthropic,
            AsyncLlmClient.resolveApiFormat("https://api.deepseek.com/anthropic")
        )
        assertEquals(
            "https://api.deepseek.com/anthropic/v1/messages",
            AsyncLlmClient.resolveEndpointUrl("https://api.deepseek.com/anthropic")
        )
        assertEquals(
            "https://api.deepseek.com/anthropic/v1/messages",
            AsyncLlmClient.resolveEndpointUrl("https://api.deepseek.com/anthropic/v1")
        )
        assertEquals(
            "https://api.deepseek.com/anthropic/v1/messages",
            AsyncLlmClient.resolveEndpointUrl("https://api.deepseek.com/anthropic/v1/messages")
        )

        assertEquals(
            AsyncLlmClient.ApiFormat.OpenAi,
            AsyncLlmClient.resolveApiFormat("https://api.deepseek.com")
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AsyncLlmClient.resolveEndpointUrl("https://api.deepseek.com")
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AsyncLlmClient.resolveEndpointUrl("https://api.deepseek.com/v1")
        )
        assertEquals(
            "https://proxy.internal/openai/chat/completions",
            AsyncLlmClient.resolveEndpointUrl("https://proxy.internal/openai/chat/completions")
        )
    }

    @Test
    fun llmClientParsesOpenAiAnthropicAndStreamingPayloads() {
        val openAiBody = """{"choices":[{"message":{"role":"assistant","content":"42"}}]}"""
        assertEquals("42", AsyncLlmClient.parseCompleteMessage(openAiBody, AsyncLlmClient.ApiFormat.OpenAi))

        val anthropicBody = """
            {"content":[{"type":"thinking","thinking":"hmm"},{"type":"text","text":"最终答案"}]}
        """.trimIndent()
        assertEquals("最终答案", AsyncLlmClient.parseCompleteMessage(anthropicBody, AsyncLlmClient.ApiFormat.Anthropic))

        val openAiDelta = """{"choices":[{"delta":{"content":"你好"}}]}"""
        assertEquals("你好", AsyncLlmClient.parseStreamingDelta(openAiDelta, AsyncLlmClient.ApiFormat.OpenAi))

        val anthropicDelta = """{"type":"content_block_delta","delta":{"type":"text_delta","text":"世界"}}"""
        assertEquals("世界", AsyncLlmClient.parseStreamingDelta(anthropicDelta, AsyncLlmClient.ApiFormat.Anthropic))

        val errorBody = """{"error":{"type":"authentication_error","message":"Invalid API Key"}}"""
        assertEquals("Invalid API Key", AsyncLlmClient.extractErrorMessage(errorBody))
    }

    @Test
    fun candidateOverlayLoadingAndSuggestionMappingWorkProperly() {
        val base = arrayOf(CandidateWord("", "你好", "", false))

        AiCandidateOverlay.setLoading("⏳ 本地 OCR 识别中...")
        assertTrue(AiCandidateOverlay.hasOverlay())
        assertTrue(AiCandidateOverlay.isLoading())
        assertFalse(AiCandidateOverlay.hasSuggestion())
        assertNull(AiCandidateOverlay.currentText())
        assertNull(AiCandidateOverlay.mapDisplayedIndexToFcitxIndex(0))
        assertEquals(0, AiCandidateOverlay.mapDisplayedIndexToFcitxIndex(1))

        val loadingApplied = AiCandidateOverlay.applyTo(base)
        assertEquals(2, loadingApplied.size)
        assertEquals("⏳ 本地 OCR 识别中...", loadingApplied[0].text)
        assertEquals("你好", loadingApplied[1].text)

        AiCandidateOverlay.setSuggestion("第一行\n第二行")
        assertTrue(AiCandidateOverlay.hasSuggestion())
        assertFalse(AiCandidateOverlay.isLoading())
        assertEquals("第一行\n第二行", AiCandidateOverlay.currentText())
        val suggestionApplied = AiCandidateOverlay.applyTo(base)
        assertEquals("第一行 第二行", suggestionApplied[0].text)
        assertEquals("", suggestionApplied[0].comment)

        AiCandidateOverlay.clear()
        assertFalse(AiCandidateOverlay.hasOverlay())
        assertEquals(0, AiCandidateOverlay.mapDisplayedIndexToFcitxIndex(0))
    }

    @Test
    fun smoothTextInjectorPreservesUnicodeSurrogatePairs() {
        val units = SmoothTextInjector.splitCodePoints("答案🚀A𠀀")
        assertEquals(listOf("答", "案", "🚀", "A", "𠀀"), units)
    }

    @Test
    fun ocrPipelineCropsKeyboardRegionSafely() {
        assertEquals(620, ScreenCaptureOcrPipeline.computeCropHeight(fullHeight = 1080, excludeBottomFromY = 620))
        // Too small remaining area falls back to full screen.
        assertEquals(1080, ScreenCaptureOcrPipeline.computeCropHeight(fullHeight = 1080, excludeBottomFromY = 100))
        assertEquals(1080, ScreenCaptureOcrPipeline.computeCropHeight(fullHeight = 1080, excludeBottomFromY = null))
    }

    @Test
    fun coordinatorBuildsEffectiveSystemPrompt() {
        val manualPrompt = DataAssistanceCoordinator.buildEffectiveSystemPrompt(
            configuredPrompt = AsyncLlmClient.LegacyOcrSystemPrompt,
            userText = "1+1=?",
            source = "MANUAL"
        )
        assertEquals(AsyncLlmClient.DefaultSystemPrompt, manualPrompt)

        val ocrPrompt = DataAssistanceCoordinator.buildEffectiveSystemPrompt(
            configuredPrompt = "Extract field from [OCR_RESULT]",
            userText = "订单号 20260713",
            source = "OCR"
        )
        assertEquals("Extract field from 订单号 20260713", ocrPrompt)
    }
}
