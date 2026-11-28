package cn.linchuan.life

import org.junit.Assert.*
import org.junit.Test

class LifeFollowUpCommandsTest {
    private val source = LifeEvent("source", "r", "聚餐", 100, 200, status = EventStatus.COMPLETED, important = true)
    private val life = LifeState("r", enabled = true, events = listOf(source))
    private fun offer(user: Boolean = false) = LifeFollowUp("offer", "r", source.id, LifeFollowUpEngine.fingerprint(source), "SOCIAL", "可选展览", null, "展览",
        250, 10000, 1000, 2000, requiresUserAgreement = user, status = FollowUpStatus.OPEN)
    @Test fun counterofferRequiresObjectiveResponseAndThenMainAcceptance() {
        val counter = LifeFollowUpEngine.counter(life, listOf(offer()), LifeFollowUpDecision("offer", 0, "COUNTEROFFER", startsAt = 3000, endsAt = 4000), 300)
        assertTrue(counter.single().counterPending)
        val event = LifeEvent("offer:accepted", "r", "展览", 3000, 4000)
        try { LifeFollowUpEngine.accept(life, counter, "offer", 1, event, false, 400); fail() }
        catch (_: IllegalArgumentException) { }
        val response = LifeFollowUpEngine.respond(life, counter, LifeFollowUpResponse("offer", 1, true), 500)
        val accepted = LifeFollowUpEngine.accept(life, response, "offer", 2, event, false, 600)
        assertEquals(2, accepted.life.events.size)
        assertEquals(accepted, LifeFollowUpEngine.accept(accepted.life, accepted.offers, "offer", 2, event, false, 700))
    }
    @Test fun unconfirmedUserParticipationCreatesCommunicationItemInsteadOfCommitment() {
        val world = LifeWorldSave.empty("r").copy(offers = listOf(offer(user = true)))
        val result = LifeFollowUpTransactions.apply(life, world, "main", emptyList(), emptyList(),
            listOf(LifeFollowUpDecision("offer", 0, "ACCEPT")), emptyList(), 300)
        assertEquals(1, result.life.events.size)
        assertEquals(JointTag.PENDING, result.life.joint.items.single().tag)
        assertEquals(FollowUpStatus.OPEN, result.world.offers.single().status)
        val deferred = LifeFollowUpEngine.defer(life, world.offers, LifeFollowUpDecision("offer", 0, "DEFER", until = 800), 300)
        assertTrue(LifeFollowUpEngine.visible(life, deferred, 500).isEmpty())
        assertEquals(1, LifeFollowUpEngine.visible(life, deferred, 900).size)
    }
}
