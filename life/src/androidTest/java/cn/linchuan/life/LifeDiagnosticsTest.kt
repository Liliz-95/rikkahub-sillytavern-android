package cn.linchuan.life

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LifeDiagnosticsTest {
    @Test fun interruptedRunGetsTerminalStatusWithoutReleasingReservationOrReplaying() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, LifeDatabase::class.java).build()
        try {
            val repository = LifeRepository(db)
            repository.change("r") { it.copy(enabled = true) }
            val run = LifeRun("interrupted", "r", "day", "FAST_DAY", 0, 0, 700, purpose = "DIAGNOSTIC", createdAt = 1)
            assertTrue(repository.reserve(run, 3, 1000))
            repository.startRun(run.id, "model", "fast", "provider", 100, 128)
            db.dao().update(db.dao().run(run.id)!!.copy(startedAt = 1))
            repository.expireRuns(200000)
            val final = db.dao().run(run.id)!!
            assertEquals("FAILED", final.status)
            assertEquals("INTERRUPTED_UNCERTAIN", final.errorCode)
            assertNull(final.actualTokens)
            assertFalse(repository.reserve(run.copy(id = "extra"), 3, 1000))
            assertTrue(repository.states.first().single().events.isEmpty())
        } finally { db.close() }
    }
    @Test fun responseUsageAndIdentitySurviveOutputFailureAndNoHiddenInputInOverview() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, LifeDatabase::class.java).build()
        try {
            val repository = LifeRepository(db)
            repository.change("r") { it.copy(enabled = true) }
            val run = LifeRun("run", "r", "day", "FAST_DAY", 0, 0, 4600, privateInput = "PRIVATE_DICE_FIXTURE", createdAt = 1)
            assertTrue(repository.reserve(run, 3, 10000))
            repository.startRun(run.id, "uuid", "fixture-fast-model", "provider", 2000, 2048)
            repository.receiveRun(run.id, "provider-fixture-request", 100, 20)
            repository.failRun(run.id, "OUTPUT_INVALID", "阶段=OUTPUT_VALIDATION；异常类型=JsonDecodingException；未记录响应原文。")
            val row = db.dao().run(run.id)!!
            assertEquals("FAILED", row.status)
            assertEquals(120, row.actualTokens)
            assertEquals("provider-fixture-request", row.requestId)
            assertNotNull(row.startedAt)
            assertNotNull(row.finishedAt)
            assertTrue(repository.states.first().single().events.isEmpty())
            val summary = repository.runs("r").first().single()
            assertEquals("fixture-fast-model", summary.modelName)
            assertFalse(summary.toString().contains("PRIVATE_DICE_FIXTURE"))
            assertFalse(repository.complete(run.id, 120, emptyList()))
        } finally { db.close() }
    }

    @Test fun diagnosticSharesBudgetWithoutInitializingDayAndManualRecoveryRetainsOldChargeAndDice() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, LifeDatabase::class.java).build()
        try {
            val repository = LifeRepository(db)
            repository.change("r") { it.copy(enabled = true) }
            val parent = LifeRun("legacy", "r", "day", "FAST_DAY", 0, 0, 400, privateInput = "[42]")
            assertTrue(repository.reserve(parent, 3, 2000))
            val test = parent.copy(id = "test", purpose = "DIAGNOSTIC", privateInput = "", createdAt = 1)
            assertTrue(repository.reserve(test, 3, 2000))
            repository.startRun(test.id, "model", "fast", "provider", 100, 128)
            repository.receiveRun(test.id, "test-request", 80, 2)
            assertTrue(repository.complete(test.id, 82, emptyList()))
            assertEquals("", repository.states.first().single().lastPlannedDay)
            val source = repository.retrySource(parent.id, "r", "day", 0, 0)!!
            val retry = parent.copy(id = "retry", retryOf = source.id, privateInput = source.privateInput, createdAt = 2)
            assertTrue(repository.reserve(retry, 3, 2000))
            assertEquals("[42]", db.dao().run(retry.id)!!.privateInput)
            assertEquals("FAILED", db.dao().run(parent.id)!!.status)
            assertNull(db.dao().run(parent.id)!!.actualTokens)
            assertFalse(repository.reserve(retry.copy(id = "duplicate"), 10, 10000))
            assertFalse(repository.reserve(parent.copy(id = "fourth", purpose = "DIAGNOSTIC"), 3, 2000))
            assertNull(repository.retrySource(parent.id, "r", "tomorrow", 0, 0))
            assertNull(repository.retrySource(parent.id, "r", "day", 1, 1))
        } finally { db.close() }
    }

    @Test fun unknownUsageStaysUnknownAndRejectedCallsDoNotConsumeBudget() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, LifeDatabase::class.java).build()
        try {
            val repository = LifeRepository(db)
            repository.change("r") { it.copy(enabled = true) }
            val run = LifeRun("unknown", "r", "day", "FAST_DAY", 0, 0, 700, purpose = "DIAGNOSTIC", createdAt = 1)
            repository.rejectRun(run.copy(id = "not-sent"), "CONFIG_INVALID")
            assertTrue(repository.reserve(run, 1, 1000))
            repository.startRun(run.id, "model", "fast", "provider", 100, 128)
            repository.receiveRun(run.id, "response-no-usage", null, null)
            assertTrue(repository.complete(run.id, 700, emptyList()))
            assertNull(db.dao().run(run.id)!!.actualTokens)
            assertFalse(repository.reserve(run.copy(id = "over-budget"), 5, 1000))
            assertEquals(0, db.dao().run("not-sent")!!.actualTokens)
        } finally { db.close() }
    }
}
