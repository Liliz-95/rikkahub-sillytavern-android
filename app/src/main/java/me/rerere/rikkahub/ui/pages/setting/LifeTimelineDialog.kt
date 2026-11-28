package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cn.linchuan.life.*
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun LifeTimelineDialog(roles: List<Pair<String, String>>, models: List<Pair<String, String>>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val repository = remember { LifeRepository(LifeDatabase.get(context)) }
    val states by repository.states.collectAsState(initial = emptyList())
    var selected by remember { mutableStateOf(roles.firstOrNull()?.first) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { LifeWorker.recover(context) }
    val state = states.find { it.roleId == selected }
    var showConfiguration by remember { mutableStateOf(false) }
    var mainModel by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.mainModelId.orEmpty()) }
    var fastModel by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.fastModelId.orEmpty()) }
    var fastTokens by remember(selected, state?.configVersion) { mutableStateOf((state?.configuration?.fastDailyTokens ?: 24000).toString()) }
    var mainTokens by remember(selected, state?.configVersion) { mutableStateOf((state?.configuration?.mainDailyTokens ?: 32000).toString()) }
    var zone by remember(selected, state?.configVersion) { mutableStateOf(state?.configuration?.zoneId ?: ZoneId.systemDefault().id) }
    val now = System.currentTimeMillis()
    val events = state?.let { EventEngine.visibleEvents(it, now).sortedByDescending { e -> e.startsAt } }.orEmpty()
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
                                    LifeWorker.recover(context)
                                    LifeWorker.schedule(context, changed)
                                    me.rerere.rikkahub.data.ai.LifeSimulationScheduler.schedule(context, changed)
                                }.onFailure { error = "保存失败，设置未确认，请重试。" }
                            }
                        })
                    }
                }
                item { TextButton(onClick = { showConfiguration = !showConfiguration }) { Text("模型与每日预算") } }
                if (showConfiguration && selected != null) {
                    item { Text("后台主模型") }
                    items(models, key = { "main:${it.first}" }) { model ->
                        FilterChip(selected = mainModel == model.first, onClick = { mainModel = model.first }, label = { Text(model.second) })
                    }
                    item { Text("快速模型") }
                    items(models, key = { "fast:${it.first}" }) { model ->
                        FilterChip(selected = fastModel == model.first, onClick = { fastModel = model.first }, label = { Text(model.second) })
                    }
                    item { OutlinedTextField(value = fastTokens, onValueChange = { fastTokens = it }, label = { Text("快速模型每日 Token 上限") }) }
                    item { OutlinedTextField(value = mainTokens, onValueChange = { mainTokens = it }, label = { Text("主模型每日 Token 上限") }) }
                    item { OutlinedTextField(value = zone, onValueChange = { zone = it }, label = { Text("角色时区，例如 Asia/Shanghai") }) }
                    item {
                        Text("主/快调用和预算独立。未配置模型或预算不足时跳过；查看页面不触发调用。")
                        Button(onClick = {
                            val roleId = selected ?: return@Button
                            scope.launch {
                                runCatching {
                                    val changed = repository.change(roleId) { current ->
                                        LifeTaskClock.configure(current, current.configuration.copy(mainModelId = mainModel,
                                            fastModelId = fastModel, fastDailyTokens = fastTokens.toInt(), mainDailyTokens = mainTokens.toInt(), zoneId = zone))
                                    }
                                    LifeWorker.schedule(context, changed)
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
                items(events, key = { it.id }) { event ->
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(event.title, style = MaterialTheme.typography.titleMedium)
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
                        }
                    }
                }
                error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
