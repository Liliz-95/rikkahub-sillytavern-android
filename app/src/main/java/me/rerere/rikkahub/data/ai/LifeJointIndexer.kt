package me.rerere.rikkahub.data.ai

import android.content.Context
import androidx.work.*
import cn.linchuan.life.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import org.koin.core.context.GlobalContext
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

/** A durable projection of visible messages, independent of ChatService's lossy UI event bus. */
class LifeJointIndexer(private val context: Context) {
    suspend fun reconcile(roleId: String) {
        val conversations = GlobalContext.get().get<ConversationRepository>()
        val live = conversations.getConversationsOfAssistant(Uuid.parse(roleId)).first()
        val ids = live.map { it.id.toString() }.toSet()
        val repository = LifeRepository(LifeDatabase.get(context))
        val state = repository.states.first().find { it.roleId == roleId } ?: return
        state.joint.windows.filter { it.id !in ids }.forEach { window ->
            repository.change(roleId) { it.copy(joint = JointEngine.index(it.joint, window.id, emptyList(), System.currentTimeMillis())) }
        }
        live.forEach { row -> conversations.getConversationById(row.id)?.let { index(it, baseline = true) } }
    }
    suspend fun index(conversation: Conversation, baseline: Boolean = false) {
        val repository = LifeRepository(LifeDatabase.get(context))
        val role = conversation.assistantId.toString()
        val state = repository.states.first().find { it.roleId == role } ?: return
        // Chat commit is authoritative. This projection is rebuilt on startup/reconciliation too.
        val dao = LifeDatabase.get(context).dao()
        conversation.currentMessages.filter { it.role == MessageRole.USER }.forEach { message ->
            message.annotations.filterIsInstance<me.rerere.ai.ui.UIMessageAnnotation.LifeVoiceQuote>()
                .filter { it.roleId == role }.forEach { quote ->
                    if (dao.voice(quote.voiceId) != null) dao.putVoiceReference(LifeVoiceReference(message.id.toString(),
                        conversation.id.toString(), quote.voiceId, role, quote.text, quote.sentAt))
                }
        }
        val visible = conversation.currentMessages.filter {
            !it.isContextCheckpoint && !it.isSynthetic && it.toText().isNotBlank() &&
                (it.role == MessageRole.USER || (it.role == MessageRole.ASSISTANT && it.finishedAt != null))
        }.map { JointMessage(it.id.toString(), it.role.name, it.toText()) }
        val changed = repository.change(role) {
            it.copy(joint = JointEngine.index(it.joint, conversation.id.toString(), visible, System.currentTimeMillis(), baseline))
        }
        schedule(context, changed)
    }

    companion object {
        fun schedule(context: Context, state: LifeState, manual: Boolean = false) {
            val pendingSince = state.joint.pendingSince ?: return
            if (!state.enabled || state.joint.candidates.none { it.revision != it.settledRevision }) return
            val now = System.currentTimeMillis()
            val at = if (manual || JointEngine.due(state.joint, now)) now else pendingSince + state.joint.intervalMillis
            val request = OneTimeWorkRequestBuilder<LifeJointWorker>()
                .setInputData(workDataOf("role" to state.roleId, "epoch" to state.epoch, "manual" to manual))
                .setInitialDelay((at - now).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .addTag("life:${state.roleId}").build()
            // One delayed batch, accelerated by a separate unique immediate batch when the count threshold is hit.
            val bucket = if (at <= now) "now:${state.joint.sequence}" else "after:${state.joint.pendingSince}"
            WorkManager.getInstance(context).enqueueUniqueWork("life-joint:${state.roleId}:${state.epoch}:$bucket", ExistingWorkPolicy.KEEP, request)
        }
    }
}

class LifeJointWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val role = inputData.getString("role") ?: return Result.failure()
        val repository = LifeRepository(LifeDatabase.get(applicationContext))
        try {
            var state = repository.states.first().find { it.roleId == role } ?: return Result.success()
            if (!state.enabled || state.epoch != inputData.getLong("epoch", -1)) return Result.success()
            if (!inputData.getBoolean("manual", false) && !JointEngine.due(state.joint, System.currentTimeMillis())) return Result.success()
            // Re-read each involved window before dispatch so missed post-commit hooks and edits/deletes cannot send stale snippets.
            LifeJointIndexer(applicationContext).reconcile(role)
            val conversations = GlobalContext.get().get<ConversationRepository>()
            state.joint.candidates.filter { it.revision != it.settledRevision }.map { it.windowId }.distinct().forEach { window ->
                val conversation = conversations.getConversationById(Uuid.parse(window))
                if (conversation != null && conversation.assistantId.toString() == role) LifeJointIndexer(applicationContext).index(conversation)
                else repository.change(role) { it.copy(joint = JointEngine.index(it.joint, window, emptyList(), System.currentTimeMillis())) }
            }
            state = repository.states.first().first { it.roleId == role }
            val batch = JointEngine.batch(state.joint, state.configuration.maxContextChars - 500)
            if (batch.isEmpty()) return Result.failure() // Oversize evidence is retained for explicit budget adjustment.
            val evidence = Json.encodeToString(batch) + "\n事项状态：" + Json.encodeToString(state.joint.items.filter { item -> batch.any { it.itemId == item.id } })
            val settings = GlobalContext.get().get<SettingsStore>().settingsFlow.first()
            val config = state.configuration
            val request = LifeRequests.build(LifeMode.FAST_JOINT, config.mainModelId, config.fastModelId, "", state,
                System.currentTimeMillis(), evidence, config.maxContextChars, config.maxOutputTokens).let {
                it.copy(system = it.system + "\n只返回JSON数组，每项{candidateId,revision,itemVersion,tag:PENDING/MENTIONED/DISCUSSING/COMPLETE,progress,evidenceIds:[],sufficient}。只能引用所给可见消息ID；证据不足时sufficient=false且不改变状态。关键词命中不等于同意。COMPLETE仅指沟通完成，不代表执行交易。版本须原样返回。")
            }
            val key = MessageDigest.getInstance("SHA-256").digest(evidence.toByteArray()).joinToString("") { "%02x".format(it) }
            val now = System.currentTimeMillis()
            val day = Instant.ofEpochMilli(now).atZone(ZoneId.of(config.zoneId)).toLocalDate().toString()
            val reserved = request.system.toByteArray().size + request.context.toByteArray().size + request.maxOutputTokens + 512
            val run = LifeRun("$role:${state.epoch}:FAST_JOINT:$key" + if (inputData.getBoolean("manual", false)) ":$id" else "", role, day, LifeMode.FAST_JOINT.name,
                state.epoch, state.configVersion, reserved)
            LifeModelGateway(GlobalContext.get().get<ProviderManager>(org.koin.core.qualifier.named("lifeProviders")), repository, GlobalContext.get().get<UsageRecorder>())
                .execute(settings, request, run, config.fastDailyCalls, config.fastDailyTokens) { output ->
                    val results = Json.decodeFromString<List<JointClassification>>(output.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim())
                    require(results.size == batch.size && results.map { it.candidateId }.toSet() == batch.map { it.id }.toSet())
                    LifeModelResult(jointResults = results, jointThroughSequence = state.joint.sequence)
                }
            return Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Pending candidates/cursor remain durable; uncertain billable requests are never automatically replayed.
            return Result.failure()
        }
    }
}
