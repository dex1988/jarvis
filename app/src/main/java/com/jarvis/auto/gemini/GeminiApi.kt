package com.jarvis.auto.gemini

import com.jarvis.auto.data.AssistantSettings
import com.jarvis.auto.data.Personality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ChatTurn(val role: String, val text: String)

data class GeminiGeneration(val text: String, val model: String, val fallbackAttempts: Int)

class GeminiApi(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build(),
    private val baseUrl: String = DEFAULT_BASE_URL,
) {
    suspend fun listModels(apiKey: String): List<String> {
        val compatible = linkedSetOf<String>()
        var pageToken: String? = null
        do {
            val url = "$baseUrl/models".toHttpUrl().newBuilder()
                .addQueryParameter("pageSize", "100")
                .apply { pageToken?.let { addQueryParameter("pageToken", it) } }
                .build()
            val response = execute(
                Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", apiKey)
                    .get()
                    .build(),
                apiKey,
            )
            if (response.code !in 200..299) {
                throw apiException(response.code, response.body, apiKey, response.retryAfterMillis)
            }

            val body = JSONObject(response.body)
            val models = body.optJSONArray("models") ?: JSONArray()
            for (index in 0 until models.length()) {
                val model = models.optJSONObject(index) ?: continue
                val methods = model.optJSONArray("supportedGenerationMethods") ?: JSONArray()
                val supportsTextGeneration = (0 until methods.length()).any {
                    methods.optString(it) == "generateContent"
                }
                val name = model.optString("name").removePrefix("models/")
                if (supportsTextGeneration && isCompatibleChatModel(name)) compatible += name
            }
            pageToken = body.optString("nextPageToken").takeIf(String::isNotBlank)
        } while (pageToken != null)
        return compatible.sorted()
    }

    suspend fun generateStreaming(
        apiKey: String,
        model: String,
        settings: AssistantSettings,
        history: List<ChatTurn>,
        userText: String,
        onText: (String) -> Unit = {},
        onRetry: () -> Unit = {},
        onHttpStatus: (Int) -> Unit = {},
    ): String {
        val request = generationRequest(apiKey, model, settings, history, userText, streaming = true)
        return retryNetworkErrors(onRetry) {
            executeStreaming(request, apiKey, onText, onHttpStatus)
        }
    }

    suspend fun generateWithFallback(
        apiKey: String,
        preferredModel: String,
        initialModel: String,
        settings: AssistantSettings,
        history: List<ChatTurn>,
        userText: String,
        automaticFallback: Boolean,
        onText: (String) -> Unit = {},
        onRetry: () -> Unit = {},
        onHttpStatus: (Int) -> Unit = {},
        onModelRequest: (String) -> Unit = {},
        onFallbackStarted: () -> Unit = {},
        onFallbackAttempt: (String, Int) -> Unit = { _, _ -> },
    ): GeminiGeneration {
        var initialFailure: Exception? = null
        onModelRequest(initialModel)
        try {
            val text = generateStreaming(
                apiKey, initialModel, settings, history, userText, onText, onRetry, onHttpStatus,
            )
            return GeminiGeneration(text, initialModel, 0)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (!automaticFallback || !shouldFailOver(error)) throw error
            initialFailure = error
        }

        onFallbackStarted()
        val candidates = try {
            listModels(apiKey)
                .filter(::isCompatibleGeminiFlashModel)
                .filter { it != preferredModel && it != initialModel }
                .take(MAX_FALLBACK_MODELS)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw GeminiException(
                "The primary model is unavailable, and JARVIS could not discover backup models. ${error.message.orEmpty()}",
                error,
                (error as? GeminiException)?.statusCode,
                (error as? GeminiException)?.sanitizedResponse,
            )
        }
        if (candidates.isEmpty()) {
            throw GeminiException(
                "The primary model is unavailable, and no compatible Gemini Flash backup is currently available.",
                initialFailure,
                (initialFailure as? GeminiException)?.statusCode,
                (initialFailure as? GeminiException)?.sanitizedResponse,
            )
        }

        var attempts = 0
        var lastFailure: Exception = requireNotNull(initialFailure)
        for (candidate in candidates) {
            attempts++
            onFallbackAttempt(candidate, attempts)
            onModelRequest(candidate)
            try {
                val text = generateStreaming(
                    apiKey, candidate, settings, history, userText, onText, onRetry, onHttpStatus,
                )
                return GeminiGeneration(text, candidate, attempts)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lastFailure = error
                if (!shouldTryNextFallback(error)) throw error
            }
        }
        throw GeminiException(
            "The primary and discovered backup models are temporarily unavailable. Please try again shortly.",
            lastFailure,
            (lastFailure as? GeminiException)?.statusCode,
            (lastFailure as? GeminiException)?.sanitizedResponse,
        )
    }

    fun endpointForModel(model: String, streaming: Boolean = true): String {
        val id = normalizedModelId(model)
        val method = if (streaming) "streamGenerateContent?alt=sse" else "generateContent"
        return "$baseUrl/models/$id:$method"
    }

    fun formatRequest(settings: AssistantSettings, history: List<ChatTurn>, userText: String): JSONObject {
        val contents = JSONArray()
        history.takeLast(12).forEach { turn ->
            if (turn.text.isNotBlank() && turn.role in setOf("user", "model")) {
                contents.put(
                    JSONObject()
                        .put("role", turn.role)
                        .put("parts", JSONArray().put(JSONObject().put("text", turn.text))),
                )
            }
        }
        contents.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", userText))),
        )
        return JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", Personality.instructions(settings)))),
            )
            .put("contents", contents)
            .put("generationConfig", JSONObject().put("maxOutputTokens", 512))
    }

    private fun generationRequest(
        apiKey: String,
        model: String,
        settings: AssistantSettings,
        history: List<ChatTurn>,
        userText: String,
        streaming: Boolean,
    ): Request {
        val body = formatRequest(settings, history, userText)
        return Request.Builder()
            .url(endpointForModel(model, streaming))
            .header("x-goog-api-key", apiKey)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            .build()
    }

    private suspend fun execute(request: Request, apiKey: String): HttpResult =
        retryNetworkErrors {
            executeOnce(request)
        }.also { result ->
            if (result.code !in 200..299) throw apiException(result.code, result.body, apiKey)
        }

    private suspend fun executeOnce(request: Request): HttpResult = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        HttpResult(it.code, it.body?.string().orEmpty(), it.retryAfterMillis())
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    private suspend fun executeStreaming(
        request: Request,
        apiKey: String,
        onText: (String) -> Unit,
        onHttpStatus: (Int) -> Unit,
    ): String = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use { result ->
                        onHttpStatus(result.code)
                        if (result.code !in 200..299) {
                            throw apiException(
                                result.code,
                                result.body?.string().orEmpty(),
                                apiKey,
                                result.retryAfterMillis(),
                            )
                        }
                        val output = StringBuilder()
                        val source = result.body?.source()
                            ?: throw IOException("Gemini returned an empty response.")
                        while (!source.exhausted()) {
                            val line = source.readUtf8Line() ?: continue
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data.isEmpty() || data == "[DONE]") continue
                            val chunks = extractText(JSONObject(data))
                            if (chunks.isNotEmpty()) {
                                output.append(chunks)
                                onText(output.toString())
                            }
                        }
                        output.toString()
                    }
                    if (text.isBlank()) throw GeminiException("Gemini returned no text. Try again.")
                    if (continuation.isActive) continuation.resume(text)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    private suspend fun <T> retryNetworkErrors(onRetry: () -> Unit = {}, block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: GeminiException) {
                if (error.statusCode !in RETRIABLE_HTTP_STATUS_CODES || attempt >= MAX_NETWORK_RETRIES) throw error
                val retryAfter = error.retryAfterMillis
                if (retryAfter != null && retryAfter > MAX_RETRY_DELAY_MILLIS) throw error
                onRetry()
                delay(retryDelay(attempt, retryAfter))
                attempt++
            } catch (error: IOException) {
                if (attempt >= MAX_NETWORK_RETRIES) throw error
                onRetry()
                delay(retryDelay(attempt))
                attempt++
            }
        }
    }

    private fun apiException(
        status: Int,
        body: String,
        apiKey: String,
        retryAfterMillis: Long? = null,
    ): GeminiException {
        val detail = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("")
        val safeDetail = sanitize(detail, apiKey)
        val message = when (status) {
            400 -> "Gemini rejected the request. Check the selected model and request format."
            401, 403 -> "Gemini rejected the API key or request. Check the key and selected model."
            404 -> "That model is unavailable for this API key. Refresh the model list."
            429 -> "Gemini quota limit reached. Check the API key's current quota and retry later."
            503 -> "The selected Gemini model is temporarily unavailable or experiencing high demand. Retry later."
            in 500..599 -> "Gemini is temporarily unavailable. Please try again."
            else -> "Gemini request failed (HTTP $status)."
        }
        return GeminiException(
            message = if (safeDetail.isBlank()) message else "$message $safeDetail",
            statusCode = status,
            sanitizedResponse = safeDetail,
            retryAfterMillis = retryAfterMillis,
        )
    }

    private fun Response.retryAfterMillis(): Long? {
        val header = header("Retry-After") ?: return null
        header.toLongOrNull()?.let { seconds ->
            return seconds.coerceAtLeast(0L) * 1_000L
        }
        return runCatching {
            (ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() -
                System.currentTimeMillis()).coerceAtLeast(0L)
        }.getOrNull()
    }

    private fun retryDelay(attempt: Int, retryAfterMillis: Long? = null): Long {
        if (retryAfterMillis != null) return retryAfterMillis
        val ceiling = (RETRY_BASE_DELAY_MILLIS * (1L shl attempt))
            .coerceAtMost(MAX_RETRY_DELAY_MILLIS)
        return Random.nextLong(ceiling / 2, ceiling + 1)
    }

    private fun shouldFailOver(error: Exception): Boolean = when (error) {
        is GeminiException -> error.statusCode in TEMPORARY_SERVICE_STATUS_CODES
        is IOException -> true
        else -> false
    }

    private fun shouldTryNextFallback(error: Exception): Boolean = when (error) {
        is GeminiException -> error.statusCode in FALLBACK_MODEL_REJECTION_STATUS_CODES ||
            error.statusCode in TEMPORARY_SERVICE_STATUS_CODES
        is IOException -> true
        else -> false
    }

    private fun sanitize(value: String, apiKey: String): String = value
        .replace(apiKey, "[redacted]", ignoreCase = false)
        .replace(Regex("AIza[0-9A-Za-z_-]{20,}"), "[redacted]")
        .replace(Regex("(?i)(key\\s*[:=]\\s*)[^\\s,;]+"), "$1[redacted]")
        .take(MAX_ERROR_LENGTH)

    private fun normalizedModelId(model: String): String {
        val id = model.removePrefix("models/")
        require(id.matches(MODEL_ID_PATTERN)) { "Choose a compatible Gemini text model in Settings." }
        return id
    }

    private data class HttpResult(val code: Int, val body: String, val retryAfterMillis: Long?)

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        const val PREFERRED_MODEL = "gemini-3.8-flash"
        const val CONNECT_TIMEOUT_SECONDS = 30L
        const val READ_TIMEOUT_SECONDS = 120L
        const val MAX_NETWORK_RETRIES = 2
        private const val RETRY_BASE_DELAY_MILLIS = 500L
        private const val MAX_RETRY_DELAY_MILLIS = 30_000L
        private const val MAX_FALLBACK_MODELS = 3
        private const val MAX_ERROR_LENGTH = 1000
        private val RETRIABLE_HTTP_STATUS_CODES = setOf(429, 500, 502, 503, 504)
        private val TEMPORARY_SERVICE_STATUS_CODES = setOf(500, 502, 503, 504)
        private val FALLBACK_MODEL_REJECTION_STATUS_CODES = setOf(400, 404)
        private val MODEL_ID_PATTERN = Regex("[A-Za-z0-9._-]+")
        private val INCOMPATIBLE_MODEL_MARKERS = listOf(
            "antigravity",
            "computer-use",
            "computer",
            "deep-research",
            "research",
            "embedding",
            "image",
            "live",
            "nano-banana",
            "robotics",
            "transcribe",
            "tts",
            "veo",
            "audio",
            "experimental",
            "preview",
            "-exp",
        )

        fun isCompatibleChatModel(name: String): Boolean {
            val id = name.removePrefix("models/").lowercase()
            return id.startsWith("gemini-") &&
                INCOMPATIBLE_MODEL_MARKERS.none(id::contains)
        }

        fun isCompatibleGeminiFlashModel(name: String): Boolean =
            isCompatibleChatModel(name) && "flash" in name.lowercase()

        fun preferredModel(models: List<String>): String? {
            val compatible = models.filter(::isCompatibleChatModel)
            return compatible.firstOrNull { it.removePrefix("models/") == PREFERRED_MODEL }
                ?: compatible.firstOrNull { "flash" in it.lowercase() }
                ?: compatible.firstOrNull()
        }

        private fun extractText(response: JSONObject): String {
            val candidate = response.optJSONArray("candidates")?.optJSONObject(0) ?: return ""
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: return ""
            return (0 until parts.length())
                .mapNotNull { parts.optJSONObject(it)?.optString("text") }
                .filter(String::isNotBlank)
                .joinToString("")
        }

        const val JSON_MEDIA_TYPE = "application/json; charset=utf-8"
    }
}

class GeminiException(
    message: String,
    cause: Throwable? = null,
    val statusCode: Int? = null,
    val sanitizedResponse: String? = null,
    val retryAfterMillis: Long? = null,
) : IOException(message, cause)
