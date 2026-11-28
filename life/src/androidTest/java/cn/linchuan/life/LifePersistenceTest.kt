package cn.linchuan.life

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import androidx.room.Room
import androidx.work.testing.TestListenableWorkerBuilder

@RunWith(AndroidJUnit4::class)
class LifePersistenceTest {
    @Test fun reopenTransactionsAndCallbackIdempotence() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase("life-test.db")
        fun open() = Room.databaseBuilder(context, LifeDatabase::class.java, "life-test.db")
            .addMigrations(LifeDatabase.MIGRATION_1_2, LifeDatabase.MIGRATION_2_3, LifeDatabase.MIGRATION_3_4, LifeDatabase.MIGRATION_4_5, LifeDatabase.MIGRATION_5_6, LifeDatabase.MIGRATION_6_7).build()
        var db = open()
        var repository = LifeRepository(db)
        repository.change("a") { EventEngine.setEnabled(it, true) }
        val run = LifeRun("day-a", "a", "2026-11-28", "FAST_DAY", 1, 0, 400)
        assertTrue(repository.reserve(run, 2, 1000))
        assertFalse(repository.reserve(run, 2, 1000))
        assertFalse(repository.reserve(run.copy(id = "another-day-call"), 2, 1000))
        val event = LifeEvent("meeting", "a", "会议", 100, 200,
            outcome = HiddenOutcome(42, OutcomeLevel.GOOD, "隐藏结果", 0))
        assertTrue(repository.complete(run.id, 300, listOf(event)))
        assertFalse(repository.complete(run.id, 300, listOf(event)))
        db.close()
        db = open()
        repository = LifeRepository(db)
        val restored = repository.advanceAll(150).single()
        assertEquals(EventStatus.RUNNING, restored.events.single().status)
        assertNull(EventEngine.visibleEvents(restored, 150).single().revealedSummary)
        assertEquals(EventStatus.COMPLETED, repository.advanceAll(250).single().events.single().status)
        assertEquals(1, repository.advanceAll(250).single().events.size)
        val late = run.copy(id = "late", mode = "MAIN_ACTION")
        assertTrue(repository.reserve(late, 2, 1000))
        repository.change("a") { EventEngine.setEnabled(it, false) }
        assertFalse(repository.complete(late.id, 100, emptyList()))
        db.close()
        context.deleteDatabase("life-test.db")
        Unit
    }

    @Test fun migrationPreservesVersionOneState() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase("life-migration-test.db")
        val old = context.openOrCreateDatabase("life-migration-test.db", 0, null)
        old.execSQL("CREATE TABLE life_state (roleId TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)")
        old.execSQL("INSERT INTO life_state VALUES ('a', '{\"roleId\":\"a\"}')")
        old.version = 1
        old.close()
        val db = Room.databaseBuilder(context, LifeDatabase::class.java, "life-migration-test.db")
            .addMigrations(LifeDatabase.MIGRATION_1_2, LifeDatabase.MIGRATION_2_3, LifeDatabase.MIGRATION_3_4, LifeDatabase.MIGRATION_4_5, LifeDatabase.MIGRATION_5_6, LifeDatabase.MIGRATION_6_7).build()
        db.openHelper.writableDatabase.query("SELECT payload FROM life_state WHERE roleId='a'").use {
            assertTrue(it.moveToFirst())
            assertTrue(it.getString(0).contains("roleId"))
        }
        db.close()
        context.deleteDatabase("life-migration-test.db")
    }

    @Test fun logicalBackupRestoresHistoryAndInvalidatesPaidCallbacks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        val target = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        try {
            val first = LifeRepository(source)
            first.change("a") { EventEngine.setEnabled(it, true) }
            val run = LifeRun("reserved", "a", "2026-11-28", "FAST_DAY", 1, 0, 400, privateInput = "[42]")
            assertTrue(first.reserve(run, 2, 1000))
            val copy = LifeRepository(target)
            copy.importBackup(first.exportBackup())
            val state = copy.advanceAll(100).single()
            assertFalse(state.enabled)
            assertEquals(2L, state.epoch)
            assertFalse(copy.complete(run.id, 100, emptyList()))
            assertFalse(copy.reserve(run, 2, 1000))
        } finally { source.close(); target.close() }
    }

    @Test fun workerCatchesUpPersistedEventsOnceWithoutModelsOrNotifications() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = LifeRepository(LifeDatabase.get(context))
        val roleId = "worker-${java.util.UUID.randomUUID()}"
        val now = System.currentTimeMillis()
        repository.change(roleId) {
            val enabled = EventEngine.setEnabled(it, true)
            EventEngine.acceptPlannedEvent(enabled, enabled.epoch, enabled.configVersion,
                LifeEvent("persisted-event", roleId, "合成恢复事件", now - 20000, now - 10000,
                    outcome = HiddenOutcome(42, OutcomeLevel.GOOD, "合成已揭晓结果", enabled.configVersion)))
        }
        TestListenableWorkerBuilder<LifeWorker>(context).build().doWork()
        TestListenableWorkerBuilder<LifeWorker>(context).build().doWork()
        val state = repository.advanceAll(now + 1000).first { it.roleId == roleId }
        assertEquals(1, state.events.size)
        assertEquals(EventStatus.COMPLETED, state.events.single().status)
        assertEquals("合成已揭晓结果", EventEngine.visibleEvents(state, now + 1000).single().revealedSummary)
        repository.change(roleId) { EventEngine.setEnabled(it, false) }
        Unit
    }
}
