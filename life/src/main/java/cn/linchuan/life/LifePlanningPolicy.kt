package cn.linchuan.life

object LifePlanningPolicy {
    /** Fast models establish objective constraints, never accept discretionary plans for the main model. */
    fun canSchedule(mode: LifeMode, kind: LifeActivityType, rigid: Boolean, freeWindow: Boolean = false,
        existingBinding: Boolean = false, specificPlace: Boolean = false): Boolean = when (mode) {
        LifeMode.MAIN_ACTION -> !freeWindow
        LifeMode.FAST_DAY -> freeWindow || existingBinding || (!specificPlace && kind in setOf(LifeActivityType.MEAL, LifeActivityType.SLEEP)) ||
            (rigid && kind in setOf(LifeActivityType.WORK, LifeActivityType.MEETING, LifeActivityType.TRAVEL))
        LifeMode.FAST_WEEK -> rigid && kind in setOf(LifeActivityType.WORK, LifeActivityType.MEETING, LifeActivityType.TRAVEL)
        else -> false
    }
}
