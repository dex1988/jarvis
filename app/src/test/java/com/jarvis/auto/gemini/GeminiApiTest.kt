package com.jarvis.auto.gemini

import com.jarvis.auto.data.AssistantSettings
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GeminiApiTest {
    @Test
    fun discoversOnlyCompatibleGeminiConversationModelsAndPrefersConfiguredModel() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """{"models":[
                    {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent"]},
                    {"name":"models/gemini-3.6-flash","supportedGenerationMethods":["generateContent"]},
                    {"name":"models/gemini-3.8-flash-live","supportedGenerationMethods":["generateContent"]},
                    {"name":"models/gemini-3.8-flash-image","supportedGenerationMethods":["generateContent"]},
                    {"name":"models/antigravity-preview-05-2026","supportedGenerationMethods":["generateContent"]},
                    {"name":"models/text-model","supportedGenerationMethods":["generateContent"]},
                    {"name":"models/gemini-embedding","supportedGenerationMethods":["embedContent"]}
                ]}""",
            ),
        )
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            val models = api.listModels("test-key")

            assertEquals(listOf("gemini-3.6-flash", "gemini-3.8-flash"), models)
            assertEquals("gemini-3.8-flash", GeminiApi.preferredModel(models))
            assertEquals("GET", server.takeRequest().method)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun excludesIncompatibleModelFamiliesAndChoosesCompatibleFlashIfPreferredUnavailable() {
        assertFalse(GeminiApi.isCompatibleChatModel("antigravity-preview-05-2026"))
        assertFalse(GeminiApi.isCompatibleChatModel("gemini-3.8-flash-live"))
        assertFalse(GeminiApi.isCompatibleChatModel("gemini-3.8-flash-image"))
        assertFalse(GeminiApi.isCompatibleChatModel("gemini-3.5-transcribe"))
        assertEquals(
            "gemini-3.6-flash",
            GeminiApi.preferredModel(listOf("gemini-3.6-pro", "gemini-3.6-flash")),
        )
    }

    @Test
    fun requestIncludesPersonalityHistoryAndLatestUserTurn() {
        val request = GeminiApi().formatRequest(
            AssistantSettings(humor = 90f),
            listOf(ChatTurn("user", "Earlier"), ChatTurn("model", "Earlier reply")),
            "Current question",
        )
        val contents = request.getJSONArray("contents")

        assertEquals(3, contents.length())
        assertEquals("Earlier", contents.getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals("model", contents.getJSONObject(1).getString("role"))
        assertEquals("Current question", contents.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getString("text"))
        assertTrue(request.getJSONObject("systemInstruction").toString().contains("Humor: 90%"))
    }

    @Test
    fun streamsFromTheSelectedModelUsingGoogleEndpointAndKeyHeader() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(
                    listOf(
                        """data: {"candidates":[{"content":{"parts":[{"text":"Hello"}]}}]}""",
                        "",
                        """data: {"candidates":[{"content":{"parts":[{"text":", sir."}]}}]}""",
                        "",
                        "data: [DONE]",
                        "",
                    ).joinToString("\n"),
                ),
        )
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            val chunks = mutableListOf<String>()
            val response = api.generateStreaming(
                "secret-test-only",
                "gemini-3.8-flash",
                AssistantSettings(),
                listOf(ChatTurn("user", "Earlier")),
                "Current",
                onText = chunks::add,
            )
            val request = server.takeRequest()

            assertEquals("Hello, sir.", response)
            assertEquals(listOf("Hello", "Hello, sir."), chunks)
            assertEquals("secret-test-only", request.getHeader("x-goog-api-key"))
            assertEquals("/v1beta/models/gemini-3.8-flash:streamGenerateContent?alt=sse", request.path)
            val body = JSONObject(request.body.readUtf8())
            assertTrue(body.has("systemInstruction"))
            assertEquals(2, body.getJSONArray("contents").length())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun retriesTransientNetworkFailureWithoutSwitchingSelectedModel() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(
            MockResponse().setBody(
                listOf(
                    """data: {"candidates":[{"content":{"parts":[{"text":"Ready."}]}}]}""",
                    "",
                    "data: [DONE]",
                    "",
                ).joinToString("\n"),
            ),
        )
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            val response = api.generateStreaming(
                "test-key",
                "gemini-3.8-flash",
                AssistantSettings(),
                emptyList(),
                "Hello",
            )

            assertEquals("Ready.", response)
            assertEquals(2, server.requestCount)
            val paths = (0 until server.requestCount).map { server.takeRequest()?.path }
            assertTrue(
                paths.contains("/v1beta/models/gemini-3.8-flash:streamGenerateContent?alt=sse"),
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun retriesTransientServerFailureOnTheSameSelectedModel() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"temporarily overloaded"}}"""))
        server.enqueue(
            MockResponse().setBody(
                listOf(
                    """data: {"candidates":[{"content":{"parts":[{"text":"Ready."}]}}]}""",
                    "",
                    "data: [DONE]",
                    "",
                ).joinToString("\n"),
            ),
        )
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            assertEquals(
                "Ready.",
                api.generateStreaming("test-key", "gemini-3.8-flash", AssistantSettings(), emptyList(), "Hello"),
            )
            repeat(2) {
                assertEquals(
                    "/v1beta/models/gemini-3.8-flash:streamGenerateContent?alt=sse",
                    server.takeRequest().path,
                )
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun doesNotRetryUnsupportedModelAndRedactsKeyFromErrorDetails() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(404)
                .setBody("""{"error":{"message":"Unknown model; key=secret-test-only"}}"""),
        )
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            try {
                api.generateStreaming(
                    "secret-test-only",
                    "gemini-not-available",
                    AssistantSettings(),
                    emptyList(),
                    "Hello",
                )
                throw AssertionError("Expected unsupported model failure")
            } catch (error: GeminiException) {
                assertEquals(404, error.statusCode)
                assertTrue(error.message!!.contains("unavailable"))
                assertFalse(error.message!!.contains("secret-test-only"))
                assertEquals("[redacted]", error.sanitizedResponse!!.substringAfter("key=").trim())
            }
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun doesNotRetryInvalidApiKey() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"message":"API key invalid"}}"""))
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            try {
                api.generateStreaming("bad-key", "gemini-3.8-flash", AssistantSettings(), emptyList(), "Hello")
                throw AssertionError("Expected invalid API key error")
            } catch (error: GeminiException) {
                assertEquals(403, error.statusCode)
                assertTrue(error.message!!.contains("rejected the API key"))
            }
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun invalidModelIdentifierIsRejectedBeforeNetworkRequest() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            try {
                api.generateStreaming("test-key", "models/gemini/invalid", AssistantSettings(), emptyList(), "Hi")
                throw AssertionError("Expected invalid model identifier")
            } catch (error: IllegalArgumentException) {
                assertTrue(error.message!!.contains("compatible Gemini text model"))
            }
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun defaultClientUsesConfiguredTimeoutsAndNoShortCallTimeout() {
        val client = GeminiApi().let { api ->
            val field = api.javaClass.getDeclaredField("http")
            field.isAccessible = true
            field.get(api) as OkHttpClient
        }

        assertEquals(30_000, client.connectTimeoutMillis)
        assertEquals(120_000, client.readTimeoutMillis)
        assertEquals(0, client.callTimeoutMillis)
    }

    @Test
    fun endpointDoesNotContainCredentials() {
        val endpoint = GeminiApi().endpointForModel("models/gemini-3.8-flash")

        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:streamGenerateContent?alt=sse",
            endpoint,
        )
        assertNull(endpoint.takeIf { "key=" in it })
    }
}
