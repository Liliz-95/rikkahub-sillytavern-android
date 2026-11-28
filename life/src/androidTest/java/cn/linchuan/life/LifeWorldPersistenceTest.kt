package cn.linchuan.life

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LifeWorldPersistenceTest {
    @Test fun shippedVersionFourSchemaMigratesWithoutRewritingUnknownRunHistory() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = "life-world-v4-migration.db"
        context.deleteDatabase(name)
        val schema = Json.parseToJsonElement(instrumentation.context.assets.open("cn.linchuan.life.LifeDatabase/4.json")
            .bufferedReader().use { it.readText() }).jsonObject.getValue("database").jsonObject
        val old = context.openOrCreateDatabase(name, 0, null)
        schema.getValue("entities").jsonArray.forEach { item ->
            val entity = item.jsonObject
            val table = entity.getValue("tableName").jsonPrimitive.content
            old.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            entity["indices"]?.jsonArray.orEmpty().forEach { index ->
                old.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        schema.getValue("setupQueries").jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
        old.execSQL("INSERT INTO life_state(roleId,payload) VALUES('r','{\"roleId\":\"r\"}')")
        old.execSQL("INSERT INTO life_run(id,roleId,day,mode,epoch,configVersion,reservedTokens,status) VALUES('legacy','r','day','FAST_DAY',0,0,4600,'RESERVED')")
        old.version = 4
        old.close()
        val db = LifeDatabase.open(context, name)
        try {
            val run = db.dao().run("legacy")!!
            assertEquals(4600, run.reservedTokens)
            assertEquals(0L, run.createdAt)
            assertNull(run.httpStatus)
            assertNull(run.reasoningLevel)
            assertNull(run.actualTokens)
            assertTrue(db.worldDao().worlds().isEmpty())
            assertEquals("AUTO", LifeRepository(db).states.first().single().configuration.fastReasoningLevel)
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun legacyLogicalVersionOneBackupStillRestoresWithoutInventingMoneyOrUsage() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        try {
            val repo = LifeRepository(db)
            repo.importBackup("""{"version":1,"states":[{"roleId":"r","enabled":true}],"runs":[]}""")
            assertFalse(repo.states.first().single().enabled)
            assertTrue(db.worldDao().worlds().isEmpty())
            assertEquals("AUTO", repo.states.first().single().configuration.mainReasoningLevel)
        } finally { db.close() }
    }

    @Test fun runEventsEconomyAndProgressCommitAndRollbackAsOneTransaction() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        try {
            val world = LifeWorldRepository(db)
            val repo = LifeRepository(db)
            val now = System.currentTimeMillis()
            world.initializeLinchuan("r", now)
            val state = repo.change("r") { EventEngine.setEnabled(it, true) }
            val run = LifeRun("main", "r", "day", "MAIN_ACTION", state.epoch, state.configVersion, 1000)
            assertTrue(repo.reserve(run, 5, 10000))
            val event = LifeEvent("book-event", "r", "阅读", now + 1000, now + 2000,
                outcome = HiddenOutcome(42, OutcomeLevel.GOOD, "模拟阅读顺利", state.configVersion))
            val commands = listOf(LifeWorldCommand("TRANSFER", "transfer", fromAccount = "reserve", toAccount = "household", amountCents = 100),
                LifeWorldCommand("CREATE_TRACK", "book", name = "模拟书籍", kind = "BOOK"),
                LifeWorldCommand("START_TRACK", "start", targetId = "book"))
            val binding = LifeEventBinding(event.id, trackId = "main:world:book", ruleSnapshot = LifeProgressRule())
            assertTrue(repo.complete(run.id, 100, listOf(event), worldCommands = commands, worldBindings = listOf(binding)))
            assertFalse(repo.complete(run.id, 100, listOf(event), worldCommands = commands, worldBindings = listOf(binding)))
            repo.snapshot("r", now + 3000)
            repo.snapshot("r", now + 4000)
            assertEquals(EventStatus.PLANNED, repo.states.first().single().events.single().status)
            assertEquals(0, world.overview("r").first().tracks.single().current)
            repo.advanceAll(now + 3000)
            repo.advanceAll(now + 4000)
            assertEquals(30, world.overview("r").first().tracks.single().current)
            assertEquals(10, db.worldDao().ledger("r").size)
            assertNotNull(world.read("r").bindings.single().settlement)
            val failed = run.copy(id = "bad")
            assertTrue(repo.reserve(failed, 5, 10000))
            val before = world.read("r")
            try {
                repo.complete(failed.id, 100, listOf(event.copy(id = "bad-event", startsAt = now + 5000, endsAt = now + 6000)), worldCommands = listOf(
                    LifeWorldCommand("TRANSFER", "valid", fromAccount = "reserve", toAccount = "household", amountCents = 100),
                    LifeWorldCommand("SET_BALANCE", "invalid", amountCents = 999999)))
                fail("Unknown command must reject the whole batch")
            } catch (_: IllegalStateException) { }
            assertEquals(before, world.read("r"))
            assertTrue(repo.states.first().single().events.none { it.id == "bad-event" })
            assertEquals("RESERVED", db.dao().run("bad")!!.status)
        } finally { db.close() }
    }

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
            assertEquals(3, Json.parseToJsonElement(backup).let { (it as kotlinx.serialization.json.JsonObject)["version"].toString().toInt() })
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
