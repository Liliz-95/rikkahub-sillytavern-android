package cn.linchuan.life

import kotlinx.serialization.Serializable

@Serializable
enum class LifeMode { FRONT_CHAT, MAIN_ACTION, MAIN_REFLECT, FAST_WEEK, FAST_DAY, FAST_JOINT, FAST_MONTH }

data class LifeRequest(val mode: LifeMode, val modelId: String, val system: String, val context: String,
    val maxOutputTokens: Int, val tools: Set<String> = emptySet())

object LifeRequests {
    /** Callers supply only explicitly selected evidence; never a conversation/session or shared tool registry. */
    fun build(mode: LifeMode, mainModelId: String, fastModelId: String, persona: String,
        state: LifeState, now: Long, selectedEvidence: String = "", maxContextChars: Int = 12000,
        maxOutputTokens: Int = 2048): LifeRequest {
        require(maxContextChars in 300..50000 && maxOutputTokens in 1..16384)
        val main = mode == LifeMode.MAIN_ACTION || mode == LifeMode.MAIN_REFLECT || mode == LifeMode.FRONT_CHAT
        val model = if (main) mainModelId else fastModelId
        require(model.isNotBlank()) { "Configure the selected life model" }
        val visible = EventEngine.visibleEvents(state, now).filter { it.status != EventStatus.CANCELLED }
        val summaries = "当前UTC毫秒=$now；角色时区=${state.configuration.zoneId}；以下均为模拟安排与已揭晓事实：\n" +
            visible.joinToString("\n") { "${it.startsAt}-${it.endsAt} ${it.title} ${it.status} ${it.revealedSummary.orEmpty()}" }
        val context = if (mode == LifeMode.FRONT_CHAT) summaries.take(300) else
            (summaries + "\n" + selectedEvidence).take(maxContextChars)
        val system = when (mode) {
            LifeMode.FRONT_CHAT -> "只感知模拟生活状态，不运行或写入生活。"
            LifeMode.MAIN_ACTION -> "你在独立的模拟生活行动窗口中自主决策。输出结构化计划，不执行真实操作。"
            LifeMode.MAIN_REFLECT -> "仅评价已揭晓事件或用户选定片段，输出主观状态、原因与事件引用，不生成行动。"
            else -> "模拟客观外部世界。模式 ${mode.name}，只输出本模式结构化事实，不决定主观心情。"
        }
        // Stable instruction/persona prefix is separate from dynamic context for provider caching.
        return LifeRequest(mode, model, system + if (main) "\n$persona" else "", context, maxOutputTokens)
    }
}
