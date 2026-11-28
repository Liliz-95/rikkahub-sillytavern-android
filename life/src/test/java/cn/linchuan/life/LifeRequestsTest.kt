package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class LifeRequestsTest {
    private val state = LifeState("role", enabled = true, events = listOf(LifeEvent("e", "role", "会议", 10, 20,
        outcome = HiddenOutcome(50, OutcomeLevel.GOOD, "NEVER_VISIBLE", 0))))

    @Test fun independentModelAndContextBoundaries() {
        LifeMode.entries.forEach { mode ->
            val request = LifeRequests.build(mode, "main", "fast", "PERSONA", state, 15, selectedEvidence = "Selected evidence")
            assertFalse(request.context.contains("NEVER_VISIBLE"))
            assertFalse(request.context.contains("roll"))
            assertTrue(request.tools.isEmpty())
            val main = mode in setOf(LifeMode.FRONT_CHAT, LifeMode.MAIN_ACTION, LifeMode.MAIN_REFLECT)
            assertEquals(if (main) "main" else "fast", request.modelId)
            assertEquals(main, request.system.contains("PERSONA"))
        }
    }

    @Test fun foregroundNeverReceivesSelectedEvidenceAndHasBoundedSnapshot() {
        val request = LifeRequests.build(LifeMode.FRONT_CHAT, "main", "fast", "p", state, 15,
            selectedEvidence = "PRIVATE_EVIDENCE".repeat(1000))
        assertFalse(request.context.contains("PRIVATE_EVIDENCE"))
        assertTrue(request.context.length <= 300)
    }

    @Test(expected = IllegalArgumentException::class)
    fun missingFastModelCannotSilentlyUseMain() {
        LifeRequests.build(LifeMode.FAST_DAY, "main", "", "p", state, 15)
    }
}
