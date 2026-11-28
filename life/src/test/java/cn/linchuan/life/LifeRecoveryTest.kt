package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class LifeRecoveryTest {
    private val now=Instant.parse("2026-11-29T01:00:00Z").toEpochMilli()
    private val state=LifeState("r",enabled=true,configuration=LifeConfiguration(zoneId="UTC",fastModelId="fast"))
    private val failed=LifeRun("old","r","2026-11-29","FAST_DAY",0,0,5465,status="FAILED",privateInput=List(16) { 50 }.joinToString(",","[","]"),httpStatus=400)
    @Test fun wrongDayChangedModelAndMissingOriginalPlanAreExplicitlyRejected() {
        assertEquals("DATE_MISMATCH",LifeRecoveryPolicy.assess(state,failed.copy(day="2026-11-28"),listOf(failed),now).code)
        assertEquals("CONFIG_CHANGED",LifeRecoveryPolicy.assess(state.copy(epoch=1,configVersion=1),failed,listOf(failed),now).code)
        assertEquals("ORIGINAL_PLAN_MISSING",LifeRecoveryPolicy.assess(state,failed.copy(privateInput=""),listOf(failed),now).code)
        assertTrue(LifeRecoveryPolicy.assess(state,failed,listOf(failed),now).allowed)
    }
    @Test fun diagnosticsAndFailuresConsumeCallsAndUnknownReservationIsNeverReleased() {
        val diagnostic=failed.copy(id="diagnostic",purpose="DIAGNOSTIC",reservedTokens=760,status="COMPLETED",actualTokens=305)
        val capped=state.copy(configuration=state.configuration.copy(fastDailyCalls=2))
        val result=LifeRecoveryPolicy.assess(capped,failed,listOf(failed,diagnostic),now)
        assertEquals("CALL_BUDGET_EXHAUSTED",result.code)
        assertEquals(2,result.callsUsed)
        assertEquals(5770L,result.tokensUsed)
        val tokens=state.copy(configuration=state.configuration.copy(fastDailyTokens=10000))
        assertEquals("TOKEN_BUDGET_EXHAUSTED",LifeRecoveryPolicy.assess(tokens,failed,listOf(failed,diagnostic),now).code)
    }
    @Test fun rejectedClicksAreNotPaidAttemptsAndRecoveryRemainsOneShot() {
        val rejected=failed.copy(id="rejected",status="REJECTED",actualTokens=0,retryOf=failed.id)
        assertTrue(LifeRecoveryPolicy.assess(state,failed,listOf(failed,rejected),now).allowed)
        assertEquals("ALREADY_RETRIED",LifeRecoveryPolicy.assess(state,failed,listOf(failed,rejected.copy(status="FAILED",actualTokens=null)),now).code)
        assertEquals("DAY_ALREADY_COMPLETED",LifeRecoveryPolicy.assess(state,failed,listOf(failed,failed.copy(id="done",status="COMPLETED")),now).code)
    }
}
