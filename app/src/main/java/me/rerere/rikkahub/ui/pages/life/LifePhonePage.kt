package me.rerere.rikkahub.ui.pages.life

import android.media.MediaPlayer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.linchuan.life.*
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.pages.setting.LifeTimelineDialog
import org.koin.compose.koinInject
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.uuid.Uuid

private val sections = linkedMapOf("home" to "模拟生活", "timeline" to "日程与位置", "wallet" to "钱包与流水",
    "orders" to "购物与物流", "food" to "食材", "culture" to "个人文化档案", "projects" to "工作项目",
    "contacts" to "虚拟关系", "ideas" to "灵感与愿望", "offers" to "邀约与候选", "mailbox" to "语音信箱", "browser" to "浏览记录", "album" to "本地相册", "media-services" to "网络资料服务")
private fun money(value: Long) = BigDecimal.valueOf(value, 2).toPlainString() + " 元（模拟）"
private fun stamp(value: Long) = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(value))
private fun status(value: String) = mapOf("WANTED" to "想开始", "ACTIVE" to "进行中", "FINISHED" to "已完成", "COMPLETED" to "已完成",
    "PAUSED" to "已搁置", "ABANDONED" to "已放弃", "PAID" to "已支付模拟款", "SHIPPED" to "运输中", "DELIVERED" to "已到货",
    "CANCELLED" to "已取消", "RETURN_REQUESTED" to "待退货", "RETURNED" to "退货已接收", "REFUNDED" to "已退款")[value] ?: value

