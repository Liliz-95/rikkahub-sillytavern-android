package me.rerere.rikkahub.data.ai

import cn.linchuan.life.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.agent.RetryPolicy
import me.rerere.ai.agent.withRetry
import me.rerere.ai.provider.*
import me.rerere.ai.provider.providers.openai.OpenAIProvider
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class LifeReasoningCompatibilityTest {
    private val modes = LifeMode.entries.filter { it != LifeMode.FRONT_CHAT }
    private suspend fun wire(request: LifeRequest, responses: Boolean, modelId: String): JsonObject {
        var captured: String? = null
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            chain.request().body!!.writeTo(buffer)
            captured = buffer.readUtf8()
            val body = if (responses) """{"id":"response-fixture","model":"fixture","output":[],"usage":{"input_tokens":20,"output_tokens":2}}"""
            else """{"id":"chat-fixture","model":"fixture","choices":[{"message":{"role":"assistant","content":"[]"},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"completion_tokens":2}}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val model = Model(modelId = modelId, abilities = listOf(ModelAbility.REASONING))
        val run = LifeRun("reasoning-test", "role", "day", request.mode.name, 0, 0, 10000)
        val envelope = request.providerEnvelope(model, run)
        OpenAIProvider(client).generateText(ProviderSetting.OpenAI(baseUrl = "https://relay.example.invalid/v1",
            apiKey = "synthetic-only", useResponseApi = responses), envelope.messages, envelope.params)
        return Json.parseToJsonElement(captured!!).jsonObject
    }

    @Test fun defaultsOmitEffortAcrossEveryBackgroundModeApiAndUnknownFutureModel() = runBlocking {
        val state = LifeState("role")
        for (mode in modes) for (responses in listOf(false, true))
            for (model in listOf("zai-org/GLM-5.3-Flash", "future-vendor/unknown-reasoner")) {
                val request = LifeRequests.build(mode, "main", "fast", "persona", state, 100,
                    selectedEvidence = if (mode == LifeMode.FAST_JOINT) "explicit candidate evidence" else "")
                assertEquals("AUTO", request.reasoningLevel)
                val body = wire(request, responses, model)
                assertNull("$mode/$responses/$model", body["reasoning_effort"])
                assertNull("$mode/$responses/$model", body["reasoning"]?.jsonObject?.get("effort"))
                assertFalse(body.toString().contains("\"none\""))
            }
        val diagnostic = LifeRequest(LifeMode.FAST_DAY, "fast", "diagnostic", "LINCHUAN_OK", 128)
        assertEquals(ReasoningLevel.AUTO, diagnostic.providerEnvelope(Model(), LifeRun("diagnostic", "role", "day", "FAST_DAY", 0, 0, 1000,
            purpose = "DIAGNOSTIC")).params.reasoningLevel)
    }

    @Test fun independentExplicitSettingsUseOfficialProviderAdapters() = runBlocking {
        val state = LifeState("role", configuration = LifeConfiguration(mainReasoningLevel = "HIGH", fastReasoningLevel = "LOW"))
        for (mode in modes) {
            val request = LifeRequests.build(mode, "main", "fast", "persona", state, 100,
                selectedEvidence = if (mode == LifeMode.FAST_JOINT) "candidate" else "")
            val effort = if (mode.name.startsWith("FAST_")) "low" else "high"
            assertEquals(effort, wire(request, false, "future-vendor/reasoner")["reasoning_effort"]?.jsonPrimitive?.content)
            assertEquals(effort, wire(request, true, "future-vendor/reasoner")["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.content)
        }
    }

    @Test fun http400ReasoningRejectionKeepsMetadataAndNeverRetriesOrLeaksBody() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(400).message("Bad Request")
                .header("x-request-id", "relay-fixture-id")
                .body("""{"error":{"message":"reasoning effort none is not supported; supported: minimal, low, medium, high, xhigh, max"},"private_echo":"PRIVATE_PROVIDER_DETAIL"}""".toResponseBody()).build()
        }.build()
        val request = LifeRequest(LifeMode.FAST_DAY, "fast", "short", "diagnostic", 128)
        val model = Model(modelId = "future-vendor/reasoner", abilities = listOf(ModelAbility.REASONING))
        val envelope = request.providerEnvelope(model, LifeRun("test", "role", "day", "FAST_DAY", 0, 0, 1000))
        try {
            withRetry(RetryPolicy.NETWORK.copy(initialDelay = kotlin.time.Duration.ZERO)) {
                OpenAIProvider(client).generateText(ProviderSetting.OpenAI(baseUrl = "https://relay.example.invalid/v1", apiKey = "synthetic"),
                    envelope.messages, envelope.params)
            }
            fail("Expected typed rejection")
        } catch (error: ProviderHttpException) {
            assertEquals(400, error.statusCode)
            assertEquals("relay-fixture-id", error.requestId)
            assertEquals(ProviderRejection.REASONING_REJECTED, error.rejection)
            assertFalse(error.message.orEmpty().contains("PRIVATE_PROVIDER_DETAIL"))
        }
        assertEquals(1, calls)
    }

    @Test fun parameterAuthRateAndProviderErrorsStayDistinct() {
        val headers = Headers.Builder().build()
        mapOf(400 to ProviderRejection.HTTP_BAD_REQUEST, 401 to ProviderRejection.HTTP_UNAUTHORIZED,
            403 to ProviderRejection.HTTP_FORBIDDEN, 429 to ProviderRejection.HTTP_RATE_LIMIT,
            500 to ProviderRejection.HTTP_PROVIDER_FAILURE).forEach { (status, expected) ->
            assertEquals(expected, ProviderHttpException.from(status, headers, "fixture error", true).rejection)
            assertFalse(RetryPolicy.NETWORK.retryOn(ProviderHttpException.from(status, headers, "fixture error", true)))
        }
    }
}
