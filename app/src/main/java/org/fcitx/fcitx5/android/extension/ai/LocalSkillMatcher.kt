/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

/**
 * Pure Kotlin matcher for local enterprise knowledge skills.
 * Handles both full-screen noisy OCR text and concise manual queries in Chinese and English.
 */
object LocalSkillMatcher {
    private val TokenSeparators =
        Regex("\\s+|[\\uFF0C\\u3002\\uFF01\\uFF1F\\u3001\\uFF1B\\uFF1A,.!?;:\\[\\]\\uFF08\\uFF09(){}<>\"'`~@#$%^&*+=|\\\\/-]+")

    private val StripNonContentRegex =
        Regex("[\\s\\uFF0C\\u3002\\uFF01\\uFF1F\\u3001\\uFF1B\\uFF1A,.!?;:\\[\\]\\uFF08\\uFF09(){}<>\"'`~@#$%^&*+=|\\\\/-]+")

    data class MatchResult(
        val skill: SkillEntity,
        val score: Int
    )

    fun selectBestHit(rawText: String, candidates: List<SkillEntity>): SkillEntity? {
        return rankMatches(rawText, candidates).firstOrNull()?.skill
    }

    fun rankMatches(rawText: String, candidates: List<SkillEntity>): List<MatchResult> {
        val normRaw = normalizeCompact(rawText)
        if (normRaw.isBlank() || candidates.isEmpty()) return emptyList()

        val rawTokens = tokenize(rawText)
        val rawBigrams = bigrams(normRaw)

        return candidates
            .mapNotNull { entity ->
                val score = scoreCandidate(normRaw, rawTokens, rawBigrams, entity.keyword)
                if (score > 0) MatchResult(entity, score) else null
            }
            .sortedWith(
                compareByDescending<MatchResult> { it.score }
                    .thenByDescending { it.skill.keyword.length }
                    .thenBy { it.skill.id }
            )
    }

    private fun scoreCandidate(
        normRaw: String,
        rawTokens: Set<String>,
        rawBigrams: Set<String>,
        rawKeyword: String
    ): Int {
        val normKeyword = normalizeCompact(rawKeyword)
        if (normKeyword.isBlank()) return 0

        if (normRaw == normKeyword) {
            return 1000 + normKeyword.length
        }
        // Single-character keywords only match exact queries to prevent accidental hits on OCR text.
        if (normKeyword.length < 2) {
            return 0
        }
        if (normRaw.contains(normKeyword)) {
            return 700 + normKeyword.length * 4
        }
        if (normRaw.length >= 2 && normKeyword.contains(normRaw)) {
            return 500 + normRaw.length * 3
        }

        val keywordTokens = tokenize(rawKeyword)
        val tokenOverlapScore = if (keywordTokens.isNotEmpty() && rawTokens.isNotEmpty()) {
            val matchedTokens = keywordTokens.intersect(rawTokens)
            val tokenCoverage = matchedTokens.size.toDouble() / keywordTokens.size
            if (matchedTokens.isNotEmpty() && tokenCoverage >= 0.5) {
                (tokenCoverage * 350).toInt() + matchedTokens.size * 25
            } else {
                0
            }
        } else {
            0
        }

        val kwBigrams = bigrams(normKeyword)
        val bigramScore = if (kwBigrams.size >= 2 && rawBigrams.isNotEmpty()) {
            val matchedBigrams = kwBigrams.intersect(rawBigrams).size
            val coverage = matchedBigrams.toDouble() / kwBigrams.size
            if (matchedBigrams >= 2 && coverage >= 0.55) {
                (coverage * 400).toInt() + matchedBigrams * 12
            } else {
                0
            }
        } else {
            0
        }

        return maxOf(tokenOverlapScore, bigramScore)
    }

    internal fun normalizeCompact(text: String): String {
        return text.trim().lowercase().replace(StripNonContentRegex, "")
    }

    internal fun tokenize(text: String): Set<String> {
        return text
            .trim()
            .lowercase()
            .split(TokenSeparators)
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 2 }
            .toSet()
    }

    internal fun bigrams(compactText: String): Set<String> {
        if (compactText.length < 2) return emptySet()
        val result = HashSet<String>(compactText.length)
        for (i in 0 until compactText.length - 1) {
            result.add(compactText.substring(i, i + 2))
        }
        return result
    }
}
