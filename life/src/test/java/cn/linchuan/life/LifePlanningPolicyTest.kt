package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class LifePlanningPolicyTest {
    @Test fun fastModelsNeverAcceptDiscretionaryWeekendOrWeekdayPlans() {
        for (mode in listOf(LifeMode.FAST_DAY, LifeMode.FAST_WEEK)) {
            for (kind in listOf(LifeActivityType.LEISURE, LifeActivityType.SOCIAL, LifeActivityType.ERRAND, LifeActivityType.EXERCISE, LifeActivityType.MEAL, LifeActivityType.SLEEP)) {
                assertFalse(LifePlanningPolicy.canSchedule(mode, kind, rigid = false))
                assertFalse(LifePlanningPolicy.canSchedule(mode, kind, rigid = true))
                assertTrue(LifePlanningPolicy.canSchedule(LifeMode.MAIN_ACTION, kind, rigid = false))
            }
        }
    }
    @Test fun onlyObjectiveCommitmentsAndNeutralHabitsEnterFastSchedule() {
        assertTrue(LifePlanningPolicy.canSchedule(LifeMode.FAST_WEEK, LifeActivityType.MEETING, rigid = true))
        assertFalse(LifePlanningPolicy.canSchedule(LifeMode.FAST_WEEK, LifeActivityType.MEETING, rigid = false))
        assertFalse(LifePlanningPolicy.canSchedule(LifeMode.FAST_DAY, LifeActivityType.MEAL, rigid = false))
        assertTrue(LifePlanningPolicy.canSchedule(LifeMode.FAST_DAY, LifeActivityType.MEAL, rigid = false, existingBinding = true))
        assertFalse(LifePlanningPolicy.canSchedule(LifeMode.MAIN_ACTION, LifeActivityType.OTHER, rigid = false, freeWindow = true))
    }
}