@Composable
fun LifePhonePage(roleId: String? = null, section: String = "home") {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val nav = LocalNavController.current
    val scope = rememberCoroutineScope()
    val database = remember { LifeDatabase.get(context) }
    val repository = remember { LifeRepository(database) }
    val worlds = remember { LifeWorldRepository(database) }
    var role by rememberSaveable { mutableStateOf(roleId ?: settings.assistantId.toString()) }
    val overviewFlow = remember(role) { worlds.overview(role) }
    val world by overviewFlow.collectAsStateWithLifecycle(initialValue = null)
    val states by repository.overviews.collectAsStateWithLifecycle(initialValue = emptyList())
    val voices by repository.voice.collectAsStateWithLifecycle(initialValue = emptyList())
    val state = states.find { it.roleId == role }
    var clear by remember { mutableStateOf(false) }
    var initialize by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var rules by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val json = remember { Json { encodeDefaults = true; prettyPrint = true } }
    Scaffold(topBar = { LargeFlexibleTopAppBar(title = { Text(sections[section] ?: "模拟生活") }, navigationIcon = { BackButton() }) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item { Text("模拟生活 · 全部为虚拟事件和资产。查看本地数据不调用模型。", style = MaterialTheme.typography.bodySmall) }
            item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                settings.assistants.forEach { assistant -> FilterChip(selected = role == assistant.id.toString(), onClick = { role = assistant.id.toString() }, label = { Text(assistant.name) }) }
            } }
            if (section == "home") {
                item { CardGroup(title = { Text(settings.assistants.find { it.id.toString() == role }?.name.orEmpty()) }) {
                    item(headlineContent = { Text(if (state?.enabled == true) "生活正在后台推进" else "生活已暂停") }, supportingContent = { Text("后台行动受每日预算与系统省电策略约束。") })
                    sections.filterKeys { it != "home" }.forEach { (key, title) ->
                        item(onClick = { nav.navigate(Screen.LifePhone(role, key)) }, headlineContent = { Text(title) })
                    }
                    item(onClick = { clear = true }, headlineContent = { Text("清空此角色模拟档案") }, supportingContent = { Text("保留当日费用预留；真实聊天和其他角色保持不变。") })
                    item(onClick = { nav.navigate(Screen.Backup) }, headlineContent = { Text("统一备份与导出") })
                    item(onClick = { settingsOpen = true }, headlineContent = { Text("生活连接与运行设置") })
                    item(onClick = { rules = world?.let { json.encodeToString(it.configuration) } }, headlineContent = { Text("高级模拟规则") }, supportingContent = { Text("模板、进度、经济及候选规则；新规则只影响后续事件。") })
                } }
            }
            if(section in setOf("browser","album","media-services")) item { LifeMediaPanel(role,section) }
            if (section == "timeline") items(state?.events.orEmpty().sortedByDescending { it.startsAt }, key = { it.id }) { event ->
                CardGroup { item(headlineContent = { Text(event.title) }, supportingContent = { Text("${stamp(event.startsAt)} — ${stamp(event.endsAt)}\n${event.revealedDescription.orEmpty()}\n${event.revealedSummary.orEmpty()}") }) }
            }
            world?.let { data ->
                if (section == "wallet") {
                    item { Text("市场数据为本地虚拟估值，不连接实盘。基金 AUM 独立于个人资产。\nAUM：" + (data.configuration.fundAumCents?.let { money(it) } ?: "待配置") + " · 模拟基金净值 " + BigDecimal.valueOf(data.fundNavBps, 4).toPlainString()) }
                    if (data.initializedAt == null) item { Button(onClick = { initialize = true }) { Text("选择 FY2026 初始资产设定") } }
                    item { CardGroup(title = { Text("模拟账户 · ${if (data.configuration.effectiveTaxRateBps == null) "税前" else "按配置模拟税费"}") }) {
                        data.accounts.forEach { account -> item(headlineContent = { Text(account.name) }, supportingContent = { Text(money(account.balanceCents)) }) }
                    } }
                    items(data.recentLedger, key = { it.id }) { entry ->
                        CardGroup { item(headlineContent = { Text("${entry.kind} · ${money(entry.deltaCents)}") }, supportingContent = { Text("${stamp(entry.at)}\n余额 ${money(entry.beforeCents)} → ${money(entry.afterCents)}\n来源 ${entry.sourceId}") }) }
                    }
                }
                if (section == "orders") items(data.orders, key = { it.id }) { order ->
                    CardGroup { item(headlineContent = { Text(order.lines.joinToString { "${it.name} × ${it.quantity}" }) }, supportingContent = { Text("${status(order.status.name)}\n${money(order.totalCents)}\n${if (order.online) "线上模拟订单" else "线下即时取得"} · ${stamp(order.purchasedAt)}\n${order.arrivalAt?.let { "预计到货 ${stamp(it)}" }.orEmpty()}\n${order.logisticsNote}\n分包：${order.shipments.joinToString { it.id + ":" + it.status }}\n价格为模拟成交价，不代表实时报价。") }) }
                }
                if (section == "food") items(data.stock.filter { it.food }, key = { it.id }) { stock ->
                    CardGroup { item(headlineContent = { Text(stock.name) }, supportingContent = { Text("${stock.quantity} ${stock.unit} · ${stamp(stock.receivedAt)}入库") }) }
                }
                if(section=="culture") item {
                    Text("初始兴趣背景与动态作品进度分别记录。兴趣种子不表示已开始或已完成经历。\n"+data.background?.interests.orEmpty().joinToString("\n"))
                    if(data.tracks.isEmpty())Text("尚无动态作品/训练进度；由主模型在既有行动窗口自主选择，不为填充页面编造经历。")
                }
                if(section=="projects") item {
                    Text("职业背景："+(data.background?.occupation ?: "使用已配置的职业摘要"))
                    if(data.projects.isEmpty())Text("尚无已创建的具体项目；固定工作职责和后续项目成长分别记录。")
                }
                if (section == "culture") items(data.tracks, key = { it.id }) { track ->
                    CardGroup { item(headlineContent = { Text(track.name) }, supportingContent = { Text("${status(track.status.name)} · 第${track.cycle}周期\n进度 ${track.current}/${track.target ?: "未设目标"} · 累计${track.accumulatedMillis / 60000}分钟\n${track.review}") }) }
                }
                if (section == "projects") items(data.projects, key = { it.id }) { project ->
                    CardGroup(title = { Text(project.name) }) { project.stages.forEach { stage ->
                        item(headlineContent = { Text(stage.name) }, supportingContent = { Text("${if (stage.unlocked) status(stage.track.status.name) else "尚未解锁"} · ${stage.track.current}%${if (stage.requiresGate) " · 需独立验证" else ""}") })
                    } }
                }
                if (section == "contacts") items(data.contacts, key = { it.id }) { contact ->
                    CardGroup { item(headlineContent = { Text(contact.name) }, supportingContent = { Text("${contact.occupation} · ${contact.relationship}\n${contact.history}\n${contact.sharedInterests.joinToString()}") }) }
                }
                if (section == "ideas") items(data.ideas, key = { it.id }) { idea ->
                    CardGroup { item(headlineContent = { Text(idea.title) }, supportingContent = { Text("${stamp(idea.createdAt)}\n${idea.detail}") }) }
                }
            }
            if (section == "offers") items(world?.offers.orEmpty(), key = { it.id }) { offer ->
                CardGroup {
                    item(headlineContent = { Text(offer.summary) }, supportingContent = { Text("截止 " + stamp(offer.expiresAt) + if(offer.counterPending) " · 等待虚拟第三方确认反提案" else " · 由角色在既有行动窗口自主选择") })
                    if(offer.requiresUserAgreement) formItem {
                        Text(if(offer.userAgreed) "你已明确同意参与；仍由角色后续确认安排。" else "需要你参与，未同意前不形成双方承诺。")
                        if(!offer.userAgreed) TextButton(onClick = { scope.launch {
                            runCatching { worlds.agreeToFollowUp(role, offer.id, offer.version, System.currentTimeMillis()) }.onFailure { error = "候选已变化，请查看最新状态。" }
                        } }) { Text("明确同意参与此邀约") }
                    }
                }
            }
            if (section == "mailbox") {
                val mailbox = voices.filter { it.roleId == role }
                if (mailbox.isEmpty()) item { Text("暂无模拟语音。主模型只在既有行动窗口中自主决定是否留言。") }
                items(mailbox, key = { it.id }) { voice -> LifeVoiceItem(voice, repository, onError = { error = it }) }
            }
            error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        }
    }
    if (clear) AlertDialog(onDismissRequest={clear=false},title={Text("清空此角色模拟档案？")},
        text={Text("请先通过统一备份保存。将删除此角色生活事件、虚拟账本、兴趣和信箱并暂停生活；聊天引用卡片仍保留。当日模型费用和未知预留继续计入预算，避免重复付费。")},
        confirmButton={TextButton(onClick={clear=false;scope.launch {
            runCatching {
                val media=LifeMediaRepository(database)
                val imageNames=media.photos().filter { it.roleId==role }.mapNotNull { it.fileName }.distinct()
                val removed=repository.resetSimulation(role)
                val usedImages=media.photos().mapNotNull { it.fileName }.toSet()
                val imageProcessor=me.rerere.rikkahub.data.ai.LifeMediaProcessor(context)
                imageNames.filter { it !in usedImages }.forEach { imageProcessor.safeImageFile(it)?.delete() }
                androidx.work.WorkManager.getInstance(context).cancelAllWorkByTag("life:"+role)
                val root=File(context.filesDir,"life-voice").canonicalFile
                removed.forEach { voice ->
                    val hash=java.security.MessageDigest.getInstance("SHA-256").digest(voice.id.toByteArray()).joinToString("") { "%02x".format(it) }
                    listOfNotNull(voice.audioPath,File(root,hash+".audio").absolutePath,File(root,hash+".audio.partial").absolutePath).forEach { path ->
                        val file=File(path).canonicalFile; if(file.parentFile==root) file.delete()
                    }
                }
            }.onFailure { error="模拟档案清理未完成，请检查当前状态。" }
        }}){Text("确认清空并暂停")}},dismissButton={TextButton(onClick={clear=false}){Text("取消")}})
    if (initialize) AlertDialog(onDismissRequest = { initialize = false }, title = { Text("采用 FY2026 虚拟资产设定？") },
        text = { Text("默认期初合计19700万元、流动3680万元；采用高级规则中已配置的账户金额。只创建一次模拟期初，不补造历史收益、不操作真实资金；已有账本不会被覆盖。") },
        confirmButton = { TextButton(onClick = { initialize = false; scope.launch { runCatching { worlds.initializeLinchuan(role, System.currentTimeMillis()) }.onFailure { error = "初始化未完成，原账本保留。" } } }) { Text("采用此设定") } },
        dismissButton = { TextButton(onClick = { initialize = false }) { Text("取消") } })
    if (settingsOpen) LifeTimelineDialog(settings.assistants.map { it.id.toString() to it.name }, settings.providers.filter { it.enabled }.flatMap { p -> p.models.map { it.id.toString() to "${p.name} / ${it.displayName.ifBlank { it.modelId }}" } }) { settingsOpen = false }
    rules?.let { source ->
        var value by remember(source) { mutableStateOf(source) }
        AlertDialog(onDismissRequest = { rules = null }, title = { Text("高级模拟规则") }, text = { OutlinedTextField(value, { value = it }, modifier = Modifier.heightIn(max = 400.dp), label = { Text("JSON · 不含密钥") }) },
            confirmButton = { TextButton(onClick = { scope.launch { runCatching { worlds.configure(role, json.decodeFromString<LifeWorldConfiguration>(value)) }.onSuccess { rules = null }.onFailure { error = "规则未保存，请检查范围与JSON结构。" } } }) { Text("保存后续规则") } },
            dismissButton = { TextButton(onClick = { rules = null }) { Text("取消") } })
    }
}

