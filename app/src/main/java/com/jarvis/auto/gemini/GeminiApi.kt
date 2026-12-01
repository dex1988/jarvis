package com.jarvis.auto.gemini

import com.jarvis.auto.data.AssistantSettings
import com.jarvis.auto.data.Personality
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ChatTurn(val role: String, val text: String)
data class GeminiGeneration(val model: String, val text: String)

class GeminiApi(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build(),
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
) {
    suspend fun listModels(apiKey: String): List<String> {
        val request = Request.Builder()
            .url("$baseUrl/models?pageSize=100")
            .header("x-goog-api-key", apiKey)
            .get()
            .build()
        val response = execute(request)
        if (response.code !in 200..299) throw apiException(response.code, response.body)
        val models = JSONObject(response.body).optJSONArray("models") ?: JSONArray()
        return buildList {
            for (index in 0 until models.length()) {
                val model = models.optJSONObject(index) ?: continue
                val methods = model.optJSONArray("supportedGenerationMethods") ?: JSONArray()
                if ((0 until methods.length()).any { methods.optString(it) == "generateContent" }) {
                    model.optString("name").removePrefix("models/").takeIf(String::isNotBlank)?.let(::add)
                }
            }
        }
            .sorted()
    }

    suspend fun generate(
        apiKey: String,
        model: String,
        settings: AssistantSettings,
        history: List<ChatTurn>,
        userText: String,
    ): String {
        require(model.isNotBlank()) { "Choose a model discovered for this API key first." }
        val requestJson = formatRequest(settings, history, userText)
        val request = Request.Builder()
            .url("$baseUrl/models/${model.removePrefix("models/")}:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(requestJson.toString().toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            .build()

        val response = execute(request)
        if (response.code !in 200..299) throw apiException(response.code, response.body)
        val candidates = JSONObject(response.body).optJSONArray("candidates")
        val content = candidates?.optJSONObject(0)?.optJSONObject("content")
        val parts = content?.optJSONArray("parts")
        val text = parts?.let { values ->
            (0 until values.length()).mapNotNull { values.optJSONObject(it)?.optString("text") }
                .filter(String::isNotBlank).joinToString("\n")
        }.orEmpty()
        return text.ifBlank { throw GeminiException("Gemini returned no text. Try again or select another model.") }
    }

    suspend fun generateWithFallback(
        apiKey: String,
        model: String,
        fallbackModels: List<String>,
        settings: AssistantSettings,
        history: List<ChatTurn>,
        userText: String,
    ): GeminiGeneration {
        val candidates = (listOf(model) + fallbackModels)
            .map { it.removePrefix("models/") }
            .distinct()
        var overload: GeminiException? = null
        candidates.forEachIndexed { index, candidate ->
            try {
                return GeminiGeneration(
                    model = candidate,
                    text = generate(apiKey, candidate, settings, history, userText),
                )
            } catch (error: GeminiException) {
                if (error.statusCode != 503 || index == candidates.lastIndex) throw error
                overload = error
            }
        }
        throw overload ?: GeminiException("Choose a model discovered for this API key first.")
    }

    private suspend fun execute(request: Request): HttpResult = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = response.use { HttpResult(it.code, it.body?.string().orEmpty()) }
                if (continuation.isActive) continuation.resume(result)
            }
        })
    }

    private data class HttpResult(val code: Int, val body: String)

    fun formatRequest(settings: AssistantSettings, history: List<ChatTurn>, userText: String): JSONObject {
        val contents = JSONArray()
        history.takeLast(12).forEach { turn ->
            if (turn.text.isNotBlank() && turn.role in setOf("user", "model")) {
                contents.put(JSONObject().put("role", turn.role).put("parts", JSONArray().put(JSONObject().put("text", turn.text))))
            }
        }
        contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText))))
        return JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", Personality.instructions(settings)))))
            .put("contents", contents)
            .put("generationConfig", JSONObject().put("maxOutputTokens", 512))
    }

    private fun apiException(status: Int, body: String): GeminiException {
        val detail = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("")
        val message = when (status) {
            400, 401, 403 -> "Gemini rejected the API key or request. Check the key and selected model."
            404 -> "That model is unavailable for this API key. Refresh the model list."
            429 -> "Gemini quota limit reached. Check the API key's current free-tier quota and retry later."
            503 -> "This Gemini model is temporarily unavailable or experiencing high demand. Try another model or retry."
            in 500..599 -> "Gemini is temporarily unavailable. Please try again."
            else -> "Gemini request failed (HTTP $status)."
        }
        return GeminiException(if (detail.isBlank()) message else "$message $detail", statusCode = status)
    }

    companion object {
        const val JSON_MEDIA_TYPE = "application/json; charset=utf-8"
    }
}

class GeminiException(
    message: String,
    cause: Throwable? = null,
    val statusCode: Int? = null,
) : IOException(message, cause)
