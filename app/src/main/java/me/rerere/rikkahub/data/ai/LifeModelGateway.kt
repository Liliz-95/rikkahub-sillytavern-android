package me.rerere.rikkahub.data.ai

import cn.linchuan.life.*
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import me.rerere.ai.provider.ProviderHttpException

/** No ChatService, Conversation, MCP, device tools or chat history enter this gateway. */
class LifeModelGateway(private val providers: ProviderManager, private val repository: LifeRepository,
    private val usageRecorder: UsageRecorder) {
    suspend fun execute(settings: Settings, request: LifeRequest, run: LifeRun,
        dailyCalls: Int, dailyTokens: Int, decodeOutput: suspend (String) -> LifeModelResult): Boolean {
        require(request.mode != LifeMode.FRONT_CHAT && request.mode.name == run.mode)
        require(request.tools.isEmpty())
        val audit = run.copy(modelId = request.modelId, inputBytes = request.system.toByteArray().size + request.context.toByteArray().size,
            outputLimit = request.maxOutputTokens, createdAt = System.currentTimeMillis())
        val model = settings.findModelById(Uuid.parse(request.modelId))
        val provider = model?.findProvider(settings.providers)
        if (model == null || provider == null || !provider.enabled) {
            repository.rejectRun(audit, "CONFIG_INVALID")
            return false
        }
        // UTF-8 byte count is a conservative input-token reservation, not an optimistic estimate.
        val reserved = request.system.toByteArray(Charsets.UTF_8).size +
            request.context.toByteArray(Charsets.UTF_8).size + request.maxOutputTokens + 512
        require(run.reservedTokens >= reserved)
        val prepared = audit.copy(modelName = model.modelId, providerId = provider.id.toString())
        if (!repository.reserve(prepared, dailyCalls, dailyTokens)) {
            repository.rejectRun(prepared, "BUDGET_OR_STATE_REJECTED")
            return false
        }
        // No automatic retry: a network timeout can still have consumed provider budget.
        val source = if (run.mode.startsWith("FAST_")) UsageSource.LIFE_FAST else UsageSource.LIFE_MAIN
        var stage = "NETWORK"
        try {
            val envelope = request.providerEnvelope(model, run)
            repository.startRun(run.id, model.id.toString(), model.modelId, provider.id.toString(),
                request.system.toByteArray(Charsets.UTF_8).size + request.context.toByteArray(Charsets.UTF_8).size, request.maxOutputTokens,
                envelope.params.reasoningLevel.name)
            val result = withTimeout(150000) { usageRecorder.wrap(providers.getProviderByType(provider),
                UsageTag(source, Uuid.parse(run.roleId))).generateText(
                providerSetting = provider,
                messages = envelope.messages, params = envelope.params
            ) }
            val usage = result.usage
            val actual = usage?.let { it.promptTokens.toLong() + it.completionTokens }?.takeIf { it > 0 }
                ?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: run.reservedTokens
            repository.receiveRun(run.id, result.requestId, usage?.promptTokens, usage?.completionTokens,
                result.id.takeIf { it.isNotBlank() }, result.model.takeIf { it.isNotBlank() }, result.finishReason, result.httpStatus)
            stage = "OUTPUT_VALIDATION"
            val output = decodeOutput(result.message.toText())
            stage = "COMMIT"
            return repository.complete(run.id, actual, output.events, output.monthlySummary, output.opportunities,
                output.evaluation, output.jointItems, output.jointResults, output.jointThroughSequence, output.voiceText,
                output.worldCommands, output.worldBindings, output.deliveries, output.followUpProposals, output.followUpDecisions, output.followUpResponses, output.photoDecisions, output.webSearches)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) {
                val code = if (cancelled is TimeoutCancellationException) "REQUEST_TIMEOUT" else "CANCELLED"
                repository.failRun(run.id, code, "阶段=$stage；请求超时或协程被取消，未自动重试；已知用量保留，未知用量继续占用预留。")
            }
            if (cancelled is TimeoutCancellationException) throw java.net.SocketTimeoutException("Life request deadline exceeded")
            throw cancelled
        } catch (error: Exception) {
            // Provider/JSON exception messages may contain response text, hidden results or credentials.
            if (error is ProviderHttpException) {
                repository.failRun(run.id, error.rejection.name, "阶段=$stage；HTTP=${error.statusCode}；${error.rejection.detail}",
                    httpStatus = error.statusCode, requestId = error.requestId)
                throw error
            }
            val code = if (error is java.io.InterruptedIOException) "REQUEST_TIMEOUT" else if (stage == "NETWORK") "REQUEST_FAILED" else if (stage == "OUTPUT_VALIDATION") "OUTPUT_INVALID" else "COMMIT_REJECTED"
            val kind = error.javaClass.simpleName.filter { it.isLetterOrDigit() }.take(60)
            val nativeReason = error.message?.takeIf { it.matches(Regex("LIFE_[A-Z_]{1,60}")) }.orEmpty()
            repository.failRun(run.id, code, "阶段=$stage；异常类型=$kind；校验=$nativeReason；未自动重试。未记录原始响应或密钥。")
            throw error
        }
    }
}
