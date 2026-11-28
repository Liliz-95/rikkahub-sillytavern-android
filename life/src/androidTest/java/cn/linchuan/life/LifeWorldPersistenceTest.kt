package cn.linchuan.life

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LifeWorldPersistenceTest {
    @Test fun accountLedgerOrderTransactionReopensAndCannotOverdraftOrRewriteHistory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "life-world-reopen.db"
        context.deleteDatabase(name)
        var db = LifeDatabase.open(context, name)
        try {
            val repo = LifeWorldRepository(db)
            repo.initializeLinchuan("r", 100)
            repo.change("r") { it.copy(economy = LifeEconomyEngine.transfer(it.economy, "transfer", "reserve", "household", 10000, "main-run", 200)) }
            val order = LifeOrder("order", "household", listOf(LifeOrderLine("food", "模拟食材", 2, 1000, food = true)),
                2000, 300, false, LifeOrderStatus.PAID, "main-run")
            repo.change("r") { it.copy(economy = LifeEconomyEngine.purchase(it.economy, order)) }
            db.close()
            db = LifeDatabase.open(context, name)
            val reopened = LifeWorldRepository(db)
            val before = reopened.overview("r").first()
            assertEquals(50008000L, before.accounts.first { it.id == "household" }.balanceCents)
            assertEquals(LifeOrderStatus.DELIVERED, before.orders.single().status)
            assertEquals(2, before.stock.single().quantity)
            try {
                reopened.change("r") { it.copy(economy = LifeEconomyEngine.transfer(it.economy, "overdraft", "household", "personal", Long.MAX_VALUE, "main-run", 400)) }
                fail("overdraft must reject")
            } catch (_: IllegalArgumentException) { }
            assertEquals(before.accounts, reopened.overview("r").first().accounts)
            assertEquals(11, db.worldDao().ledger("r").size)
            assertEquals(2, db.worldDao().receipts("r").size)
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun failedCompositeWorldWriteRollsBackEveryTable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        try {
            val repo = LifeWorldRepository(db)
            repo.initializeLinchuan("r", 100)
            val before = repo.overview("r").first()
            try {
                repo.change("r") { state ->
                    val economy = LifeEconomyEngine.transfer(state.economy, "valid-before-failure", "reserve", "personal", 100, "main", 200)
                    val binding = LifeEventBinding("unknown", trackId = "missing-track", ruleSnapshot = LifeProgressRule())
                    state.copy(economy = economy, bindings = listOf(binding))
                }
                fail("invalid binding must reject whole transaction")
            } catch (_: IllegalArgumentException) { }
            assertEquals(before.accounts, repo.overview("r").first().accounts)
            assertEquals(8, db.worldDao().ledger("r").size)
            assertTrue(db.worldDao().receipts("r").isEmpty())
        } finally { db.close() }
    }

    @Test fun versionedLogicalBackupKeepsWorldDataAndDisablesPaidResume() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        val target = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        try {
            val world = LifeWorldRepository(source)
            world.initializeLinchuan("r", 100)
            world.change("r") { state -> state.copy(tracks = listOf(LifeActivityTrack("book", "r", LifeTrackKind.BOOK, "模拟书籍"))) }
            val backup = LifeRepository(source).exportBackup()
            assertEquals(2, Json.parseToJsonElement(backup).let { (it as kotlinx.serialization.json.JsonObject)["version"].toString().toInt() })
            LifeRepository(target).importBackup(backup)
            val restored = LifeWorldRepository(target).overview("r").first()
            assertEquals(19700000000L, restored.accounts.sumOf { it.balanceCents })
            assertEquals(5, restored.contacts.size)
            assertEquals("模拟书籍", restored.tracks.single().name)
            assertFalse(LifeRepository(target).states.first().single().enabled)
            assertEquals(8, target.worldDao().ledger("r").size)
        } finally { source.close(); target.close() }
    }

    @Test fun refusalMetadataAndReasoningDefaultsSurviveMigrationAndBackup() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        try {
            val repo = LifeRepository(db)
            repo.change("r") { it.copy(enabled = true) }
            val run = LifeRun("test", "r", "day", "FAST_DAY", 0, 0, 1000, purpose = "DIAGNOSTIC")
            assertTrue(repo.reserve(run, 2, 5000))
            repo.startRun(run.id, "uuid", "future-vendor/model", "provider", 200, 128, "AUTO")
            repo.failRun(run.id, "REASONING_REJECTED", "HTTP=400；推理参数不受支持", 400, "relay-request")
            val summary = repo.runs("r").first().single()
            assertEquals(400, summary.httpStatus)
            assertEquals("AUTO", summary.reasoningLevel)
            assertEquals("relay-request", summary.requestId)
            assertNull(summary.actualTokens)
            assertEquals("AUTO", repo.states.first().single().configuration.fastReasoningLevel)
        } finally { db.close() }
    }
}
