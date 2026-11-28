package me.rerere.rikkahub.data.ai

import cn.linchuan.life.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.provider.*
import me.rerere.ai.provider.providers.openai.OpenAIProvider
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class LifeWireIsolationTest {
    @Test fun fastDayWireHasExactlyTwoMessagesNoPersonaHistoryOrToolsAndStreamFalse() = runBlocking {
        var captured: String? = null
        var correlation: String? = null
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            captured = buffer.readUtf8()
            correlation = request.header("X-Linchuan-Run-ID")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("x-request-id", "fixture-header-id")
                .body("""{"id":"fixture-request","model":"fixture-model","choices":[{"message":{"role":"assistant","content":"[]"},"finish_reason":"stop"}],"usage":{"prompt_tokens":80,"completion_tokens":2,"total_tokens":82}}""".toResponseBody()).build()
        }.build()
        val provider = ProviderSetting.OpenAI(baseUrl = "https://example.invalid/v1", apiKey = "synthetic-only")
        val model = Model(modelId = "fixture-model", abilities = listOf(ModelAbility.TOOL),
            customBodies = listOf(CustomBody("messages", JsonPrimitive("FORBIDDEN_MODEL_BODY"))))
        val request = LifeRequests.build(LifeMode.FAST_DAY, "main", model.id.toString(), "FORBIDDEN_PERSONA", LifeState("role"), 100)
        val run = LifeRun("run", "role", "day", LifeMode.FAST_DAY.name, 0, 0, 5000)
        val envelope = request.providerEnvelope(model, run)
        val result = OpenAIProvider(client).generateText(provider, envelope.messages, envelope.params)
        val wire = Json.parseToJsonElement(captured!!).jsonObject
        assertEquals(2, wire.getValue("messages").jsonArray.size)
        assertEquals(JsonPrimitive(false), wire["stream"])
        assertNull(wire["tools"])
        assertFalse(captured!!.contains("FORBIDDEN_PERSONA"))
        assertFalse(captured!!.contains("FORBIDDEN_MODEL_BODY"))
        assertEquals(lifeCorrelationId(run.id), correlation)
        assertEquals("fixture-request", result.id)
        assertEquals("fixture-header-id", result.requestId)
        assertEquals(80, result.usage!!.promptTokens)
        assertTrue(captured!!.toByteArray().size < run.reservedTokens)
    }

    @Test fun diagnosticUsesSeparateCacheSessionAndFixedBoundedPayload() {
        val run = LifeRun("test", "role", "day", "FAST_DAY", 0, 0, 1000, purpose = "DIAGNOSTIC")
        val request = LifeRequest(LifeMode.FAST_DAY, "model", "short diagnostic", "LINCHUAN_OK", 128)
        val envelope = request.providerEnvelope(Model(modelId = "model"), run)
        assertEquals("life:role:FAST_DAY:test", envelope.params.sessionId)
        assertEquals(128, envelope.params.maxTokens)
        assertTrue(envelope.params.tools.isEmpty())
        assertTrue(envelope.params.customBody.isEmpty())
        assertEquals(2, envelope.messages.size)
    }
}
