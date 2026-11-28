package me.rerere.rikkahub.data.ai

import android.content.Context
import androidx.work.*
import cn.linchuan.life.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.data.datastore.SettingsStore
import org.koin.core.context.GlobalContext
import java.time.Instant
import java.time.ZoneId

/** Explicit user diagnostic only; never writes plans, rolls, memories, mood, opportunities or chat. */
class LifeDiagnosticWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        try {
            val role = inputData.getString("role") ?: return Result.failure()
            val repository = LifeRepository(LifeDatabase.get(applicationContext))
            val state = repository.states.first().find { it.roleId == role } ?: return Result.failure()
            if (!state.enabled || state.epoch != inputData.getLong("epoch", -1)) return Result.success()
            val config = state.configuration
            val now = System.currentTimeMillis()
            val request = LifeRequest(LifeMode.FAST_DAY, config.fastModelId,
                "这是独立后台连通性诊断。不要调用工具或规划日程，只返回 LINCHUAN_OK。", "请返回 LINCHUAN_OK。", 128,
                reasoningLevel = config.fastReasoningLevel)
            val reserved = request.system.toByteArray().size + request.context.toByteArray().size + request.maxOutputTokens + 512
            val day = Instant.ofEpochMilli(now).atZone(ZoneId.of(config.zoneId)).toLocalDate().toString()
            val run = LifeRun("$role:${state.epoch}:diagnostic:$id", role, day, LifeMode.FAST_DAY.name,
                state.epoch, state.configVersion, reserved, purpose = "DIAGNOSTIC")
            val settings = GlobalContext.get().get<SettingsStore>().settingsFlow.first()
            val result = LifeModelGateway(GlobalContext.get().get<ProviderManager>(org.koin.core.qualifier.named("lifeProviders")), repository, GlobalContext.get().get<UsageRecorder>(), { "；WorkerStopReason="+stopReason+"；已停止="+isStopped })
                .execute(settings, request, run, config.fastDailyCalls, config.fastDailyTokens) { text ->
                    require(text.trim() == "LINCHUAN_OK") { "Diagnostic response did not match contract" }
                    LifeModelResult()
                }
            return if (result) Result.success() else Result.failure()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return Result.failure() }
    }

    companion object {
        fun enqueue(context: Context, state: LifeState) {
            require(state.enabled && state.configuration.fastModelId.isNotBlank())
            val work = OneTimeWorkRequestBuilder<LifeDiagnosticWorker>()
                .setInputData(workDataOf("role" to state.roleId, "epoch" to state.epoch))
                .addTag("life:${state.roleId}").build()
            WorkManager.getInstance(context).enqueueUniqueWork("life-diagnostic:${state.roleId}:${state.epoch}", ExistingWorkPolicy.KEEP, work)
        }
    }
}
