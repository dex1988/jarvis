package com.jarvis.auto.gemini

import com.jarvis.auto.data.AssistantSettings
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GeminiApiTest {
    @Test
    fun discoversModelsThatSupportContentGeneration() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """{"models":[{"name":"models/text-model","supportedGenerationMethods":["generateContent"]},{"name":"models/embedding","supportedGenerationMethods":["embedContent"]}]}""",
            ),
        )
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            assertEquals(listOf("text-model"), api.listModels("test-key"))
            assertEquals("GET", server.takeRequest().method)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun requestIncludesSystemInstructionsHistoryAndLatestUserTurn() {
        val api = GeminiApi()
        val request = api.formatRequest(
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
    fun generatesTextUsingSecureHeaderAndMapsQuotaErrors() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"Hello, sir."}]}}]}"""))
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"quota exceeded"}}"""))
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            assertEquals(
                "Hello, sir.",
                api.generate("secret-test-only", "models/gemini-test", AssistantSettings(), emptyList(), "Hi"),
            )
            val request = server.takeRequest()
            assertEquals("secret-test-only", request.getHeader("x-goog-api-key"))
            assertTrue(request.path!!.contains("gemini-test:generateContent"))
            assertTrue(JSONObject(request.body.readUtf8()).has("contents"))

            try {
                api.generate("test", "gemini-test", AssistantSettings(), emptyList(), "again")
                throw AssertionError("Expected quota failure")
            } catch (error: GeminiException) {
                assertTrue(error.message!!.contains("quota limit"))
                assertTrue(error.message!!.contains("quota exceeded"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun switchesModelsWhenSelectedModelIsOverloaded() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(503)
                .setBody("""{"error":{"message":"The model is experiencing high demand"}}"""),
        )
        server.enqueue(
            MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"Ready."}]}}]}"""),
        )
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            val result = api.generateWithFallback(
                "test-key",
                "gemini-3.8-flash",
                listOf("gemini-2.5-flash"),
                AssistantSettings(),
                emptyList(),
                "Hello",
            )

            assertEquals("gemini-2.5-flash", result.model)
            assertEquals("Ready.", result.text)
            assertTrue(server.takeRequest().path!!.contains("gemini-3.8-flash:generateContent"))
            assertTrue(server.takeRequest().path!!.contains("gemini-2.5-flash:generateContent"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun mapsInvalidCredentialErrors() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"message":"API key invalid"}}"""))
        server.start()
        try {
            val api = GeminiApi(OkHttpClient(), server.url("v1beta").toString().removeSuffix("/"))
            try {
                api.listModels("bad-key")
                throw AssertionError("Expected invalid credential failure")
            } catch (error: GeminiException) {
                assertTrue(error.message!!.contains("rejected the API key"))
                assertTrue(error.message!!.contains("API key invalid"))
            }
        } finally {
            server.shutdown()
        }
    }
}
