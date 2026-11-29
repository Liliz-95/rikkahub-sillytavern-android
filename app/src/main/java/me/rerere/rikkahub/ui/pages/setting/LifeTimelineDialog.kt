package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import cn.linchuan.life.*
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import me.rerere.ai.core.ReasoningLevel
import me.rerere.rikkahub.ui.components.ai.ReasoningButton

@Composable
fun LifeTimelineDialog(roles: List<Pair<String, String>>, models: List<Pair<String, String>>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val repository = remember { LifeRepository(LifeDatabase.get(context)) }
    val states by repository.overviews.collectAsState(initial = emptyList())
    var selected by remember { mutableStateOf(roles.firstOrNull()?.first) }
    var error by remember { mutableStateOf<String?>(null) }
    var recoveryFeedback by remember { mutableStateOf<String?>(null) }
    var retryParent by remember(selected) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val state = states.find { it.roleId == selected }
    val runFlow = remember(selected) { repository.runs(selected.orEmpty()) }
    val runs by runFlow.collectAsState(initial = emptyList())
    var showConfiguration by remember { mutableStateOf(false) }
    var showMaps by remember { mutableStateOf(false) }
    var showSocial by remember { mutableStateOf(false) }
    var mainModel by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.mainModelId.orEmpty()) }
    var fastModel by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.fastModelId.orEmpty()) }
    var mainReasoning by remember(selected, state?.configVersion) { mutableStateOf(ReasoningLevel.valueOf(state?.configuration?.mainReasoningLevel ?: "AUTO")) }
    var fastReasoning by remember(selected, state?.configVersion) { mutableStateOf(ReasoningLevel.valueOf(state?.configuration?.fastReasoningLevel ?: "AUTO")) }
    var fastTokens by remember(selected, state?.configVersion) { mutableStateOf((state?.configuration?.fastDailyTokens ?: 24000).toString()) }
    var mainTokens by remember(selected, state?.configVersion) { mutableStateOf((state?.configuration?.mainDailyTokens ?: 32000).toString()) }
    var zone by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.zoneId ?: ZoneId.systemDefault().id) }
    var weights by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.outcomeWeights?.weights?.joinToString(",") ?: "3,12,25,55,5") }
    var fastCalls by remember(selected, state?.configVersion) { mutableStateOf((state?.configuration?.fastDailyCalls ?: 3).toString()) }
    var mainCalls by remember(selected, state?.configVersion) { mutableStateOf((state?.configuration?.mainDailyCalls ?: 3).toString()) }
    var inputLimit by remember(selected, state?.configVersion) { mutableStateOf((state?.configuration?.maxContextChars ?: 8000).toString()) }
    var outputLimit by remember(selected, state?.configVersion) { mutableStateOf((state?.configuration?.maxOutputTokens ?: 2048).toString()) }
    var dailyAt by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.dailySimulationAt ?: "05:45") }
    var actionsAt by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.actionTimes?.joinToString(",") ?: "10:00,17:00") }
    var weeklyAt by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.weeklySimulationAt ?: "19:00") }
    var monthlyAt by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.monthlySimulationAt ?: "20:00") }
    var worldSummary by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.worldSummary.orEmpty()) }
    val events = state?.events?.sortedByDescending { it.startsAt }.orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("模拟生活时间线") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text("只读查看，不调用模型。生活默认关闭；后台时间可能受系统省电影响。") }
                items(roles, key = { it.first }) { role ->
                    FilterChip(selected = selected == role.first, onClick = { selected = role.first }, label = { Text(role.second) })
                }
                if (selected != null) item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("启用此角色的模拟生活", Modifier.weight(1f))
                        Switch(checked = state?.enabled == true, onCheckedChange = { enabled ->
                            val roleId = selected ?: return@Switch
                            scope.launch {
                                runCatching {
                                    val changed = repository.change(roleId) { EventEngine.setEnabled(it, enabled) }
                                    if (!enabled) androidx.work.WorkManager.getInstance(context).cancelAllWorkByTag("life:$roleId")
                                    if (enabled) me.rerere.rikkahub.data.ai.LifeJointIndexer(context).reconcile(roleId)
                                    LifeWorker.recover(context)
                                    LifeWorker.schedule(context, changed)
                                    me.rerere.rikkahub.data.ai.LifeSimulationScheduler.schedule(context, changed)
                                }.onFailure { error = "保存失败，设置未确认，请重试。" }
                            }
                        })
                    }
                }
                item { TextButton(onClick = { showConfiguration = !showConfiguration }) { Text("模型与每日预算") } }
                if (selected != null) item {
                    TextButton(onClick = { showSocial = !showSocial }) { Text("经历评价与共同事项") }
                    if (showSocial) LifeSocialSettings(selected!!, state?.configuration ?: LifeConfiguration())
                }
                if (selected != null) item {
                    TextButton(onClick = { showMaps = !showMaps }) { Text("高德地图配置与地点") }
                    if (showMaps) LifeMapSettings(selected!!)
                }
                if (showConfiguration && selected != null) {
                    item { Text("后台主模型") }
                    items(models, key = { "main:${it.first}" }) { model ->
                        FilterChip(selected = mainModel == model.first, onClick = {
                            if (mainModel != model.first) mainReasoning = ReasoningLevel.AUTO
                            mainModel = model.first
                        }, label = { Text(model.second) })
                    }
                    item {
                        Text("生活主模型推理策略")
                        ReasoningButton(reasoningLevel = mainReasoning, onUpdateReasoningLevel = { mainReasoning = it })
                    }
                    item { Text("快速模型") }
                    items(models, key = { "fast:${it.first}" }) { model ->
                        FilterChip(selected = fastModel == model.first, onClick = {
                            if (fastModel != model.first) fastReasoning = ReasoningLevel.AUTO
                            fastModel = model.first
                        }, label = { Text(model.second) })
                    }
                    item {
                        Text("生活快速模型推理策略")
                        ReasoningButton(reasoningLevel = fastReasoning, onUpdateReasoningLevel = { fastReasoning = it })
                        Text("默认自动兼容：未确认支持范围时不指定推理强度。确认供应商支持后可选择最低支持档位；换模型重置为自动。此设置与原生通用快模型独立。")
                    }
                    item { OutlinedTextField(value = fastTokens, onValueChange = { fastTokens = it }, label = { Text("快速模型每日 Token 上限") }) }
                    item { OutlinedTextField(value = mainTokens, onValueChange = { mainTokens = it }, label = { Text("主模型每日 Token 上限") }) }
                    item { OutlinedTextField(value = zone, onValueChange = { zone = it }, label = { Text("角色时区，例如 Asia/Shanghai") }) }
                    item { OutlinedTextField(value = weights, onValueChange = { weights = it }, label = { Text("结果概率：大坏、小坏、中性、中好、大好（总和100）") }) }
                    item { OutlinedTextField(value = fastCalls, onValueChange = { fastCalls = it }, label = { Text("快速模型每日调用上限") }) }
                    item { OutlinedTextField(value = mainCalls, onValueChange = { mainCalls = it }, label = { Text("主模型每日调用上限") }) }
                    item { OutlinedTextField(value = inputLimit, onValueChange = { inputLimit = it }, label = { Text("后台动态上下文字数上限") }) }
                    item { OutlinedTextField(value = outputLimit, onValueChange = { outputLimit = it }, label = { Text("单次输出 Token 上限") }) }
                    item { OutlinedTextField(value = worldSummary, onValueChange = { worldSummary = it }, label = { Text("快速模型所需的职业与作息摘要（最多2000字）") }) }
                    item { OutlinedTextField(value = dailyAt, onValueChange = { dailyAt = it }, label = { Text("每日模拟时间 HH:mm") }) }
                    item { OutlinedTextField(value = actionsAt, onValueChange = { actionsAt = it }, label = { Text("默认行动时间 HH:mm，日模拟可按忙闲调整，最多3次") }) }
                    item { OutlinedTextField(value = weeklyAt, onValueChange = { weeklyAt = it }, label = { Text("周日计划时间 HH:mm") }) }
                    item { OutlinedTextField(value = monthlyAt, onValueChange = { monthlyAt = it }, label = { Text("月底总结时间 HH:mm") }) }
                    item {
                        Text("主/快调用和预算独立。未配置模型或预算不足时跳过；查看页面不触发调用。")
                        Button(onClick = {
                            val roleId = selected ?: return@Button
                            scope.launch {
                                runCatching {
                                    val changed = repository.change(roleId) { current ->
                                        LifeTaskClock.configure(current, current.configuration.copy(mainModelId = mainModel,
                                            fastModelId = fastModel, mainReasoningLevel = mainReasoning.name, fastReasoningLevel = fastReasoning.name,
                                            fastDailyTokens = fastTokens.toInt(), mainDailyTokens = mainTokens.toInt(), zoneId = zone,
                                            outcomeWeights = OutcomeWeights(weights.split(',').map { it.trim().toInt() }),
                                            fastDailyCalls = fastCalls.toInt(), mainDailyCalls = mainCalls.toInt(),
                                            maxContextChars = inputLimit.toInt(), maxOutputTokens = outputLimit.toInt(),
                                            worldSummary = worldSummary, dailySimulationAt = dailyAt.trim(),
                                            actionTimes = actionsAt.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                                            weeklySimulationAt = weeklyAt.trim(), monthlySimulationAt = monthlyAt.trim()))
                                    }
                                    androidx.work.WorkManager.getInstance(context).cancelAllWorkByTag("life:$roleId")
                                    LifeWorker.schedule(context, changed)
                                    me.rerere.rikkahub.data.ai.LifeSimulationScheduler.schedule(context, changed)
                                    showConfiguration = false
                                }.onFailure { error = "配置未保存，请检查预算数值和时区。" }
                            }
                        }) { Text("保存配置") }
                    }
                }
                if (events.isEmpty()) item { Text("暂无事件。这里仅展示已保存的模拟安排与事实。") }
                if (state?.enabled == true && state.configuration.fastModelId.isNotBlank() && state.configuration.mainModelId.isNotBlank()) item {
                    TextButton(onClick = {
                        val roleId = selected ?: return@TextButton
                        scope.launch {
                            runCatching {
                                val snapshot = repository.change(roleId) { it }
                                me.rerere.rikkahub.data.ai.LifeSimulationScheduler.initializeToday(context, snapshot)
                            }.onFailure { error = "今日初始化未启动，请检查配置。" }
                        }
                    }) { Text("手动初始化今日剩余日程（使用快速模型预算）") }
                    Text("每日最多一次；已有调用或预算预留时不会重复请求。")
                    TextButton(onClick = {
                        val roleId = selected ?: return@TextButton
                        scope.launch {
                            runCatching {
                                val snapshot = repository.change(roleId) { it }
                                me.rerere.rikkahub.data.ai.LifeDiagnosticWorker.enqueue(context, snapshot)
                            }.onFailure { error = "测试未启动：请启用生活并配置快速模型。" }
                        }
                    }) { Text("独立后台连接测试（占用快速模型调用与Token预算）") }
                    Text("测试只发固定短文本，不带角色卡、世界书、聊天或工具；不创建日程，不释放或重发旧调用。关掉此页面不取消后台测试。")
                }
                state?.monthlySummary?.takeIf { it.isNotBlank() }?.let { summary ->
                    item { Text("月度摘要（模型整理，原始事实以时间线为准）\n$summary") }
                }
                if (state?.enabled == true && (state.configuration.mainModelId.isBlank() || state.configuration.fastModelId.isBlank())) {
                    item { Text("后台模型尚未配置，暂不发起付费调用。请在模型与每日预算中选择主、快模型。") }
                }
                if (runs.isNotEmpty()) item {
                    Text("近期后台调用（未知结果保留预算，不自动重试）")
                    runs.forEach { run ->
                        val mode = when (run.mode) {
                            "MAIN_ACTION" -> "自主行动"
                            "MAIN_REFLECT" -> "状态评价"
                            "FAST_DAY" -> "每日模拟"
                            "FAST_WEEK" -> "周计划"
                            "FAST_MONTH" -> "月度总结"
                            "FAST_JOINT" -> "共同事项识别"
                            else -> "后台调用"
                        }
                        val status = when (run.status) {
                            "COMPLETED" -> "已完成"
                            "STALE" -> "已失效"
                            "FAILED" -> "失败：${run.errorCode.orEmpty()}"
                            "REJECTED" -> "未发出：${run.errorCode.orEmpty()}"
                            "RUNNING" -> "请求进行中"
                            "RECEIVED" -> "响应已收到，正在校验/提交"
                            else -> if (run.createdAt == 0L) "旧版未记录终态，用量未确认（不自动重试）" else "已预留，尚未发起"
                        }
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text("${run.day} $mode ${if (run.purpose == "DIAGNOSTIC") "[独立测试]" else ""} $status\n" +
                                "运行ID=${run.id}\n关联头X-Linchuan-Run-ID=${me.rerere.rikkahub.data.ai.lifeCorrelationId(run.id)}\n发起=${run.startedAt?.let { Instant.ofEpochMilli(it).toString() } ?: "未记录"}；结束=${run.finishedAt?.let { Instant.ofEpochMilli(it).toString() } ?: "未记录"}\n" +
                                "请求模型=${run.modelName.ifBlank { "未记录" }} / ${run.modelId}；响应模型=${run.responseModel ?: "未提供"}；供应商=${run.providerId}\n供应商请求ID=${run.requestId ?: "未提供"}；响应ID=${run.responseId ?: "未提供"}\n" +
                                "输入Token=${run.promptTokens?.toString() ?: "未知"}；输出Token=${run.completionTokens?.toString() ?: "未知"}；实际总量=${run.actualTokens?.toString() ?: "未确认"}；预算预留=${run.reservedTokens}\n" +
                                "HTTP=${run.httpStatus?.toString() ?: "未记录"}；推理策略=${run.reasoningLevel ?: "未记录"}；结束原因=${run.finishReason ?: "未记录"}\n" +
                                "本地输入UTF-8字节=${run.inputBytes}；输出上限=${run.outputLimit}；${run.errorDetail.orEmpty()}")
                        }
                        if (run.mode == "FAST_DAY" && run.purpose == "SIMULATION" && run.retryOf == null &&
                            (run.status == "FAILED" || (run.status == "RESERVED" && run.createdAt == 0L))) {
                            val eligibility by produceState<LifeRecoveryEligibility?>(null,run.id,state?.configVersion,state?.enabled,runs) {
                                value=repository.recoveryStatus(selected.orEmpty(),run.id,System.currentTimeMillis())
                            }
                            val workFlow=remember(run.id) { androidx.work.WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("life-retry:"+run.id) }
                            val workInfos by workFlow.collectAsState(initial=emptyList())
                            val active=workInfos.any { !it.state.isFinished }
                            TextButton(enabled=eligibility?.allowed==true && !active,onClick = { retryParent = run.id }) { Text("恢复 "+run.day+" 此次日模拟（另占预算）") }
                            eligibility?.let { check -> Text(check.detail+"\n今日快速调用 "+check.callsUsed+"/"+check.callsLimit+"（含失败/独立测试）；Token "+check.tokensUsed+"/"+check.tokensLimit+"，原预留参考 "+check.referenceReserve) }
                            if(workInfos.isNotEmpty())Text("对应恢复队列："+workInfos.joinToString { it.id.toString()+" "+it.state.name })
                        }
                    }
                }
                items(events, key = { it.id }) { event ->
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(event.title, style = MaterialTheme.typography.titleMedium)
                            event.placeId?.let { id ->
                                state?.configuration?.places?.find { it.id == id }?.let { place ->
                                    Text("模拟地点：${place.name}｜${place.address}（高德，GCJ-02）")
                                    TextButton(onClick = {
                                        runCatching { uriHandler.openUri("https://uri.amap.com/marker?position=${place.longitude},${place.latitude}") }
                                            .onFailure { error = "暂时无法打开外部地图。" }
                                    }) { Text("在高德地图查看") }
                                }
                            }
                            val format = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())
                            Text("${format.format(Instant.ofEpochMilli(event.startsAt))} — ${format.format(Instant.ofEpochMilli(event.endsAt))}")
                            Text(when (event.status) {
                                EventStatus.PLANNED -> "已计划"
                                EventStatus.RUNNING -> "进行中"
                                EventStatus.COMPLETED -> "已完成"
                                EventStatus.CANCELLED -> "已取消"
                                EventStatus.SKIPPED -> "已跳过"
                                EventStatus.FAILED -> "未完成"
                            })
                            event.revealedSummary?.let { Text(it) }
                            event.revealedDescription?.let { Text(it) }
                        }
                    }
                }
                error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
    retryParent?.let { parentId ->
        AlertDialog(onDismissRequest = { retryParent = null }, title = { Text("恢复今日初始化？") },
            text = { Text("仅在同一天且生活配置未变时允许恢复一次。保留旧调用及原预留，继续使用原随机结果，不覆盖历史。新请求另占调用和Token预算，可能额外计费；失败不自动重试。可先运行独立连接测试。") },
            confirmButton = {
                TextButton(onClick = {
                    retryParent = null
                    val roleId = selected ?: return@TextButton
                    scope.launch {
                        runCatching {
                            val snapshot = repository.change(roleId) { it }
                            recoveryFeedback = me.rerere.rikkahub.data.ai.LifeSimulationScheduler.retryToday(context, snapshot, parentId)
                        }.onFailure { recoveryFeedback = "恢复未启动，请核对角色、日期及预算。未自动重试。" }
                    }
                }) { Text("保留原预留并尝试一次") }
            }, dismissButton = { TextButton(onClick = { retryParent = null }) { Text("取消") } })
    }
    recoveryFeedback?.let { feedback ->
        AlertDialog(onDismissRequest={recoveryFeedback=null},title={Text("日模拟恢复状态")},text={Text(feedback)},
            confirmButton={TextButton(onClick={recoveryFeedback=null}) { Text("知道了") }})
    }
}
