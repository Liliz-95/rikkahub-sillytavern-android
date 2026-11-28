package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cn.linchuan.life.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.ai.AmapLifeService
import me.rerere.rikkahub.data.ai.LifeSimulationScheduler

@Composable
fun LifeMapSettings(roleId: String) {
    val context = LocalContext.current
    val service = remember { AmapLifeService(context) }
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var daily by remember { mutableStateOf("200") }
    var monthly by remember { mutableStateOf("3000") }
    var city by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(if (service.configured()) "高德 Key 已配置" else "高德未配置：地图相关生活功能暂停") }
    var places by remember { mutableStateOf(emptyList<VerifiedPlace>()) }
    var busy by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("高德真实地点 · 仅模拟位置，不读取设备定位")
        OutlinedTextField(value = key, onValueChange = { key = it }, label = { Text("Web 服务 Key（留空并保存会移除）") },
            visualTransformation = PasswordVisualTransformation(), singleLine = true)
        OutlinedTextField(value = daily, onValueChange = { daily = it }, label = { Text("每日调用上限") })
        OutlinedTextField(value = monthly, onValueChange = { monthly = it }, label = { Text("每月调用上限") })
        Button(enabled = !busy, onClick = {
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { service.configure(key, daily.toInt(), monthly.toInt()) } }
                    .onSuccess { key = ""; status = if (service.configured()) "Key 已加密保存" else "Key 已移除" }
                    .onFailure { status = "配置未保存，请检查输入。" }
            }
        }) { Text("保存地图配置") }
        Text(service.usage())
        Text("Key 只保存在本机加密存储，不进入模型或普通备份。调用次数不等于费用，实际费用以高德账单为准。查询向高德发送城市和关键词；添加的模拟地点名称、地址及坐标会随后台生活请求发送给所选模型，路线计算会向高德发送所选起终点。")
        OutlinedTextField(value = city, onValueChange = { city = it }, label = { Text("模拟城市（自行填写）") })
        OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("地点关键词") })
        Button(enabled = !busy && city.isNotBlank() && query.isNotBlank(), onClick = {
            busy = true
            scope.launch {
                runCatching { service.search(query, city) }
                    .onSuccess { places = it; status = "连接成功，找到 ${it.size} 个真实地点" }
                    .onFailure { places = emptyList(); status = it.message ?: "地图查询失败" }
                busy = false
            }
        }) { Text(if (busy) "查询中" else "连接测试 / 搜索地点") }
        Text(status)
        places.forEach { place ->
            Text("${place.name}｜${place.address}\nGCJ-02 ${place.longitude}, ${place.latitude}｜来源：高德")
            TextButton(enabled = !busy, onClick = {
                scope.launch {
                    runCatching {
                        val repository = LifeRepository(LifeDatabase.get(context))
                        val changed = repository.change(roleId) { current ->
                            val selected = (current.configuration.places + place).distinctBy { it.id }
                            require(selected.size <= 20)
                            LifeTaskClock.configure(current, current.configuration.copy(places = selected, mapCity = city))
                        }
                        androidx.work.WorkManager.getInstance(context).cancelAllWorkByTag("life:$roleId")
                        LifeWorker.schedule(context, changed)
                        LifeSimulationScheduler.schedule(context, changed)
                    }.onSuccess { status = "已保存 ${place.name} 为此角色的可用模拟地点" }
                        .onFailure { status = "地点未保存，请重试（最多20处）" }
                }
            }) { Text("添加到此角色模拟地点") }
        }
    }
}
