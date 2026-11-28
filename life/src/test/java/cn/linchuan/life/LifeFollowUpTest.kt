package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class LifeFollowUpTest {
    private fun life() = LifeState("r", enabled = true, configuration = LifeConfiguration(zoneId = "UTC"),
        events = listOf(LifeEvent("source", "r", "模拟聚会", 100, 200,
            outcome = HiddenOutcome(42, OutcomeLevel.GOOD, "未来结果", 0), important = true)))
    private fun proposal(life: LifeState, id: String = "offer", sourceId: String = "source", now: Long = 10) =
        LifeFollowUp(id, "r", sourceId, LifeFollowUpEngine.fingerprint(life.events.first { it.id == sourceId }),
            "SOCIAL_INVITATION", "虚拟朋友提出下次同行，尚未接受", "friend", "exhibition", now, 100000000,
            proposedStart = if (now > 1000) now + 1000 else 1000, proposedEnd = if (now > 1000) now + 2000 else 2000)

    @Test fun sourceEndIsTheVisibilityBoundaryNotTheExistenceOfHiddenOffer() {
        val life = life()
        val offers = LifeFollowUpEngine.create(life, emptyList(), proposal(life), 10)
        assertEquals(FollowUpStatus.HIDDEN, offers.single().status)
        assertTrue(LifeFollowUpEngine.visible(EventEngine.advance(life, 199), offers, 199).isEmpty())
        val completed = EventEngine.advance(life, 200)
        assertEquals(1, LifeFollowUpEngine.visible(completed, offers, 200).size)
        assertEquals(FollowUpStatus.OPEN, LifeFollowUpEngine.advance(completed, offers, 200).single().status)
    }

    @Test fun sourceCancellationOrMaterialRescheduleInvalidatesHook() {
        val life = life()
        val offers = LifeFollowUpEngine.create(life, emptyList(), proposal(life), 10)
        assertEquals(FollowUpStatus.CANCELLED, LifeFollowUpEngine.advance(EventEngine.cancel(life, "source"), offers, 200).single().status)
        assertEquals(FollowUpStatus.CANCELLED, LifeFollowUpEngine.advance(EventEngine.reschedule(life, "source", 300, 400), offers, 200).single().status)
    }

    @Test fun acceptingCreatesExactlyOneFutureCommitmentAndDecliningCreatesNone() {
        val initial = life()
        val source = EventEngine.advance(initial, 300)
        val offers = LifeFollowUpEngine.advance(source, LifeFollowUpEngine.create(initial, emptyList(), proposal(initial), 10), 300)
        val event = LifeEvent("offer:accepted", "r", "模拟展览安排", 1100, 1200)
        val accepted = LifeFollowUpEngine.accept(source, offers, "offer", offers.single().version, event, false, 300)
        assertEquals(2, accepted.life.events.size)
        assertEquals(FollowUpStatus.ACCEPTED, accepted.offers.single().status)
        assertEquals(accepted, LifeFollowUpEngine.accept(accepted.life, accepted.offers, "offer", 0, event, false, 400))
        val declined = LifeFollowUpEngine.decline(source, offers, "offer", offers.single().version, 300)
        assertEquals(FollowUpStatus.DECLINED, declined.single().status)
        assertEquals(1, source.events.size)
    }

    @Test fun sharedInvitationNeedsExplicitAgreementNotACompletedCommunicationTag() {
        val initial = life()
        val source = EventEngine.advance(initial, 300)
        val offers = LifeFollowUpEngine.create(source, emptyList(), proposal(source, now = 300).copy(requiresUserAgreement = true), 300)
        val event = LifeEvent("offer:accepted", "r", "需要双方同意的模拟安排", 1100, 1200)
        try { LifeFollowUpEngine.accept(source, offers, "offer", offers.single().version, event, false, 300); fail() }
        catch (_: IllegalArgumentException) { }
        assertEquals(2, LifeFollowUpEngine.accept(source, offers, "offer", offers.single().version, event, true, 300).life.events.size)
    }

    @Test fun nativeCapsAndDeclineCooldownDoNotForceAStory() {
        val base = life()
        val events = (0..3).map { base.events.single().copy(id = "source$it") }
        val initial = base.copy(events = events)
        val limits = FollowUpLimits(autoPerDay = 2, unresolved = 5)
        var offers = emptyList<LifeFollowUp>()
        repeat(3) { index -> offers = LifeFollowUpEngine.create(initial, offers, proposal(initial, "offer$index", "source$index", 10), 10, limits) }
        assertEquals(2, offers.size)
        val completed = EventEngine.advance(initial, 300)
        offers = LifeFollowUpEngine.advance(completed, offers, 300)
        offers = LifeFollowUpEngine.decline(completed, offers, "offer0", offers.first().version, 300)
        val tomorrow = 86400000L
        val before = offers.size
        val blocked = LifeFollowUpEngine.create(completed, offers, proposal(completed, "new", "source3", tomorrow), tomorrow, limits)
        assertEquals(before, blocked.size)
    }
}
