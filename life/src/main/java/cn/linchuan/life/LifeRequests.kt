package cn.linchuan.life

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId

@Serializable
enum class LifeMode { FRONT_CHAT, MAIN_ACTION, MAIN_REFLECT, FAST_WEEK, FAST_DAY, FAST_JOINT, FAST_MONTH }

data class LifeRequest(val mode: LifeMode, val modelId: String, val system: String, val context: String,
    val maxOutputTokens: Int, val tools: Set<String> = emptySet(), val reasoningLevel: String = "AUTO")

object LifeRequests {
    /** Callers supply only explicitly selected evidence; never a conversation/session or shared tool registry. */
    fun build(mode: LifeMode, mainModelId: String, fastModelId: String, persona: String,
        state: LifeState, now: Long, selectedEvidence: String = "", maxContextChars: Int = 12000,
        maxOutputTokens: Int = 2048): LifeRequest {
        require(maxContextChars in 300..50000 && maxOutputTokens in 1..16384)
        val main = mode == LifeMode.MAIN_ACTION || mode == LifeMode.MAIN_REFLECT || mode == LifeMode.FRONT_CHAT
        val model = if (main) mainModelId else fastModelId
        require(model.isNotBlank()) { "Configure the selected life model" }
        if (mode == LifeMode.FAST_JOINT) require(selectedEvidence.isNotBlank()) { "No joint evidence, no request" }
        val all = EventEngine.visibleEvents(state, now).filter {
            it.status in setOf(EventStatus.PLANNED, EventStatus.RUNNING, EventStatus.COMPLETED)
        }
        val date = Instant.ofEpochMilli(now).atZone(ZoneId.of(state.configuration.zoneId))
        val nextDayEnd = date.toLocalDate().plusDays(2).atStartOfDay(date.zone).toInstant().toEpochMilli()
        val monthStart = date.toLocalDate().withDayOfMonth(1).atStartOfDay(date.zone).toInstant().toEpochMilli()
        val visible = when (mode) {
            LifeMode.FAST_JOINT -> emptyList()
            LifeMode.MAIN_REFLECT -> if (selectedEvidence.isNotBlank()) emptyList() else
                all.filter { it.status == EventStatus.COMPLETED }.sortedByDescending { it.endsAt }.take(3)
            LifeMode.FAST_DAY -> all.filter { it.endsAt >= now - 86400000L && it.startsAt < nextDayEnd }.sortedBy { it.startsAt }
            LifeMode.FAST_WEEK -> all.filter { it.endsAt >= now }.sortedBy { it.startsAt }.take(50)
            LifeMode.FAST_MONTH -> all.filter { it.status == EventStatus.COMPLETED && it.endsAt >= monthStart }
                .sortedByDescending { it.endsAt }
            else -> all.filter { it.status == EventStatus.COMPLETED }.sortedByDescending { it.endsAt }.take(10) +
                all.filter { it.endsAt >= now }.sortedBy { it.startsAt }.take(20)
        }
        val summaries = "当前UTC毫秒=$now；角色时区=${state.configuration.zoneId}；以下均为模拟安排与已揭晓事实：\n" +
            visible.joinToString("\n") { "ID=${it.id} ${it.startsAt}-${it.endsAt} ${it.title} ${it.status} placeId=${it.placeId} ${it.revealedSummary.orEmpty()} ${it.revealedDescription.orEmpty()}" }
        val places = state.configuration.places.joinToString("\n") { "${it.id}: ${it.name}（${it.address}，GCJ-02 ${it.longitude},${it.latitude}）" }
        val body = when (mode) {
            LifeMode.FAST_JOINT -> "仅判断这些共同事项证据，不决策、不读取其他生活记录：\n$selectedEvidence"
            LifeMode.MAIN_REFLECT -> if (selectedEvidence.isNotBlank() || state.subjective.pending.isNotEmpty()) "" else summaries
            else -> summaries + "\n经用户选择的高德真实地点：\n" + places + "\n必要世界摘要：\n" +
                state.configuration.worldSummary + "\n此前月度模型整理（非原始事实）：\n" + state.monthlySummary + "\n" + selectedEvidence
        }
        val fastDetails = if (mode == LifeMode.FAST_DAY)
            state.events.filter { it.endsAt >= now && it.privateDescription.isNotBlank() }
                .joinToString("\n") { "${it.id}: ${it.privateDescription}" } else ""
        val offers = if (mode == LifeMode.MAIN_ACTION) state.opportunities.filter { it.status == "OPEN" && it.expiresAt > now }
            .sortedBy { it.expiresAt }.take(16).joinToString("\n") {
                "ID=${it.id}，可用UTC毫秒=${it.availableFrom}-${it.expiresAt}：${it.summary}"
            } else ""
        val preferredWindows = if (mode == LifeMode.FAST_DAY) "\n偏好的默认行动时间=${state.configuration.actionTimes}；按实际忙闲给0至3个自由窗口，可少给或不给，不为兴趣另加唤醒。" else ""
        val experience = if (mode == LifeMode.MAIN_ACTION || mode == LifeMode.MAIN_REFLECT) LifeExperience.context(state) +
            (if (mode == LifeMode.MAIN_ACTION) "\n已有共同事项（避免重复提出）：\n" + JointEngine.injection(state.joint, now) else "") else ""
        val shared = if (mode == LifeMode.MAIN_ACTION && state.configuration.sharedBackgroundEnabled)
            "\n用户授权的虚拟共同背景范围：${state.configuration.sharedBackgroundScope}。虚构同地设定=${state.configuration.sharedBackgroundCoLocated}；未明确设为同地时禁止共同生活/同地活动。仅可在授权范围内形成模拟背景，不代表真实用户行为、位置或对任何新提议的同意。不增加唤醒。\n" else ""
        val critical = if (mode == LifeMode.MAIN_REFLECT) "当前UTC毫秒=$now；角色时区=${state.configuration.zoneId}\n" + experience +
            (if (selectedEvidence.isNotBlank()) "\n指定评价证据：\n$selectedEvidence" else "") else experience
        val remainder = shared + body + preferredWindows + (if (fastDetails.isNotBlank()) "\n仅快速规划可见的待发生安排详情：\n$fastDetails" else "") +
            (if (offers.isNotBlank()) "\n可选模拟环境机会（尚未接受，由你自主选择，可忽略，不额外唤醒）：\n$offers" else "")
        require(critical.length <= maxContextChars && (mode != LifeMode.FAST_JOINT || remainder.length <= maxContextChars)) {
            "所选证据超过上下文预算；证据保留待处理，请缩小选择或提高预算"
        }
        val context = if (mode == LifeMode.FRONT_CHAT) StateSnapshotBuilder.build(state, now) else
            critical + (if (critical.length + remainder.length > maxContextChars)
                "以下补充片段受预算截断，不代表全部历史。\n$remainder" else remainder).take(maxContextChars - critical.length)
        val system = when (mode) {
            LifeMode.FRONT_CHAT -> "只感知模拟生活状态，不运行或写入生活。"
            LifeMode.MAIN_ACTION -> "你在独立的模拟生活行动窗口中自主决策，包括周末与其他非刚性自由安排。机会不等于承诺，可以不采取行动。输出结构化计划，不执行真实操作，不新增唤醒。"
            LifeMode.MAIN_REFLECT -> "仅评价已揭晓事件或用户选定片段，输出主观状态、原因与事件引用，不生成行动。"
            LifeMode.FAST_DAY -> "模拟当天客观世界，保留已确认安排，一次规划固定事件及自由窗口，不决定主观心情。"
            LifeMode.FAST_WEEK -> "仅规划下一自然周的固定工作与必要安排，不覆盖已确认承诺，不替角色接受新邀约。"
            LifeMode.FAST_MONTH -> "仅总结已发生的月度事实及可能的环境机会，不假定角色已作出新决定。"
            LifeMode.FAST_JOINT -> "只识别交流事实、标签与证据，不替主模型决策，不把关键词命中当双方同意。"
        }
        // Stable instruction/persona prefix is separate from dynamic context for provider caching.
        return LifeRequest(mode, model, system + if (main) "\n$persona" else "", context, maxOutputTokens,
            reasoningLevel = if (main) state.configuration.mainReasoningLevel else state.configuration.fastReasoningLevel)
    }
}
