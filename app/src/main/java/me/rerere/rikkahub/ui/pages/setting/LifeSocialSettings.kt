package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import cn.linchuan.life.*
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.ai.LifeJointIndexer
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.tts.provider.TTSProviderSetting

@Composable
fun LifeSocialSettings(roleId: String, configuration: LifeConfiguration) {
    val context = LocalContext.current
    val repository = remember { LifeRepository(LifeDatabase.get(context)) }
    val flow = remember(roleId) { repository.social(roleId) }
    val social by flow.collectAsState(LifeSocialOverview())
    val scope = rememberCoroutineScope()
    var error by remember(roleId) { mutableStateOf<String?>(null) }
    var background by remember(roleId, configuration) { mutableStateOf(configuration.sharedBackgroundScope) }
    var enabled by remember(roleId, configuration) { mutableStateOf(configuration.sharedBackgroundEnabled) }
    var coLocated by remember(roleId, configuration) { mutableStateOf(configuration.sharedBackgroundCoLocated) }
    var merge by remember(roleId, configuration) { mutableStateOf(configuration.reflectMergeMinutes.toString()) }
    var batch by remember(roleId, social.batchMessages) { mutableStateOf(social.batchMessages.toString()) }
    var interval by remember(roleId, social.intervalMillis) { mutableStateOf((social.intervalMillis / 60000).toString()) }
    val providers = LocalSettings.current.ttsProviders.filterIsInstance<TTSProviderSetting.ElevenLabs>()
    var voiceEnabled by remember(roleId, configuration) { mutableStateOf(configuration.voiceEnabled) }
    var voiceProvider by remember(roleId, configuration) { mutableStateOf(configuration.voiceProviderId) }
    var voiceBudget by remember(roleId, configuration) { mutableStateOf(configuration.voiceDailyCharacters.toString()) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("主观状态 v${social.subjective.version}：心情 ${social.subjective.mood ?: "未设定"} / 亲密度 ${social.subjective.intimacy ?: "未设定"}")
        Text("由主模型主观评价，不因离线或拒绝扣分。待评价 ${social.subjective.pending.size} 项。")
        social.subjective.preferences.forEach { Text("${it.description}（v${it.version}）：${it.reason}") }
        social.subjective.evaluations.takeLast(5).reversed().forEach { Text("评价 ${it.evaluatedAt}：${it.reason}") }
        OutlinedTextField(merge, { merge = it }, label = { Text("反思与行动合并阈值（分钟）") })
        OutlinedTextField(batch, { batch = it }, label = { Text("共同事项新消息阈值") })
        OutlinedTextField(interval, { interval = it }, label = { Text("共同事项等待时间（分钟）") })
        Text("共同事项候选 ${social.pendingCandidates}；全局消息序号 ${social.sequence}，已处理游标 ${social.cursor}。超过上下文预算的证据会保留，请调整预算后手动刷新。")
        TextButton(onClick = {
            scope.launch { runCatching {
                val state = repository.change(roleId) { it }
                LifeJointIndexer.schedule(context, state, manual = true)
            }.onFailure { error = "未能提交刷新" } }
        }) { Text("立即刷新共同事项（消耗快速模型预算）") }
        social.items.sortedByDescending { it.createdAt }.forEach { item ->
            var keywords by remember(item.id, item.version) { mutableStateOf(item.keywords.joinToString("，")) }
            Text("${item.kind}：${item.summary}\n意愿：${item.ownWish}\n${item.progress}\n到期：${item.expiresAt}；未答复：${item.fallback}")
            Row {
                JointTag.entries.forEach { tag ->
                    val label = when (tag) { JointTag.PENDING -> "待提及"; JointTag.MENTIONED -> "已提及"; JointTag.DISCUSSING -> "讨论中"; JointTag.COMPLETE -> "已完成" }
                    FilterChip(selected = item.tag == tag, onClick = {
                        scope.launch { runCatching {
                            repository.change(roleId) { it.copy(joint = JointEngine.put(it.joint, item.copy(tag = tag), item.version)) }
                        }.onFailure { error = "事项已更新，请重新选择" } }
                    }, label = { Text(label) })
                }
            }
            OutlinedTextField(keywords, { keywords = it }, label = { Text("关键词（任一命中，逗号分隔）") })
            TextButton(onClick = {
                scope.launch { runCatching {
                    repository.change(roleId) { it.copy(joint = JointEngine.put(it.joint,
                        item.copy(keywords = keywords.split(',', '，').map(String::trim).filter(String::isNotEmpty)), item.version)) }
                }.onFailure { error = "关键词未保存：${it.message}" } }
            }) { Text("保存关键词") }
        }
        Text("共同背景仅限你明确授权的模拟范围。停止会取消尚未完成的共同背景活动，不代表任何真实行为或新提议的同意。")
        OutlinedTextField(background, { background = it }, label = { Text("允许的虚拟共同背景范围") })
        Row { Checkbox(enabled, { enabled = it }); Text("允许上述虚拟共同背景") }
        Row { Checkbox(coLocated, { coLocated = it }); Text("明确设定虚构同地；异地时取消（不读取真实定位）") }
        TextButton(onClick = {
            scope.launch { runCatching {
                repository.change(roleId) { state ->
                    val updated = LifeTaskClock.configure(state, state.configuration.copy(reflectMergeMinutes = merge.toInt(),
                        sharedBackgroundEnabled = enabled, sharedBackgroundScope = background, sharedBackgroundCoLocated = coLocated))
                    updated.copy(events = updated.events.map { event ->
                        if ((!enabled || background != state.configuration.sharedBackgroundScope) && event.sharedBackground &&
                            event.status in setOf(EventStatus.PLANNED, EventStatus.RUNNING)) event.copy(status = EventStatus.CANCELLED) else event
                    }, joint = updated.joint.copy(batchMessages = batch.toInt(), intervalMillis = interval.toLong() * 60000))
                }
            }.onSuccess { error = null }.onFailure { error = "保存失败：${it.message}" } }
        }) { Text("保存评价与共同背景设置") }
        Text("独立语音信箱：仅在已有主模型行动窗口自主留言，静默保存，不通知、不播放、不注入聊天。失败不伪造音频。")
        Row { Checkbox(voiceEnabled, { voiceEnabled = it }); Text("允许生成模拟语音留言") }
        providers.forEach { provider ->
            FilterChip(selected = voiceProvider == provider.id.toString(), onClick = { voiceProvider = provider.id.toString() }, label = { Text(provider.name) })
        }
        if (providers.isEmpty()) Text("请先在语音设置中配置ElevenLabs提供商。")
        OutlinedTextField(voiceBudget, { voiceBudget = it }, label = { Text("每日语音字符预算（独立于模型Token）") })
        TextButton(onClick = {
            scope.launch { runCatching {
                repository.change(roleId) { LifeTaskClock.configure(it, it.configuration.copy(voiceEnabled = voiceEnabled,
                    voiceProviderId = voiceProvider, voiceDailyCharacters = voiceBudget.toInt())) }
            }.onSuccess { error = null }.onFailure { error = "语音设置未保存：${it.message}" } }
        }) { Text("保存语音开关与预算") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
