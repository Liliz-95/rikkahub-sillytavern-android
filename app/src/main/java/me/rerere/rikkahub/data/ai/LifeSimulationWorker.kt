package me.rerere.rikkahub.data.ai

import android.content.Context
import androidx.work.*
import cn.linchuan.life.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.data.datastore.SettingsStore
import org.koin.core.context.GlobalContext
import java.util.concurrent.TimeUnit

@Serializable
private data class PlannedLifeActivity(val title: String, val startsAt: Long, val endsAt: Long)

/** Finite scheduled model windows. This never runs a foreground chat or any real-world tool. */
class LifeSimulationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val roleId = inputData.getString("role") ?: return Result.failure()
        val repository = LifeRepository(LifeDatabase.get(applicationContext))
        val now = System.currentTimeMillis()
        val state = repository.advanceAll(now).find { it.roleId == roleId } ?: return Result.success()
        try {
            if (!state.enabled || state.epoch != inputData.getLong("epoch", -1)) return Result.success()
            val scheduled = inputData.getLong("scheduled", 0)
            val mode = LifeMode.valueOf(inputData.getString("mode") ?: return Result.failure())
            require(mode in setOf(LifeMode.FAST_DAY, LifeMode.FAST_WEEK, LifeMode.FAST_MONTH, LifeMode.MAIN_ACTION))
            // Delayed action windows are skipped, never replayed in a burst after reboot/Doze.
            if (now < scheduled || now - scheduled > TimeUnit.HOURS.toMillis(1)) return Result.success()
            if (mode == LifeMode.MAIN_ACTION && state.events.any {
                it.status == EventStatus.RUNNING && it.startsAt <= now && now < it.endsAt
            }) return Result.success()
            val settings = GlobalContext.get().get<SettingsStore>().settingsFlow.first()
            val assistant = settings.assistants.find { it.id.toString() == roleId } ?: return Result.success()
            val config = state.configuration
            if (config.mainModelId.isBlank() || config.fastModelId.isBlank()) return Result.success()
            val request = LifeRequests.build(mode, config.mainModelId, config.fastModelId, assistant.systemPrompt,
                state, now, maxContextChars = config.maxContextChars, maxOutputTokens = config.maxOutputTokens)
            val contract = "\n只返回 JSON 数组，每项为 title、startsAt、endsAt（UTC毫秒）。最多16项，只能安排未来事件，不能覆盖已有承诺。可以返回空数组。不填写情绪、未来结果或真实位置。不执行购物、设备操作或健康读取。"
            val bounded = request.copy(system = request.system + contract)
            val reserved = bounded.system.toByteArray().size + bounded.context.toByteArray().size + bounded.maxOutputTokens + 512
            val runId = "$roleId:${state.epoch}:${mode.name}:$scheduled"
            val run = LifeRun(runId, roleId, inputData.getString("day").orEmpty(), mode.name,
                state.epoch, state.configVersion, reserved)
            val fast = mode.name.startsWith("FAST_")
            LifeModelGateway(GlobalContext.get().get<ProviderManager>(), repository).execute(settings, bounded, run,
                if (fast) config.fastDailyCalls else config.mainDailyCalls,
                if (fast) config.fastDailyTokens else config.mainDailyTokens) { output ->
                val raw = output.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                val activities = Json.decodeFromString<List<PlannedLifeActivity>>(raw)
                require(activities.size <= 16)
                activities.mapIndexed { index, activity ->
                    require(activity.title.isNotBlank() && activity.title.length <= 200)
                    require(activity.startsAt >= now && activity.endsAt > activity.startsAt)
                    require(activity.endsAt - now <= TimeUnit.DAYS.toMillis(32))
                    require(state.events.none { it.status != EventStatus.CANCELLED &&
                        activity.startsAt < it.endsAt && activity.endsAt > it.startsAt })
                    LifeEvent("$runId:$index", roleId, activity.title, activity.startsAt, activity.endsAt)
                }.also { events ->
                    val ordered = events.sortedBy { it.startsAt }
                    require(ordered.zipWithNext().all { (a, b) -> a.endsAt <= b.startsAt })
                }
            }
            LifeWorker.recover(applicationContext)
            return Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Reservation remains charged when outcome/billing is uncertain. No automatic model retry.
            return Result.failure()
        } finally {
            runCatching {
                repository.states.first().find { it.roleId == roleId }?.let { LifeSimulationScheduler.schedule(applicationContext, it) }
            }
        }
    }
}

object LifeSimulationScheduler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun recover(context: Context) {
        scope.launch {
            runCatching { LifeRepository(LifeDatabase.get(context)).states.first().forEach { schedule(context, it) } }
        }
    }
    fun schedule(context: Context, state: LifeState) {
        if (!state.enabled) return
        val now = System.currentTimeMillis()
        val slot = LifeTaskClock.next(now, state.configuration.zoneId)
        val work = OneTimeWorkRequestBuilder<LifeSimulationWorker>()
            .setInputData(workDataOf("role" to state.roleId, "epoch" to state.epoch, "mode" to slot.mode.name,
                "scheduled" to slot.at, "day" to slot.day))
            .setInitialDelay(slot.at - now, TimeUnit.MILLISECONDS)
            .addTag("life:${state.roleId}").build()
        WorkManager.getInstance(context).enqueueUniqueWork("life-model:${slot.runId(state.roleId, state.epoch)}",
            ExistingWorkPolicy.KEEP, work)
    }
}
