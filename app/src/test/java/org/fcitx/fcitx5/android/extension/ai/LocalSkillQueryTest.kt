/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSkillQueryTest {
    @Test
    fun ftsQuerySeparatesChinesePunctuation() {
        val query = LocalSkillDatabase.ftsQuery("忘记密码，如何重置？")

        assertTrue(query.contains("\"忘记密码\""))
        assertTrue(query.contains("\"如何重置\""))
    }

    @Test
    fun ftsQueryLimitsTerms() {
        val query = LocalSkillDatabase.ftsQuery("aa bb cc dd ee ff gg hh ii jj")

        assertEquals(8, query.split(" OR ").size)
    }
}
