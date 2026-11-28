package me.rerere.rikkahub.ui.pages.life

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.linchuan.life.*
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.ai.LifeMediaProcessor
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.search.SearchServiceOptions
import coil3.compose.AsyncImage
import java.time.ZoneId

@Composable
fun LifeMediaPanel(role: String,section: String) {
    val context=LocalContext.current;val settings=LocalSettings.current;val nav=LocalNavController.current
    val uri=LocalUriHandler.current;val scope=rememberCoroutineScope()
    val db=remember { LifeDatabase.get(context) };val repository=remember { LifeMediaRepository(db) }
    val photos by remember(role) { repository.visiblePhotos(role) }.collectAsStateWithLifecycle(emptyList())
    val browser by remember(role) { repository.browser(role) }.collectAsStateWithLifecycle(emptyList())
    val states by remember { LifeRepository(db).overviews }.collectAsStateWithLifecycle(emptyList())
    val state=states.find { it.roleId==role };val config=state?.configuration?.media ?: LifeMediaConfiguration()
    var filter by rememberSaveable(role,section) { mutableStateOf("") }
    var group by rememberSaveable(role) { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) };var busy by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<LifePhoto?>(null) };var detail by remember { mutableStateOf<LifePhoto?>(null) }
    val processor=remember { LifeMediaProcessor(context) }
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if(section=="media-services") {
            Text("网络资料服务 · 不含生图；只在既有后台窗口或事件完成后执行。高德地点服务在生活地图页配置。")
            Text("网页与图片可独立选择已配置的 Tavily 服务；密钥复用原生配置，不写入生活上下文。")
            TextButton(onClick={nav.navigate(Screen.SettingSearch)}) { Text("管理原生搜索服务与密钥") }
            var value by remember(config) { mutableStateOf(config) }
            Row { Text("启用后台资料服务",Modifier.weight(1f));Switch(value.enabled,{value=value.copy(enabled=it)}) }
            val tavily=settings.searchServices.filterIsInstance<SearchServiceOptions.TavilyOptions>()
            Text("网页搜索服务")
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                FilterChip(value.webServiceId.isBlank(),{value=value.copy(webServiceId="")},label={Text("首个 Tavily")})
                tavily.forEachIndexed { i,p -> FilterChip(value.webServiceId==p.id.toString(),{value=value.copy(webServiceId=p.id.toString())},label={Text("Tavily "+(i+1))}) }
            }
            Text("图片搜索服务")
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                FilterChip(value.imageServiceId.isBlank(),{value=value.copy(imageServiceId="")},label={Text("首个 Tavily")})
                tavily.forEachIndexed { i,p -> FilterChip(value.imageServiceId==p.id.toString(),{value=value.copy(imageServiceId=p.id.toString())},label={Text("Tavily "+(i+1))}) }
            }
            val json=remember { Json { encodeDefaults=true;prettyPrint=true;ignoreUnknownKeys=false } }
            var advanced by remember(config) { mutableStateOf(json.encodeToString(config)) }
            Text("高级参数包含日/月查询及 Credit 上限、超时、地区/语言、安全搜索、概率和缓存。金额费用取决于服务套餐，Credit 不伪装成金额。")
            Text("下载授权默认未知。authorizedImageHosts 仅填写你有权缓存的精确图片主机及具体授权依据；amapPhotoRights 需填写有效合同或许可依据。缺依据时只保留来源链接并跳过图片，不代表搜索服务已授予版权。")
            OutlinedTextField(advanced,{advanced=it},label={Text("高级服务参数 JSON（不含密钥）")},modifier=Modifier.fillMaxWidth().heightIn(max=320.dp))
            TextButton(enabled=!busy,onClick={scope.launch {
                runCatching {
                    val parsed=json.decodeFromString<LifeMediaConfiguration>(advanced).copy(enabled=value.enabled,webServiceId=value.webServiceId,imageServiceId=value.imageServiceId)
                    LifeRepository(db).change(role) { LifeTaskClock.configure(it,it.configuration.copy(media=parsed)) }
                }.onSuccess { message="已保存；后续窗口使用新配置，旧回调失效。" }.onFailure { message="未保存，请检查参数范围、URL及JSON。" }
            }}) { Text("保存后续规则") }
            TextButton(enabled=!busy,onClick={busy=true;scope.launch {
                message=runCatching { processor.test(role) }.getOrElse { "连接测试失败，未自动重试；请查看本地浏览诊断。" };busy=false
            }}) { Text(if(busy)"连接测试中" else "网页连接测试（占用共享搜索预算）") }
            TextButton(enabled=!busy,onClick={busy=true;scope.launch {
                message=runCatching { processor.test(role,true) }.getOrElse { "图片搜索连接失败，未自动重试；请查看本地浏览诊断。" };busy=false
            }}) { Text("图片搜索连接测试（占用共享搜索预算，不下载）") }
            val charged=browser.filter { it.status in setOf("FETCHING","COMPLETED","FAILED") }
            Text("本地累计真实请求预留 "+charged.size+" 次；已知Credit "+charged.mapNotNull { it.actualCredits }.sum()+"，未知仍保留预留。缓存命中 "+browser.count { it.status=="CACHED" }+" 次。")
        } else {
            OutlinedTextField(filter,{filter=it},label={Text("筛选本地记录")},modifier=Modifier.fillMaxWidth())
            if(section=="album") {
                val zone=state?.configuration?.zoneId ?: ZoneId.systemDefault().id
                val groups=photos.flatMap { LifeMediaPolicy.groups(it,zone) }.distinct().sortedDescending()
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    FilterChip(group==null,{group=null},label={Text("全部")})
                    groups.take(24).forEach { key -> FilterChip(group==key,{group=key},label={Text(key)}) }
                }
                Text("网络参考图与地点资料图 · 不表示角色亲自拍摄。查看仅使用本地文件。")
                if(photos.isEmpty())Text("暂无已发生事件的留影记录。未来计划不在此展示。")
                photos.filter { (group==null || group in LifeMediaPolicy.groups(it,zone)) && (filter.isBlank() || (it.caption+it.query+it.category).contains(filter,true)) }.take(100).forEach { photo ->
                    CardGroup {
                        item(onClick={detail=photo},headlineContent={Text(photo.caption.ifBlank { photo.category })},supportingContent={Text((if(photo.provider=="Amap")"地点资料图" else "网络参考图")+" · "+photo.status+"\n"+(photo.errorCode ?: "")+"\n来源 "+photo.provider.orEmpty())})
                        photo.fileName?.let { name -> processor.safeImageFile(name)?.takeIf { it.isFile }?.let { file -> formItem { AsyncImage(file,"本地网络参考图",Modifier.fillMaxWidth().height(200.dp)) } } }
                        formItem { TextButton(onClick={edit=photo}) { Text("修正说明") } }
                    }
                }
                TextButton(onClick={scope.launch {
                    val removed=repository.clearCache(role)
                    val used=repository.photos().mapNotNull { it.fileName }.toSet()
                    removed.distinct().filter { it !in used }.forEach { processor.safeImageFile(it)?.delete() }
                    message="已清理本角色图片缓存，来源与文字保留，不自动重新下载。"
                }}) { Text("清理本角色图片缓存") }
            } else {
                if(browser.isEmpty())Text("暂无后台检索记录。打开页面不会自动搜索。")
                browser.filter { filter.isBlank() || (it.query+it.results.joinToString { r -> r.title }).contains(filter,true) }.take(100).forEach { record ->
                    CardGroup(title={Text(record.query.ifBlank { "已清空查询内容" })}) {
                        item(headlineContent={Text(record.status+" · "+record.provider)},supportingContent={Text(record.day+" · "+record.kind+" · "+(record.errorCode ?: "真实网页资料，摘要是不可信外部数据"))})
                        record.results.forEach { source -> item(onClick={if(LifeMediaPolicy.publicUrl(source.url))runCatching { uri.openUri(source.url) }},headlineContent={Text(source.title)},supportingContent={Text(source.url+"\n"+source.summary)}) }
                    }
                }
            }
        }
        message?.let { Text(it) }
    }
    edit?.let { photo ->
        var caption by remember(photo.id) { mutableStateOf(photo.caption) }
        AlertDialog(onDismissRequest={edit=null},title={Text("修正本地留影说明")},text={OutlinedTextField(caption,{caption=it.take(200)})},
            confirmButton={TextButton(onClick={scope.launch { repository.editCaption(role,photo.id,caption);edit=null }}){Text("保存")}},dismissButton={TextButton(onClick={edit=null}){Text("取消")}})
    }
    detail?.let { photo -> AlertDialog(onDismissRequest={detail=null},title={Text("网络参考图 · "+photo.status)},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        photo.fileName?.let { processor.safeImageFile(it) }?.takeIf { it.isFile }?.let { AsyncImage(it,"本地图片",Modifier.fillMaxWidth().height(240.dp)) }
        Text(photo.caption+"\n事件 "+photo.eventId+"\n模拟时间 "+photo.simulatedAt+"\n地点 "+photo.placeId.orEmpty()+"\n许可 "+photo.license.orEmpty()+"\n署名 "+photo.attribution.orEmpty()+"\n来源 "+photo.originalPage.orEmpty())
    }},confirmButton={TextButton(onClick={detail=null}){Text("关闭")}},dismissButton={photo.originalPage?.takeIf { LifeMediaPolicy.publicUrl(it) }?.let { url -> TextButton(onClick={runCatching { uri.openUri(url) }}){Text("打开原网页")}}}) }
}
