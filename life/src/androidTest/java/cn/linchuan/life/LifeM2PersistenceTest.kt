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
class LifeM2PersistenceTest {
    @Test fun backgroundScopeDoesNotImplyCoLocationOrUserAgreement() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, LifeDatabase::class.java).build()
        try {
            val repository = LifeRepository(db)
            val state = repository.change("r") { it.copy(enabled = true, configuration = it.configuration.copy(
                sharedBackgroundEnabled = true, sharedBackgroundScope = "虚构共同用餐")) }
            val run = LifeRun("remote", "r", "day", "MAIN_ACTION", state.epoch, state.configVersion, 100)
            assertTrue(repository.reserve(run, 3, 1000))
            val now = System.currentTimeMillis()
            val event = LifeEvent("together", "r", "模拟共同背景", now + 1000, now + 2000, sharedBackground = true)
            try {
                repository.complete(run.id, 10, listOf(event))
                fail("remote state must reject co-located background")
            } catch (_: IllegalArgumentException) { }
            assertTrue(repository.states.first().single().events.isEmpty())
            assertEquals("RESERVED", db.dao().run(run.id)!!.status)
            val coLocated = repository.change("r") { LifeTaskClock.configure(it, it.configuration.copy(sharedBackgroundCoLocated = true)) }
            val allowed = run.copy(id = "co-located", epoch = coLocated.epoch, configVersion = coLocated.configVersion)
            assertTrue(repository.reserve(allowed, 3, 1000))
            assertTrue(repository.complete(allowed.id, 10, listOf(event)))
            val remote = repository.change("r") { LifeTaskClock.configure(it, it.configuration.copy(sharedBackgroundCoLocated = false)) }
            assertEquals(EventStatus.CANCELLED, remote.events.single().status)
        } finally { db.close() }
    }
    @Test fun largeWindowIndexUsesSmallRowsAndReopensWithoutBlobLimit() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "life-m2-large-index.db"
        context.deleteDatabase(name)
        var db = LifeDatabase.open(context, name)
        try {
            val references = (1..18000).map { JointMessageRef("message-$it", "a".repeat(64), it.toLong()) }
            LifeRepository(db).change("r") { it.copy(enabled = true, joint = JointState(windows = listOf(JointWindow("large", references)), sequence = 18000)) }
            assertTrue(db.dao().state("r")!!.payload.length < 10000)
            assertEquals(18000, db.dao().jointSources("r").size)
            assertTrue(LifeRepository(db).snapshot("r", 100).isNotBlank())
            assertEquals(18000, db.dao().jointSources("r").size)
            db.close()
            db = LifeDatabase.open(context, name)
            val restored = LifeRepository(db).states.first().single()
            assertEquals(references, restored.joint.windows.single().messages)
            assertEquals(18000L, restored.joint.sequence)
        } finally { db.close(); context.deleteDatabase(name) }
    }
    @Test fun evaluationAndEventSettlementRollBackTogetherOnStaleVersion() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, LifeDatabase::class.java).build()
        try {
            val repository = LifeRepository(db)
            val state = repository.change("r") { LifeExperience.enqueue(it.copy(enabled = true, events = listOf(
                LifeEvent("e", "r", "经历", 1, 2, status = EventStatus.COMPLETED, important = true))),
                ExperienceRequest("q", "source", "已揭晓事实", listOf("e"), 3), 3) }
            val run = LifeRun("run", "r", "2026-11-28", "MAIN_REFLECT", state.epoch, state.configVersion, 100)
            assertTrue(repository.reserve(run, 3, 1000))
            try {
                repository.complete(run.id, 10, emptyList(), evaluation = ExperienceDecision("q", 99, mood = 50, reason = "stale"))
                fail("stale state must reject entire transaction")
            } catch (_: IllegalArgumentException) { }
            assertEquals("RESERVED", db.dao().run(run.id)!!.status)
            assertEquals(1, repository.states.first().single().subjective.pending.size)
            assertTrue(repository.complete(run.id, 10, emptyList(), evaluation = ExperienceDecision("q", 0, mood = 73, reason = "自主判断")))
            assertFalse(repository.complete(run.id, 10, emptyList()))
            val final = repository.states.first().single()
            assertEquals(73, final.subjective.mood)
            assertEquals(listOf("e"), final.subjective.evaluations.single().eventIds)
            assertTrue(final.subjective.pending.isEmpty())
        } finally { db.close() }
    }

    @Test fun voiceIndependentBudgetDuplicateAndDisableGuards() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, LifeDatabase::class.java).build()
        try {
            val repository = LifeRepository(db)
            val state = repository.change("r") { it.copy(enabled = true, configuration = it.configuration.copy(
                voiceEnabled = true, voiceProviderId = "synthetic-provider", voiceDailyCharacters = 6)) }
            fun run(id: String) = LifeRun(id, "r", "2026-11-28", "MAIN_ACTION", state.epoch, state.configVersion, 100)
            assertTrue(repository.reserve(run("one"), 5, 1000))
            assertTrue(repository.complete("one", 10, emptyList(), voiceText = "测试留言"))
            assertFalse(repository.complete("one", 10, emptyList(), voiceText = "重复留言"))
            assertTrue(repository.reserve(run("two"), 5, 1000))
            assertTrue(repository.complete("two", 10, emptyList(), voiceText = "超出预算"))
            assertEquals(1, repository.voice.first().size)
            assertNotNull(repository.claimVoice("one:voice"))
            assertNull(repository.claimVoice("one:voice"))
            repository.change("r") { LifeTaskClock.configure(it, it.configuration.copy(voiceEnabled = false)) }
            assertFalse(repository.finishVoice("one:voice", "/synthetic/audio", 1000, null))
            val voice = repository.voice.first().single()
            assertEquals("CANCELLED", voice.status)
            assertNull(voice.audioPath)
            assertEquals("测试留言", voice.text)
            val reenabled = repository.change("r") { LifeTaskClock.configure(it, it.configuration.copy(voiceEnabled = true)) }
            val third = LifeRun("three", "r", "2026-11-29", "MAIN_ACTION", reenabled.epoch, reenabled.configVersion, 100)
            assertTrue(repository.reserve(third, 5, 1000))
            assertTrue(repository.complete("three", 10, emptyList(), voiceText = "失败原文"))
            assertNotNull(repository.claimVoice("three:voice"))
            assertTrue(repository.finishVoice("three:voice", null, null, "SYNTHESIS_FAILED"))
            assertFalse(repository.finishVoice("three:voice", "/fake/success", 1000, null))
            val failed = repository.voice.first().first { it.id == "three:voice" }
            assertEquals("FAILED", failed.status)
            assertEquals("失败原文", failed.text)
            assertNull(failed.audioPath)
        } finally { db.close() }
    }

    @Test fun m2BackupRestoresMailboxTextAndUnsettledCandidatesWithoutPaidResume() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        val target = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        try {
            val repository = LifeRepository(source)
            repository.change("r") {
                val item = JointItem("joint", JointKind.DECISION, "想约一个时间", "想一起", "听听意见", 0, 99999999, "不默认同意", keywords = listOf("时间"))
                it.copy(enabled = true, joint = JointEngine.index(JointState(items = listOf(item)), "window", listOf(JointMessage("message", "USER", "时间再看看")), 10))
            }
            source.dao().insertVoice(LifeVoice("v", "r", "run", "day", 0, "原始留言", 10, null, 4, status = "READY", audioPath = "/synthetic/audio", durationMillis = 1000))
            val restored = LifeRepository(target)
            restored.importBackup(repository.exportBackup())
            val state = restored.states.first().single()
            assertFalse(state.enabled)
            assertEquals(1L, state.epoch)
            assertEquals(1, state.joint.candidates.size)
            assertEquals(0L, state.joint.cursor)
            assertEquals("原始留言", restored.voice.first().single().text)
            assertEquals("TEXT_ONLY", restored.voice.first().single().status)
            assertNull(restored.voice.first().single().audioPath)
            assertNull(restored.claimVoice("v"))
        } finally { source.close(); target.close() }
    }
}
