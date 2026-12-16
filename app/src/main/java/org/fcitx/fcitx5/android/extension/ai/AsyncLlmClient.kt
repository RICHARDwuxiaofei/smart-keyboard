/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.min

sealed class LlmResult {
    data class Success(
        val text: String,
        val requestId: String = ""
    ) : LlmResult()

    data class Failure(
        val httpCode: Int? = null,
        val message: String,
        val requestId: String = ""
    ) : LlmResult() {
        fun userSummary(): String = when {
            httpCode == 401 || httpCode == 403 -> "鉴权失败 (HTTP $httpCode)，请检查 API Key"
            httpCode == 402 -> "余额不足 (HTTP 402)，请检查账户额度"
            httpCode == 404 -> "接口或模型不存在 (HTTP 404)，请检查请求地址与模型名"
            httpCode == 429 -> "请求过于频繁或额度超限 (HTTP 429)"
            httpCode != null && httpCode >= 500 -> "AI 服务端异常 (HTTP $httpCode)"
            httpCode != null -> "HTTP $httpCode：$message"
            else -> message
        }
    }
}

class AsyncLlmClient(
    private val apiKey: String,
    private val baseUrl: String = AiConfigStore.DefaultBaseUrl,
    private val model: String = AiConfigStore.DefaultModel,
    private val maxRetries: Int = 2,
    private val logger: (String) -> Unit = {},
    private val httpClient: OkHttpClient = sharedClient
) {
    private val apiFormat: ApiFormat = resolveApiFormat(baseUrl)

    suspend fun requestAnswer(
        systemPrompt: String,
        userText: String
    ): LlmResult = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            logger("request skipped: API key is blank")
            return@withContext LlmResult.Failure(message = "API Key 为空")
        }
        val request = buildRequest(systemPrompt, userText, stream = false)
        logger(
            "request start format=$apiFormat model=$model stream=false " +
                "questionLength=${userText.length} endpoint=${sanitizedEndpoint(request)}"
        )
        executeWithRetry(request) { responseBody, requestId ->
            val parsed = parseCompleteMessage(responseBody, apiFormat)
            if (parsed.isNullOrBlank()) {
                LlmResult.Failure(
                    httpCode = 200,
                    message = "响应解析为空",
                    requestId = requestId
                )
            } else {
                LlmResult.Success(parsed, requestId)
            }
        }
    }

    suspend fun streamOrFetchAnswer(
        systemPrompt: String,
        userText: String,
        useStreaming: Boolean = true,
        onDelta: (String) -> Unit = {}
    ): LlmResult {
        if (!useStreaming) {
            return requestAnswer(systemPrompt, userText)
        }
        val streamResult = streamAnswer(systemPrompt, userText, onDelta)
        if (streamResult is LlmResult.Success) {
            return streamResult
        }
        val code = (streamResult as? LlmResult.Failure)?.httpCode
        if (code != null && code in 400..499 && code != 400 && code != 422 && code != 429) {
            return streamResult
        }
        logger("stream fallback to non-streaming after: ${(streamResult as? LlmResult.Failure)?.message}")
        return requestAnswer(systemPrompt, userText)
    }

    suspend fun streamAnswer(
        systemPrompt: String,
        userText: String,
        onDelta: (String) -> Unit = {}
    ): LlmResult = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            logger("stream request skipped: API key is blank")
            return@withContext LlmResult.Failure(message = "API Key 为空")
        }
        val request = buildRequest(systemPrompt, userText, stream = true)
        logger(
            "request start format=$apiFormat model=$model stream=true " +
                "questionLength=${userText.length} endpoint=${sanitizedEndpoint(request)}"
        )
        val builder = StringBuilder()
        executeStreamingWithRetry(request) { responseBody, requestId ->
            responseBody.charStream().buffered().useLines { lines ->
                lines.forEach { line ->
                    coroutineContext.ensureActive()
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("data:")) return@forEach
                    val payload = trimmed.removePrefix("data:").trim()
                    if (payload.isEmpty() || payload == "[DONE]") return@forEach
                    val delta = parseStreamingDelta(payload, apiFormat)
                    if (delta.isNotEmpty()) {
                        builder.append(delta)
                        withContext(Dispatchers.Main.immediate) {
                            onDelta(delta)
                        }
                    }
                }
                coroutineContext.ensureActive()
            }
            val finalText = builder.toString().trim()
            if (finalText.isBlank()) {
                LlmResult.Failure(httpCode = 200, message = "流式响应为空", requestId = requestId)
            } else {
                logger("HTTP stream success answerLength=${finalText.length} requestId=$requestId")
                LlmResult.Success(finalText, requestId)
            }
        }
    }

    suspend fun fetchAiResponse(
        systemPrompt: String,
        userText: String,
        onResult: (String) -> Unit
    ): String? {
        val text = (requestAnswer(systemPrompt, userText) as? LlmResult.Success)?.text
        withContext(Dispatchers.Main.immediate) {
            onResult(text.orEmpty())
        }
        return text
    }

    suspend fun fetchAiResponse(systemPrompt: String, userText: String): String? {
        return (requestAnswer(systemPrompt, userText) as? LlmResult.Success)?.text
    }

    suspend fun streamAiResponse(
        systemPrompt: String,
        userText: String,
        onDelta: (String) -> Unit,
        onComplete: (String) -> Unit
    ): String? {
        val text = (streamAnswer(systemPrompt, userText, onDelta) as? LlmResult.Success)?.text
        withContext(Dispatchers.Main.immediate) {
            onComplete(text.orEmpty())
        }
        return text
    }

    private fun buildRequest(systemPrompt: String, userText: String, stream: Boolean): Request {
        return if (apiFormat == ApiFormat.Anthropic) {
            buildAnthropicRequest(systemPrompt, userText, stream)
        } else {
            buildOpenAiRequest(systemPrompt, userText, stream)
        }
    }

    private fun buildOpenAiRequest(systemPrompt: String, userText: String, stream: Boolean): Request {
        val bodyJson = buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                }
                addJsonObject {
                    put("role", "user")
                    put("content", userText)
                }
            }
            put("stream", stream)
            put("temperature", 0.2)
        }

        return Request.Builder()
            .url(resolveEndpointUrl(baseUrl, ApiFormat.OpenAi))
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .apply { if (stream) addHeader("Accept", "text/event-stream") }
            .post(bodyJson.toString().toRequestBody(JsonMediaType))
            .build()
    }

    private fun buildAnthropicRequest(systemPrompt: String, userText: String, stream: Boolean): Request {
        val bodyJson = buildJsonObject {
            put("model", model)
            put("system", systemPrompt)
            put("max_tokens", 2048)
            put("stream", stream)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    put("content", userText)
                }
            }
        }

        return Request.Builder()
            .url(resolveEndpointUrl(baseUrl, ApiFormat.Anthropic))
            .addHeader("x-api-key", apiKey)
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("Content-Type", "application/json")
            .apply { if (stream) addHeader("Accept", "text/event-stream") }
            .post(bodyJson.toString().toRequestBody(JsonMediaType))
            .build()
    }

    private fun sanitizedEndpoint(request: Request): String = request.url
        .newBuilder()
        .query(null)
        .build()
        .toString()

    private suspend fun executeWithRetry(
        request: Request,
        parser: suspend (String, String) -> LlmResult
    ): LlmResult {
        var lastFailure: LlmResult.Failure? = null
        repeat(maxRetries + 1) { attempt ->
            coroutineContext.ensureActive()
            try {
                logger("HTTP attempt=${attempt + 1}/${maxRetries + 1}")
                httpClient.newCall(request).execute().use { response ->
                    val requestId = response.header("x-request-id").orEmpty()
                    val responseBody = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        val parsed = parser(responseBody, requestId)
                        logger(
                            "HTTP success code=${response.code} bodyLength=${responseBody.length} " +
                                "parse=${if (parsed is LlmResult.Success) "ok" else "empty"} " +
                                "requestId=$requestId"
                        )
                        return parsed
                    }
                    val detail = extractErrorMessage(responseBody) ?: response.message.ifBlank { "HTTP ${response.code}" }
                    logger(
                        "HTTP error code=${response.code} detail=$detail " +
                            "bodyLength=${responseBody.length} requestId=$requestId"
                    )
                    val failure = LlmResult.Failure(response.code, detail, requestId)
                    if (response.code in 400..499 && response.code != 429) {
                        return failure
                    }
                    lastFailure = failure
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                logger("HTTP I/O error attempt=${attempt + 1}: ${e.javaClass.simpleName}: ${e.message}")
                lastFailure = LlmResult.Failure(message = "网络请求失败：${e.message ?: e.javaClass.simpleName}")
            } catch (e: Throwable) {
                logger("HTTP unexpected error attempt=${attempt + 1}: ${e.javaClass.simpleName}: ${e.message}")
                return LlmResult.Failure(message = "请求异常：${e.message ?: e.javaClass.simpleName}")
            }
            if (attempt < maxRetries) {
                delay(min(250L * (attempt + 1), 750L))
            }
        }
        return lastFailure ?: LlmResult.Failure(message = "AI 请求失败")
    }

    private suspend fun executeStreamingWithRetry(
        request: Request,
        parser: suspend (ResponseBody, String) -> LlmResult
    ): LlmResult {
        var lastFailure: LlmResult.Failure? = null
        repeat(maxRetries + 1) { attempt ->
            coroutineContext.ensureActive()
            try {
                logger("HTTP stream attempt=${attempt + 1}/${maxRetries + 1}")
                httpClient.newCall(request).execute().use { response ->
                    val requestId = response.header("x-request-id").orEmpty()
                    val body = response.body
                    if (response.isSuccessful && body != null) {
                        return parser(body, requestId)
                    }
                    val errorBody = runCatching { body?.string().orEmpty() }.getOrDefault("")
                    val detail = extractErrorMessage(errorBody) ?: response.message.ifBlank { "HTTP ${response.code}" }
                    logger(
                        "HTTP stream error code=${response.code} detail=$detail " +
                            "bodyLength=${errorBody.length} requestId=$requestId"
                    )
                    val failure = LlmResult.Failure(response.code, detail, requestId)
                    if (response.code in 400..499 && response.code != 429) {
                        return failure
                    }
                    lastFailure = failure
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                logger("HTTP stream I/O error attempt=${attempt + 1}: ${e.javaClass.simpleName}: ${e.message}")
                lastFailure = LlmResult.Failure(message = "流式网络请求失败：${e.message ?: e.javaClass.simpleName}")
            } catch (e: Throwable) {
                logger("HTTP stream unexpected error attempt=${attempt + 1}: ${e.javaClass.simpleName}: ${e.message}")
                return LlmResult.Failure(message = "流式请求异常：${e.message ?: e.javaClass.simpleName}")
            }
            if (attempt < maxRetries) {
                delay(min(250L * (attempt + 1), 750L))
            }
        }
        return lastFailure ?: LlmResult.Failure(message = "AI 流式请求失败")
    }

    enum class ApiFormat {
        OpenAi,
        Anthropic
    }

    companion object {
        private val JsonMediaType = "application/json; charset=utf-8".toMediaType()
        private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(35, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .callTimeout(50, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }

        const val DefaultSystemPrompt =
            "You are a helpful assistant. Answer the user's question directly and accurately. " +
                "Return only plain text with no Markdown symbols (no **, #, or backticks) and no extra explanation. " +
                "Do not repeat or quote the user's question."

        const val LegacyOcrSystemPrompt =
            "You are a closed-loop data assistance module. Read OCR_RESULT and return only the final text that should be inserted into the active field. Do not explain. OCR_RESULT: [OCR_RESULT]"

        internal fun resolveApiFormat(baseUrl: String): ApiFormat {
            val trimmed = baseUrl.trim().trimEnd('/').lowercase()
            return if (
                trimmed.endsWith("/anthropic") ||
                trimmed.contains("/anthropic/") ||
                trimmed.endsWith("/messages")
            ) {
                ApiFormat.Anthropic
            } else {
                ApiFormat.OpenAi
            }
        }

        internal fun resolveEndpointUrl(baseUrl: String, format: ApiFormat = resolveApiFormat(baseUrl)): String {
            val normalized = baseUrl.trim().trimEnd('/')
            return when (format) {
                ApiFormat.Anthropic -> when {
                    normalized.endsWith("/v1/messages", ignoreCase = true) ||
                        normalized.endsWith("/messages", ignoreCase = true) -> normalized
                    normalized.endsWith("/v1", ignoreCase = true) -> "$normalized/messages"
                    else -> "$normalized/v1/messages"
                }
                ApiFormat.OpenAi -> when {
                    normalized.endsWith("/chat/completions", ignoreCase = true) -> normalized
                    hasEmptyPath(normalized) -> "$normalized/v1/chat/completions"
                    else -> "$normalized/chat/completions"
                }
            }
        }

        private fun hasEmptyPath(url: String): Boolean {
            val path = runCatching { URI(url).rawPath }.getOrNull() ?: return false
            return path.isEmpty() || path == "/"
        }

        internal fun parseCompleteMessage(responseBody: String, format: ApiFormat): String? {
            return runCatching {
                val json = jsonParser.parseToJsonElement(responseBody).jsonObject
                when (format) {
                    ApiFormat.Anthropic -> parseAnthropicJson(json)
                    ApiFormat.OpenAi -> parseOpenAiJson(json)
                }
            }.getOrNull()
        }

        private fun parseOpenAiJson(json: JsonObject): String? {
            val choices = json["choices"] as? JsonArray ?: return null
            val firstChoice = choices.firstOrNull() as? JsonObject ?: return null
            val message = firstChoice["message"] as? JsonObject ?: return null
            val contentValue = message["content"] ?: return null
            val text = when (contentValue) {
                is JsonPrimitive -> contentValue.contentOrNull.orEmpty()
                is JsonArray -> buildString {
                    for (element in contentValue) {
                        val part = element as? JsonObject ?: continue
                        val partType = (part["type"] as? JsonPrimitive)?.contentOrNull
                        val partText = (part["text"] as? JsonPrimitive)?.contentOrNull
                        if ((partType == "text" || partText != null) && !partText.isNullOrEmpty()) {
                            append(partText)
                        }
                    }
                }
                else -> ""
            }.trim()
            return text.takeIf { it.isNotBlank() }
        }

        private fun parseAnthropicJson(json: JsonObject): String? {
            val content = json["content"] as? JsonArray ?: return null
            val builder = StringBuilder()
            for (element in content) {
                val item = element as? JsonObject ?: continue
                val type = (item["type"] as? JsonPrimitive)?.contentOrNull
                if (type == "text") {
                    builder.append((item["text"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                }
            }
            return builder.toString().trim().takeIf { it.isNotBlank() }
        }

        internal fun parseStreamingDelta(payload: String, format: ApiFormat): String {
            return runCatching {
                val json = jsonParser.parseToJsonElement(payload).jsonObject
                if (format == ApiFormat.Anthropic) {
                    when ((json["type"] as? JsonPrimitive)?.contentOrNull) {
                        "content_block_delta" -> {
                            val delta = json["delta"] as? JsonObject
                            if ((delta?.get("type") as? JsonPrimitive)?.contentOrNull == "text_delta") {
                                (delta["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                            } else {
                                ""
                            }
                        }
                        "content_block_start" -> {
                            val block = json["content_block"] as? JsonObject
                            if ((block?.get("type") as? JsonPrimitive)?.contentOrNull == "text") {
                                (block["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                            } else {
                                ""
                            }
                        }
                        else -> ""
                    }
                } else {
                    val choices = json["choices"] as? JsonArray ?: return@runCatching ""
                    val first = choices.firstOrNull() as? JsonObject ?: return@runCatching ""
                    val delta = first["delta"] as? JsonObject ?: return@runCatching ""
                    (delta["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                }
            }.getOrDefault("")
        }

        internal fun extractErrorMessage(responseBody: String): String? {
            val trimmed = responseBody.trim()
            if (trimmed.isEmpty()) return null
            val parsed = runCatching {
                val json = jsonParser.parseToJsonElement(trimmed).jsonObject
                val errorObj = json["error"] as? JsonObject
                when {
                    errorObj != null -> {
                        (errorObj["message"] as? JsonPrimitive)?.contentOrNull
                            ?.takeIf { it.isNotBlank() }
                            ?: (errorObj["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    }
                    json["message"] is JsonPrimitive -> json["message"]!!.jsonPrimitive.contentOrNull.orEmpty()
                    json["detail"] is JsonPrimitive -> json["detail"]!!.jsonPrimitive.contentOrNull.orEmpty()
                    else -> ""
                }
            }.getOrDefault("")
            return parsed
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim()
                .take(160)
                .takeIf { it.isNotBlank() }
        }
    }
}