@Composable
private fun LifeVoiceItem(voice: LifeVoice, repository: LifeRepository, onError: (String) -> Unit) {
    val context = LocalContext.current
    val nav = LocalNavController.current
    val scope = rememberCoroutineScope()
    val chat = koinInject<ChatService>()
    val conversations = koinInject<ConversationRepository>()
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var reply by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<String?>(null) }
    var windows by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var sending by remember { mutableStateOf(false) }
    DisposableEffect(voice.id) { onDispose { player?.release(); player = null } }
    CardGroup(title = { Text("${if (voice.read) "已读" else "未读"} · ${stamp(voice.sentAt)}") }) {
        item(headlineContent = { Text(voice.text) }, supportingContent = { Text("${voice.durationMillis?.div(1000)?.let { "$it 秒" }.orEmpty()} · ${voice.placeId.orEmpty()}\n${if (voice.status == "READY") "模拟语音" else "音频不可用，保留原始文案"}") })
        formItem { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = {
                if (playing) { player?.pause(); playing = false } else runCatching {
                    val root = File(context.filesDir, "life-voice").canonicalFile
                    val file = File(requireNotNull(voice.audioPath)).canonicalFile
                    require(file.parentFile == root && file.isFile)
                    val current = player ?: MediaPlayer().also { p ->
                        p.setDataSource(file.absolutePath); p.prepare(); p.setOnCompletionListener { playing = false }; player = p
                    }
                    current.start(); playing = true
                    scope.launch { repository.markVoiceRead(voice.id, true) }
                }.onFailure { onError("音频缺失或无法播放，原文仍保留。") }
            }, enabled = voice.status == "READY") { Text(if (playing) "暂停" else "播放") }
            TextButton(onClick = { scope.launch { repository.markVoiceRead(voice.id, !voice.read) } }) { Text(if (voice.read) "标为未读" else "标为已读") }
            TextButton(onClick = { reply = true; scope.launch { windows = conversations.getRecentConversations(Uuid.parse(voice.roleId), 30).map { it.id.toString() to it.title } } }) { Text("引用回复") }
            TextButton(onClick = { player?.release(); player = null; playing = false; scope.launch {
                repository.clearVoiceAudio(voice.id)?.let { path -> val file = File(path).canonicalFile; if (file.parentFile == File(context.filesDir, "life-voice").canonicalFile) file.delete() }
            } }) { Text("清理音频缓存") }
        } }
    }
    if (reply) AlertDialog(onDismissRequest = { if (!sending) reply = false }, title = { Text("引用模拟语音回复") },
        text = { LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(voice.text); OutlinedTextField(text, { text = it }, label = { Text("你的回复") }) }
            item { FilterChip(selected = target == null, onClick = { target = null }, label = { Text("新建此角色聊天") }) }
            items(windows, key = { it.first }) { window -> FilterChip(selected = target == window.first, onClick = { target = window.first }, label = { Text(window.second.ifBlank { "未命名聊天" }) }) }
        } }, confirmButton = { TextButton(enabled = text.isNotBlank() && !sending, onClick = { sending = true; scope.launch {
            runCatching { chat.replyLifeVoice(voice.id, target?.let(Uuid::parse), text) }
                .onSuccess { id -> reply = false; nav.navigate(Screen.Chat(id.toString())) }
                .onFailure { onError("回复未提交，请核对聊天角色和输入。") }
            sending = false
        } }) { Text("发送并打开聊天") } }, dismissButton = { TextButton(enabled = !sending, onClick = { reply = false }) { Text("取消") } })
}
