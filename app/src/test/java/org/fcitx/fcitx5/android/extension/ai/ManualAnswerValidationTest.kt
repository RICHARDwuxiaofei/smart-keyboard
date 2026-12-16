/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualAnswerValidationTest {
    @Test
    fun sameQuestionWithPunctuationIsRejectedAsEcho() {
        assertTrue(
            DataAssistanceCoordinator.isEchoOfQuestion(
                question = "天空为什么是蓝色的？",
                answer = "天空为什么是蓝色的。"
            )
        )
    }

    @Test
    fun actualAnswerIsAccepted() {
        assertFalse(
            DataAssistanceCoordinator.isEchoOfQuestion(
                question = "一加一等于几？",
                answer = "二。"
            )
        )
    }
}
