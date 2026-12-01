package com.jarvis.auto.provider

import com.jarvis.auto.data.AiProvider
import com.jarvis.auto.data.AssistantSettings
import com.jarvis.auto.gemini.ChatTurn
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpenAiCompatibleApiTest {
    @Test
    fun discoversOpenAiCompatibleModelsAndMarksOnlyVerifiedFreeModels() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """{"data":[
                    {"id":"paid/model","pricing":{"prompt":"0.1","completion":"0.2"}},
                    {"id":"free/model","pricing":{"prompt":"0","completion":"0"}},
                    {"id":"openrouter/free:free"},
                    {"id":"text-embedding-3-small","pricing":{"prompt":"0","completion":"0"}}
                ]}""",
            ),
        )
        server.start()
        try {
            val api = OpenAiCompatibleApi(OkHttpClient())
            val models = api.listModels(AiProvider.CUSTOM, "private-test-key", server.url("v1/").toString())
            val request = requireNotNull(server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS))

            assertEquals(listOf("free/model", "openrouter/free:free", "paid/model"), models.map { it.id })
            assertTrue(models[0].free)
            assertTrue(models[1].free)
            assertFalse(models[2].free)
            assertEquals("Bearer private-test-key", request.getHeader("Authorization"))
            assertEquals("/v1/models", request.path)
            assertTrue(ProviderPolicy.eligibleModels(models, freeOnly = true).all(ProviderModel::free))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun acceptsMistralStyleArrayCatalogAndFiltersModelsWithoutChatCapability() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """[
                    {"id":"mistral-small-latest","capabilities":{"completion_chat":true}},
                    {"id":"mistral-embed","capabilities":{"completion_chat":false}}
                ]""",
            ),
        )
        server.start()
        try {
            val models = OpenAiCompatibleApi().listModels(
                AiProvider.CUSTOM,
                "private-test-key",
                server.url("v1/").toString(),
            )
            assertEquals(listOf("mistral-small-latest"), models.map { it.id })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun streamsChatCompletionWithPersonalityAndConversationContext() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(
                    listOf(
                        """data: {"choices":[{"delta":{"content":"Hello"}}]}""",
                        "",
                        """data: {"choices":[{"delta":{"content":", sir."}}]}""",
                        "",
                        "data: [DONE]",
                        "",
                    ).joinToString("\n"),
                ),
        )
        server.start()
        try {
            val chunks = mutableListOf<String>()
            val text = OpenAiCompatibleApi(OkHttpClient()).generateStreaming(
                AiProvider.CUSTOM,
                "private-test-key",
                "openai/gpt-oss-120b",
                server.url("openai/v1/").toString(),
                AssistantSettings(addressAsSir = true),
                listOf(ChatTurn("user", "Earlier"), ChatTurn("model", "Earlier reply")),
                "Current",
                onText = chunks::add,
            )
            val request = requireNotNull(server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS))
            val body = JSONObject(request.body.readUtf8())
            val messages = body.getJSONArray("messages")

            assertEquals("Hello, sir.", text)
            assertEquals(listOf("Hello", "Hello, sir."), chunks)
            assertEquals("POST", request.method)
            assertEquals("/openai/v1/chat/completions", request.path)
            assertEquals("Bearer private-test-key", request.getHeader("Authorization"))
            assertTrue(body.getBoolean("stream"))
            assertTrue(messages.getJSONObject(0).getString("content").contains("You are JARVIS"))
            assertEquals("assistant", messages.getJSONObject(2).getString("role"))
            assertEquals("Current", messages.getJSONObject(3).getString("content"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun retriesBoundedNetworkFailuresAndSwitchesOnlyForRetryableConditions() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(
            MockResponse().setBody(
                """data: {"choices":[{"delta":{"content":"Recovered"}}]}""" + "\n\n",
            ),
        )
        server.start()
        try {
            val result = OpenAiCompatibleApi(OkHttpClient()).generateStreaming(
                AiProvider.CUSTOM,
                "private-test-key",
                "mistral-small-latest",
                server.url("v1/").toString(),
                AssistantSettings(),
                emptyList(),
                "Hello",
            )
            assertEquals("Recovered", result)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }

        assertTrue(ProviderPolicy.shouldSwitchProvider(true, 503, networkFailure = false))
        assertTrue(ProviderPolicy.shouldSwitchProvider(true, 429, networkFailure = false))
        assertTrue(ProviderPolicy.shouldSwitchProvider(true, null, networkFailure = true))
        assertFalse(ProviderPolicy.shouldSwitchProvider(true, 400, networkFailure = false))
        assertFalse(ProviderPolicy.shouldSwitchProvider(false, 503, networkFailure = false))
    }

    @Test
    fun stopsRetryingAfterTheConfiguredNetworkRetryLimit() = runBlocking {
        val server = MockWebServer()
        repeat(OpenAiCompatibleApi.MAX_NETWORK_RETRIES + 1) {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        }
        server.start()
        try {
            val failure = runCatching {
                OpenAiCompatibleApi(OkHttpClient()).generateStreaming(
                    AiProvider.CUSTOM,
                    "private-test-key",
                    "model",
                    server.url("v1/").toString(),
                    AssistantSettings(),
                    emptyList(),
                    "Hello",
                )
            }.exceptionOrNull()
            assertTrue(failure is java.io.IOException)
            assertEquals(OpenAiCompatibleApi.MAX_NETWORK_RETRIES + 1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun reportsQuotaStatusWithoutExposingResponseBody() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"private body"}"""))
        server.start()
        try {
            val error = runCatching {
                OpenAiCompatibleApi(OkHttpClient()).generateStreaming(
                    AiProvider.CUSTOM,
                    "private-test-key",
                    "openai/gpt-oss-120b",
                    server.url("v1/").toString(),
                    AssistantSettings(),
                    emptyList(),
                    "Hello",
                )
            }.exceptionOrNull() as ProviderApiException

            assertEquals(429, error.statusCode)
            assertFalse(error.message.orEmpty().contains("private body"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsNonHttpsRemoteCustomEndpointsAndEmbeddedCredentials() {
        val api = OpenAiCompatibleApi(OkHttpClient())
        val invalid = listOf("http://example.com/v1", "https://user:pass@example.com/v1")
        invalid.forEach { endpoint ->
            val failure = runCatching {
                runBlocking {
                    api.listModels(AiProvider.CUSTOM, "private-test-key", endpoint)
                }
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        }
    }
}
