/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class SkillImportManager(context: Context) {
    private val skillDao = LocalSkillDatabase.getInstance(context).skillDao()

    suspend fun importAuto(raw: String, replaceExisting: Boolean = false): Int {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return 0
        return if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            importJson(trimmed, replaceExisting)
        } else {
            importPlainText(trimmed, replaceExisting)
        }
    }

    suspend fun importJson(json: String, replaceExisting: Boolean = false): Int = withContext(Dispatchers.IO) {
        val skills = parseJson(json)
        persist(skills, replaceExisting)
        skills.size
    }

    suspend fun importPlainText(text: String, replaceExisting: Boolean = false): Int = withContext(Dispatchers.IO) {
        val skills = parsePlainText(text)
        persist(skills, replaceExisting)
        skills.size
    }

    private suspend fun persist(skills: List<SkillEntity>, replaceExisting: Boolean) {
        if (replaceExisting) {
            skillDao.replaceAll(skills)
        } else if (skills.isNotEmpty()) {
            skillDao.addOrReplaceAll(skills)
        }
    }

    companion object {
        private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

        internal fun parseJson(json: String): List<SkillEntity> {
            val trimmed = json.trim()
            if (trimmed.isBlank()) return emptyList()
            val root = jsonParser.parseToJsonElement(trimmed)
            val elements: List<JsonObject> = when (root) {
                is JsonArray -> root.mapNotNull { it as? JsonObject }
                is JsonObject -> {
                    val nested = root["skills"] as? JsonArray
                    if (nested != null) {
                        nested.mapNotNull { it as? JsonObject }
                    } else {
                        listOf(root)
                    }
                }
                else -> emptyList()
            }
            val dedup = LinkedHashMap<String, SkillEntity>()
            for (item in elements) {
                val keyword = firstNonBlank(item, "keyword", "question", "key")
                val answer = firstNonBlank(item, "answer", "content", "value")
                if (keyword.isNotBlank() && answer.isNotBlank()) {
                    dedup[keyword] = SkillEntity(keyword = keyword, answer = answer)
                }
            }
            return dedup.values.toList()
        }

        internal fun parsePlainText(text: String): List<SkillEntity> {
            val dedup = LinkedHashMap<String, SkillEntity>()
            text.lineSequence()
                .map { it.trim() }
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .forEach { line ->
                    val separator = when {
                        "\t" in line -> "\t"
                        "=>" in line -> "=>"
                        "|" in line -> "|"
                        ":" in line -> ":"
                        "：" in line -> "："
                        else -> null
                    } ?: return@forEach
                    val parts = line.split(separator, limit = 2)
                    val keyword = parts.getOrNull(0)?.trim().orEmpty()
                    val answer = parts.getOrNull(1)?.trim().orEmpty()
                    if (keyword.isBlank() || answer.isBlank()) return@forEach
                    dedup[keyword] = SkillEntity(keyword = keyword, answer = answer)
                }
            return dedup.values.toList()
        }

        private fun firstNonBlank(obj: JsonObject, vararg keys: String): String {
            for (key in keys) {
                val value = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()
                if (!value.isNullOrBlank()) return value
            }
            return ""
        }
    }
}
