package me.rerere.rikkahub.data.ai

import cn.linchuan.life.*
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import kotlin.uuid.Uuid

/** No ChatService, Conversation, MCP, device tools or chat history enter this gateway. */
class LifeModelGateway(private val providers: ProviderManager, private val repository: LifeRepository,
    private val usageRecorder: UsageRecorder) {
    suspend fun execute(settings: Settings, request: LifeRequest, run: LifeRun,
        dailyCalls: Int, dailyTokens: Int, decodeOutput: suspend (String) -> LifeModelResult): Boolean {
        require(request.mode != LifeMode.FRONT_CHAT && request.mode.name == run.mode)
        require(request.tools.isEmpty())
        val model = settings.findModelById(Uuid.parse(request.modelId))
            ?: error("生活模型未配置")
        val provider = model.findProvider(settings.providers) ?: error("生活模型提供商未配置")
        require(provider.enabled) { "生活模型提供商已停用" }
        // UTF-8 byte count is a conservative input-token reservation, not an optimistic estimate.
        val reserved = request.system.toByteArray(Charsets.UTF_8).size +
            request.context.toByteArray(Charsets.UTF_8).size + request.maxOutputTokens + 512
        require(run.reservedTokens >= reserved)
        if (!repository.reserve(run, dailyCalls, dailyTokens)) return false
        // No automatic retry: a network timeout can still have consumed provider budget.
        val source = if (run.mode.startsWith("FAST_")) UsageSource.LIFE_FAST else UsageSource.LIFE_MAIN
        val result = usageRecorder.wrap(providers.getProviderByType(provider),
            UsageTag(source, Uuid.parse(run.roleId))).generateText(
            providerSetting = provider,
            messages = listOf(UIMessage.system(request.system), UIMessage.user(request.context)),
            params = TextGenerationParams(model = model.copy(tools = emptySet()),
                maxTokens = request.maxOutputTokens, tools = emptyList(),
                customHeaders = model.customHeaders, customBody = emptyList(),
                sessionId = "life:${run.roleId}:${run.mode}")
        )
        val usage = result.usage
        val actual = usage?.let { it.promptTokens + it.completionTokens }?.takeIf { it > 0 } ?: run.reservedTokens
        val output = decodeOutput(result.message.toText())
        return repository.complete(run.id, actual, output.events, output.monthlySummary, output.opportunities,
            output.evaluation, output.jointItems, output.jointResults, output.jointThroughSequence, output.voiceText)
    }
}
