package cn.linchuan.life

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class LifeJointTest {
    @Test fun hugeCandidateKeepsCanonicalReferencesAndDigestWithoutOversizeBlob() {
        val indexed = JointEngine.index(state(), "w", listOf(JointMessage("large", "USER", "画展" + "x".repeat(100000))), 100)
        val candidate = indexed.candidates.single()
        assertEquals(listOf("large"), candidate.hitIds)
        assertTrue(candidate.deferredCharacters > 40000)
        assertEquals("large", candidate.evidence.single().id)
        assertTrue(candidate.evidence.single().digest.isNotBlank())
        assertTrue(candidate.evidence.single().text.isEmpty())
        assertTrue(JointEngine.batch(indexed, 50000).isEmpty())
        assertEquals(0L, indexed.cursor)
    }
    @Test fun restoringWindowBaselineDoesNotCountOldHistoryOrForceCall() {
        val baseline = JointEngine.index(state(), "old-window", messages(100), 100, baseline = true)
        assertEquals(0L, baseline.sequence)
        assertTrue(baseline.candidates.isEmpty())
        assertFalse(JointEngine.due(baseline, 99999999))
        val next = JointEngine.index(baseline, "old-window", messages(100) + JointMessage("new", "USER", "画展"), 200)
        assertEquals(1L, next.sequence)
        assertFalse(JointEngine.due(next, 200))
        assertEquals(listOf("new"), next.candidates.single().hitIds)
    }
    private fun state() = JointState(items = listOf(JointItem("i", JointKind.DECISION, "我想周末一起看展", "有兴趣", "想听听你的意见", 0, 99999999,
        "未回复就暂不安排", keywords = listOf("Ａ B展", "画展"))))
    private fun messages(count: Int, hit: Int = 6) = (0 until count).map {
        JointMessage("m$it", if (it % 2 == 0) "USER" else "ASSISTANT", if (it == hit) "a\u3000b展怎么样" else "普通内容$it")
    }
    private fun result(candidate: JointCandidate, tag: JointTag = JointTag.DISCUSSING, sufficient: Boolean = true) =
        JointClassification(candidate.id, candidate.revision, candidate.itemVersion, tag, "正在讨论", candidate.hitIds, sufficient)

    @Test fun unicodeKeywordAndSameWindowFiveEachSide() {
        val indexed = JointEngine.index(state(), "w1", messages(14), 100)
        assertEquals((1..11).map { "m$it" }, indexed.candidates.single().evidence.map { it.id })
        val two = JointEngine.index(indexed, "w2", listOf(JointMessage("x", "USER", "画展")), 100)
        assertEquals(2, two.candidates.size)
        assertEquals(listOf("x"), two.candidates.last().evidence.map { it.id })
        assertEquals(two, Json.decodeFromString<JointState>(Json.encodeToString(two)))
    }

    @Test fun suffixExtendsWithoutCountingStreamEditsAsNewMessages() {
        val partial = JointEngine.index(state(), "w", messages(7), 100)
        val edited = JointEngine.index(partial, "w", messages(7).map { if (it.id == "m6") it.copy(text = "画展好像不错") else it }, 110)
        assertEquals(partial.sequence, edited.sequence)
        assertTrue(edited.candidates.single().revision > partial.candidates.single().revision)
        val full = JointEngine.index(edited, "w", messages(14), 120)
        assertEquals(11, full.candidates.single().evidence.size)
        assertEquals(partial.candidates.single().id, full.candidates.single().id)
        assertEquals(14L, full.sequence)
    }

    @Test fun overlappingHitsMergeAndDeletedHitRemovesCandidate() {
        val msgs = messages(18).map { if (it.id == "m12") it.copy(text = "画展") else it }
        val indexed = JointEngine.index(state(), "w", msgs, 100)
        assertEquals(1, indexed.candidates.size)
        assertEquals(17, indexed.candidates.single().evidence.size)
        assertEquals(17, indexed.candidates.single().evidence.map { it.id }.distinct().size)
        assertTrue(JointEngine.index(indexed, "w", msgs.filterNot { it.id in setOf("m6", "m12") }, 200).candidates.isEmpty())
    }

    @Test fun batchCountAndTwoHoursOnlyWithCandidates() {
        val small = JointEngine.index(state(), "w", messages(7), 100)
        assertFalse(JointEngine.due(small, 101))
        assertTrue(JointEngine.due(small, 7200100))
        assertTrue(JointEngine.due(JointEngine.index(state(), "w", messages(22), 100), 100))
        assertFalse(JointEngine.due(JointEngine.index(state(), "w", messages(22, -1), 100), 99999999))
    }

    @Test fun oversizedEvidenceRemainsPendingWithoutCursorAdvance() {
        val state = JointEngine.index(state(), "w", listOf(JointMessage("huge", "USER", "画展" + "x".repeat(20000))), 100)
        assertTrue(JointEngine.batch(state, 1000).isEmpty())
        assertEquals(0L, state.cursor)
        assertEquals(1, state.candidates.size)
    }

    @Test fun manualChangeWinsOverOldCallback() {
        val indexed = JointEngine.index(state(), "w", messages(14), 100)
        val stale = result(indexed.candidates.single())
        val manual = JointEngine.put(indexed, indexed.items.single().copy(tag = JointTag.COMPLETE), 0)
        val completed = JointEngine.apply(manual, listOf(stale), indexed.sequence)
        assertEquals(JointTag.COMPLETE, completed.items.single().tag)
        assertEquals(1L, completed.items.single().version)
    }

    @Test fun noEvidenceNoChangeAndSuccessfulDedup() {
        val indexed = JointEngine.index(state(), "w", messages(14), 100)
        val insufficient = JointEngine.apply(indexed, listOf(result(indexed.candidates.single(), sufficient = false)), indexed.sequence)
        assertEquals(JointTag.PENDING, insufficient.items.single().tag)
        assertEquals(indexed.sequence, insufficient.cursor)
        val applied = JointEngine.apply(indexed, listOf(result(indexed.candidates.single())), indexed.sequence)
        assertEquals(JointTag.DISCUSSING, applied.items.single().tag)
        assertEquals(applied, JointEngine.apply(applied, listOf(result(indexed.candidates.single())), indexed.sequence))
        assertEquals(applied, JointEngine.index(applied, "w", messages(14), 200))
    }

    @Test fun noticesStopAfterMentionAndOnlyThreeShortItemsInject() {
        val base = state().items.single()
        val state = JointState(items = (0..5).map { base.copy(id = "$it", kind = JointKind.NOTICE, tag = if (it < 2) JointTag.MENTIONED else JointTag.PENDING) })
        val injection = JointEngine.injection(state, 100)
        assertEquals(3, injection.lines().size)
        assertFalse(injection.contains("MENTIONED"))
    }
}
