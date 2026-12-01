package com.jarvis.auto.provider

import com.jarvis.auto.data.AiProvider
import com.jarvis.auto.data.AssistantSettings
import com.jarvis.auto.data.Personality
import com.jarvis.auto.gemini.ChatTurn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ProviderModel(val id: String, val free: Boolean)

class OpenAiCompatibleApi(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build(),
) {
    suspend fun listModels(
        provider: AiProvider,
        apiKey: String,
        endpoint: String = "",
    ): List<ProviderModel> {
        require(provider != AiProvider.GEMINI) { "Gemini uses its native model API." }
        val request = Request.Builder()
            .url(baseUrl(provider, endpoint).newBuilder().addPathSegment("models").build())
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()
        val response = execute(request)
        if (response.code !in 200..299) throw apiException(response.code)

        val catalog = JSONTokener(response.body).nextValue()
        val models = when (catalog) {
            is JSONArray -> catalog
            is JSONObject -> catalog.optJSONArray("data")
                ?: throw ProviderApiException("The provider returned an unsupported model catalog.")
            else -> throw ProviderApiException("The provider returned an unsupported model catalog.")
        }
        return buildList {
            for (index in 0 until models.length()) {
                val value = models.optJSONObject(index) ?: continue
                val id = value.optString("id").takeIf(String::isNotBlank) ?: continue
                if (!isChatModel(value, id)) continue
                add(ProviderModel(id, isExplicitlyFree(value, id)))
            }
        }.distinctBy { it.id }.sortedBy { it.id }
    }

    suspend fun generateStreaming(
        provider: AiProvider,
        apiKey: String,
        model: String,
        endpoint: String,
        settings: AssistantSettings,
        history: List<ChatTurn>,
        userText: String,
        onText: (String) -> Unit = {},
        onHttpStatus: (Int) -> Unit = {},
    ): String {
        require(provider != AiProvider.GEMINI) { "Gemini uses its native generation API." }
        require(model.isNotBlank()) { "Select a model for ${provider.label}." }
        val body = JSONObject()
            .put("model", model)
            .put("messages", chatMessages(settings, history, userText))
            .put("stream", true)
            .put("max_tokens", 512)
        val request = Request.Builder()
            .url(baseUrl(provider, endpoint).newBuilder().addPathSegment("chat").addPathSegment("completions").build())
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            .build()
        var retries = 0
        while (true) {
            try {
                return streamOnce(request, onText, onHttpStatus)
            } catch (error: CancellationException) {
                throw error
            } catch (error: ProviderApiException) {
                throw error
            } catch (error: IOException) {
                if (retries >= MAX_NETWORK_RETRIES) throw error
                retries++
                onText("")
                delay(RETRY_DELAY_MILLIS * retries)
            }
        }
    }

    fun chatMessages(
        settings: AssistantSettings,
        history: List<ChatTurn>,
        userText: String,
    ): JSONArray = JSONArray()
        .put(JSONObject().put("role", "system").put("content", Personality.instructions(settings)))
        .apply {
            history.takeLast(12).forEach { turn ->
                val role = when (turn.role) {
                    "user" -> "user"
                    "model", "assistant" -> "assistant"
                    else -> null
                }
                if (role != null && turn.text.isNotBlank()) {
                    put(JSONObject().put("role", role).put("content", turn.text))
                }
            }
            put(JSONObject().put("role", "user").put("content", userText))
        }

    private fun baseUrl(provider: AiProvider, endpoint: String): HttpUrl {
        val raw = if (provider == AiProvider.CUSTOM) endpoint else provider.baseUrl
        require(raw.isNotBlank()) { "Enter the custom API base URL in Settings." }
        val url = try {
            raw.trim().trimEnd('/').toHttpUrl()
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("The ${provider.label} API base URL is invalid.")
        }
        val localEndpoint = url.host.lowercase() in setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")
        require((url.isHttps || localEndpoint) && url.username.isEmpty() && url.password.isEmpty() &&
            url.query == null && url.fragment == null
        ) { "Use an HTTPS API base URL (or a local loopback endpoint) without embedded credentials or query parameters." }
        return url
    }

    private suspend fun execute(request: Request): HttpResult = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use { HttpResult(it.code, it.body?.string().orEmpty()) }
                    if (continuation.isActive) continuation.resume(result)
                } catch (error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    private suspend fun streamOnce(
        request: Request,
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
                        if (result.code !in 200..299) throw apiException(result.code)
                        val source = result.body?.source() ?: throw IOException("The provider returned an empty response.")
                        val output = StringBuilder()
                        while (!source.exhausted()) {
                            val line = source.readUtf8Line() ?: continue
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data.isEmpty() || data == "[DONE]") continue
                            val event = JSONObject(data)
                            if (event.has("error")) throw ProviderApiException("The provider returned a stream error.")
                            val choice = event.optJSONArray("choices")?.optJSONObject(0) ?: continue
                            val delta = choice.optJSONObject("delta") ?: continue
                            val chunk = delta.optString("content").takeIf { it != "null" }.orEmpty()
                            if (chunk.isNotEmpty()) {
                                output.append(chunk)
                                onText(output.toString())
                            }
                        }
                        output.toString()
                    }
                    if (text.isBlank()) throw ProviderApiException("The provider returned no text.")
                    if (continuation.isActive) continuation.resume(text)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    private fun isChatModel(value: JSONObject, id: String): Boolean {
        val capabilities = value.optJSONObject("capabilities")
        if (capabilities != null && !capabilities.optBoolean("completion_chat", false)) return false
        val architecture = value.optJSONObject("architecture")
        val outputModalities = architecture?.optJSONArray("output_modalities")
        val hasTextOutput = outputModalities?.let { values ->
            (0 until values.length()).any { values.optString(it) == "text" }
        } ?: true
        val excluded = listOf("embedding", "moderation", "rerank", "whisper", "transcription")
        return hasTextOutput && excluded.none { id.contains(it, ignoreCase = true) }
    }

    private fun isExplicitlyFree(value: JSONObject, id: String): Boolean {
        if (id.endsWith(":free", ignoreCase = true)) return true
        val pricing = value.optJSONObject("pricing") ?: return false
        val prompt = pricing.optString("prompt").toBigDecimalOrNull()
        val completion = pricing.optString("completion").toBigDecimalOrNull()
        return prompt != null && completion != null &&
            prompt.compareTo(java.math.BigDecimal.ZERO) == 0 &&
            completion.compareTo(java.math.BigDecimal.ZERO) == 0
    }

    private fun apiException(status: Int) = when (status) {
        401, 403 -> ProviderApiException("The provider rejected the API key or access.")
        429 -> ProviderApiException("The provider quota is exhausted or rate limit was reached.", status)
        503 -> ProviderApiException("The provider is temporarily unavailable.", status)
        in 500..599 -> ProviderApiException("The provider is temporarily unavailable.", status)
        else -> ProviderApiException("The provider request failed (HTTP $status).", status)
    }

    private data class HttpResult(val code: Int, val body: String)

    companion object {
        const val MAX_NETWORK_RETRIES = 2
        const val RETRY_DELAY_MILLIS = 500L
        const val JSON_MEDIA_TYPE = "application/json; charset=utf-8"
    }
}

class ProviderApiException(message: String, val statusCode: Int? = null) : IOException(message)
