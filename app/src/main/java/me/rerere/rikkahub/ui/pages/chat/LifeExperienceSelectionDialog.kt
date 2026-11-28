package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cn.linchuan.life.*
import kotlinx.coroutines.launch
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.ai.LifeSimulationScheduler
import me.rerere.rikkahub.data.model.Conversation
import java.security.MessageDigest
import kotlin.uuid.Uuid

@Composable
fun LifeExperienceSelectionDialog(conversation: Conversation, initialMessageId: Uuid, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages = conversation.currentMessages.filter {
        it.role in setOf(MessageRole.USER, MessageRole.ASSISTANT) && !it.isContextCheckpoint && it.toText().isNotBlank()
    }
    val initial = (messages.indexOfFirst { it.id == initialMessageId }.coerceAtLeast(0) + 1).toString()
    var start by remember { mutableStateOf(initial) }
    var end by remember { mutableStateOf(initial) }
    var immediate by remember { mutableStateOf(true) }
    var reconsider by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val first = start.toIntOrNull()?.minus(1)
    val last = end.toIntOrNull()?.minus(1)
    val selected = if (first != null && last != null && first >= 0 && last >= first && last < messages.size)
        messages.subList(first, last + 1) else emptyList()
    val evidence = selected.joinToString("\n\n") { "[${it.role}] id=${it.id}\n${it.toText()}" }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("评价这段经历") }, text = {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("仅发送下面选定的可见文字，不发送思考、工具结果、图片或其他窗口内容。共${messages.size}条可选消息。")
            OutlinedTextField(start, { start = it }, label = { Text("起始消息序号") })
            OutlinedTextField(end, { end = it }, label = { Text("结束消息序号") })
            Row { Checkbox(immediate, { immediate = it }); Text("立即评价（消耗主模型预算）；取消则排入下一行动窗口") }
            Row { Checkbox(reconsider, { reconsider = it }); Text("明确重新评价同一段经历") }
            Text("实际发送范围：${selected.size}条，${evidence.length}字")
            Text(evidence.ifBlank { "请选择有效范围" })
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(enabled = !saving && selected.isNotEmpty(), onClick = {
            saving = true
            scope.launch {
                runCatching {
                    val repository = LifeRepository(LifeDatabase.get(context))
                    val now = System.currentTimeMillis()
                    val hash = MessageDigest.getInstance("SHA-256").digest(evidence.toByteArray()).joinToString("") { "%02x".format(it) }
                    val key = "chat:${conversation.id}:$hash" + if (reconsider) ":reconsider:${Uuid.random()}" else ""
                    val request = ExperienceRequest(key, key, evidence, createdAt = now, reconsideration = reconsider, deferred = !immediate)
                    val state = repository.change(conversation.assistantId.toString()) {
                        require(it.enabled) { "请先在模拟生活中启用此角色并配置主模型" }
                        require(evidence.length + 2500 <= it.configuration.maxContextChars) { "所选片段超过上下文预算，请缩小范围或提高预算" }
                        require(it.configuration.mainModelId.isNotBlank()) { "请先配置生活主模型" }
                        LifeExperience.enqueue(it, request, now)
                    }
                    if (immediate && state.subjective.pending.any { it.id == request.id }) LifeSimulationScheduler.reflectNow(context, state, request)
                }.onSuccess { onDismiss() }.onFailure { error = it.message ?: "未能保存评价请求" }
                saving = false
            }
        }) { Text(if (immediate) "确认并评价" else "确认排队") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
