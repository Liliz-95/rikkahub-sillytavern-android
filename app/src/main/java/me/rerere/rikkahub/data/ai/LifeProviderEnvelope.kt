package me.rerere.rikkahub.data.ai

import cn.linchuan.life.LifeRequest
import cn.linchuan.life.LifeRun
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import java.security.MessageDigest
import me.rerere.ai.core.ReasoningLevel

internal data class LifeProviderEnvelope(val messages: List<UIMessage>, val params: TextGenerationParams)

internal fun lifeCorrelationId(id: String): String = MessageDigest.getInstance("SHA-256")
    .digest(id.toByteArray()).joinToString("") { "%02x".format(it) }

internal fun LifeRequest.providerEnvelope(model: Model, run: LifeRun) = LifeProviderEnvelope(
    messages = listOf(UIMessage.system(system), UIMessage.user(context)),
    params = TextGenerationParams(model = model.copy(tools = emptySet(), customBodies = emptyList()),
        maxTokens = maxOutputTokens, tools = emptyList(),
        // Reuse the official enum and each Provider's adapter. AUTO omits OpenAI reasoning_effort;
        // ModelAbility.REASONING is not a supported-effort list, so never infer "none" or "minimal".
        reasoningLevel = ReasoningLevel.valueOf(reasoningLevel),
        customHeaders = model.customHeaders.filterNot { it.name.equals("X-Linchuan-Run-ID", true) } +
            CustomHeader("X-Linchuan-Run-ID", lifeCorrelationId(run.id)), customBody = emptyList(),
        sessionId = "life:${run.roleId}:${run.mode}" + if (run.purpose == "DIAGNOSTIC") ":test" else "")
)
