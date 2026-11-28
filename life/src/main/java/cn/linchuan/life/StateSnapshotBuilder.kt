package cn.linchuan.life

object StateSnapshotBuilder {
    fun build(state: LifeState, now: Long): String {
        if (!state.enabled) return ""
        val visible = EventEngine.visibleEvents(state, now)
        val current = visible.filter { it.status == EventStatus.RUNNING && it.category != "FREE_WINDOW" }
        val past = visible.filter { it.status == EventStatus.COMPLETED && it.category != "FREE_WINDOW" }.sortedByDescending { it.endsAt }.take(2)
        val next = visible.filter { it.status == EventStatus.PLANNED && it.startsAt > now }.minByOrNull { it.startsAt }
        val lines = buildList {
            if (state.subjective.mood != null || state.subjective.intimacy != null) {
                add("我的主观状态：心情=${state.subjective.mood ?: "未设定"}，亲密度=${state.subjective.intimacy ?: "未设定"}；不因用户离线或拒绝扣分。")
            }
            add("模拟生活状态（不是现实定位或用户行为）")
            addAll(current.map { event ->
                val place = state.configuration.places.find { it.id == event.placeId }
                "当前：${event.title}，模拟地点=${place?.name ?: "未知"}，预计结束UTC毫秒=${event.endsAt}"
            })
            addAll(past.map { "已发生：${it.title} ${it.revealedSummary.orEmpty()}" })
            next?.let { add("下一安排：${it.title} ${it.revealedDescription.orEmpty()}，UTC毫秒=${it.startsAt}，结果未知") }
            if (current.isEmpty()) add("当前无已确认活动，不推断地点或同地状态。")
        }
        return lines.joinToString("\n").take(300)
    }
}
