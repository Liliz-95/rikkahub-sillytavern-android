package cn.linchuan.life

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

@Serializable
enum class FollowUpStatus { HIDDEN, OPEN, ACCEPTED, DECLINED, EXPIRED, CANCELLED }
@Serializable
data class LifeFollowUp(val id: String, val roleId: String, val sourceEventId: String, val sourceFingerprint: String,
    val kind: String, val summary: String, val contactId: String?, val topic: String, val createdAt: Long,
    val expiresAt: Long, val proposedStart: Long? = null, val proposedEnd: Long? = null,
    val requiresUserAgreement: Boolean = false, val status: FollowUpStatus = FollowUpStatus.HIDDEN,
    val version: Long = 0, val acceptedEventId: String? = null, val closedAt: Long? = null) {
    init {
        require(id.isNotBlank() && roleId.isNotBlank() && sourceEventId.isNotBlank() && sourceFingerprint.length == 64)
        require(kind.length in 1..60 && summary.length in 1..500 && topic.length in 1..100 && expiresAt > createdAt && version >= 0)
        require((proposedStart == null && proposedEnd == null) || (proposedStart != null && proposedEnd != null && proposedEnd > proposedStart))
    }
}
@Serializable
data class FollowUpLimits(val autoPerDay: Int = 2, val unresolved: Int = 5, val declineCooldownDays: Int = 30) {
    init { require(autoPerDay in 0..20 && unresolved in 0..50 && declineCooldownDays in 0..365) }
}
data class VisibleFollowUp(val id: String, val kind: String, val summary: String, val contactId: String?,
    val expiresAt: Long, val proposedStart: Long?, val proposedEnd: Long?, val version: Long, val requiresUserAgreement: Boolean)
data class FollowUpAcceptance(val life: LifeState, val offers: List<LifeFollowUp>)

object LifeFollowUpEngine {
    fun fingerprint(event: LifeEvent): String = MessageDigest.getInstance("SHA-256")
        .digest(Json.encodeToString(event.copy(status = EventStatus.PLANNED)).toByteArray())
        .joinToString("") { "%02x".format(it) }

    fun create(life: LifeState, offers: List<LifeFollowUp>, proposal: LifeFollowUp, now: Long,
        limits: FollowUpLimits = FollowUpLimits()): List<LifeFollowUp> {
        require(life.enabled)
        val latest = advance(life, offers, now)
        require(proposal.roleId == life.roleId && proposal.status == FollowUpStatus.HIDDEN && proposal.acceptedEventId == null)
        val same = latest.find { it.id == proposal.id }
        if (same != null) { require(same.copy(status = FollowUpStatus.HIDDEN, version = 0, closedAt = null, acceptedEventId = null) == proposal); return latest }
        val source = life.events.first { it.id == proposal.sourceEventId }
        require(source.category == "ACTIVITY" && (source.important || source.outcome != null) &&
            source.status in setOf(EventStatus.PLANNED, EventStatus.RUNNING, EventStatus.COMPLETED))
        require(proposal.sourceFingerprint == fingerprint(source) && proposal.createdAt == now && proposal.expiresAt > maxOf(now, source.endsAt))
        require(proposal.proposedStart == null || proposal.proposedStart >= maxOf(now, source.endsAt))
        require(latest.none { it.roleId == life.roleId && it.sourceEventId == source.id })
        val roleOffers = latest.filter { it.roleId == life.roleId }
        val zone = ZoneId.of(life.configuration.zoneId)
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (roleOffers.count { Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() == day } >= limits.autoPerDay ||
            roleOffers.count { it.status in setOf(FollowUpStatus.HIDDEN, FollowUpStatus.OPEN) } >= limits.unresolved) return latest
        if (roleOffers.any { it.status == FollowUpStatus.DECLINED && it.contactId == proposal.contactId && it.topic == proposal.topic &&
            it.closedAt != null && now - it.closedAt < limits.declineCooldownDays * 86400000L }) return latest
        return advance(life, latest + proposal, now)
    }

    fun advance(life: LifeState, offers: List<LifeFollowUp>, now: Long): List<LifeFollowUp> = offers.map { offer ->
        if (offer.roleId != life.roleId || offer.status !in setOf(FollowUpStatus.HIDDEN, FollowUpStatus.OPEN)) offer else {
            val source = life.events.find { it.id == offer.sourceEventId }
            val status = when {
                source == null || source.status in setOf(EventStatus.CANCELLED, EventStatus.FAILED, EventStatus.SKIPPED) ||
                    fingerprint(source) != offer.sourceFingerprint -> FollowUpStatus.CANCELLED
                now >= offer.expiresAt || offer.proposedEnd != null && now >= offer.proposedEnd -> FollowUpStatus.EXPIRED
                source.status == EventStatus.COMPLETED && now >= source.endsAt -> FollowUpStatus.OPEN
                else -> FollowUpStatus.HIDDEN
            }
            if (status == offer.status) offer else offer.copy(status = status, version = offer.version + 1,
                closedAt = if (status in setOf(FollowUpStatus.CANCELLED, FollowUpStatus.EXPIRED)) now else null)
        }
    }

    fun visible(life: LifeState, offers: List<LifeFollowUp>, now: Long): List<VisibleFollowUp> =
        advance(life, offers, now).filter { it.roleId == life.roleId && it.status == FollowUpStatus.OPEN }
            .sortedBy { it.expiresAt }.take(3).map { VisibleFollowUp(it.id, it.kind, it.summary, it.contactId, it.expiresAt,
                it.proposedStart, it.proposedEnd, it.version, it.requiresUserAgreement) }

    fun decline(life: LifeState, offers: List<LifeFollowUp>, id: String, expectedVersion: Long, now: Long): List<LifeFollowUp> {
        val latest = advance(life, offers, now)
        val offer = latest.first { it.id == id && it.roleId == life.roleId }
        if (offer.status == FollowUpStatus.DECLINED) return latest
        require(offer.status == FollowUpStatus.OPEN && offer.version == expectedVersion)
        return latest.map { if (it.id == id) it.copy(status = FollowUpStatus.DECLINED, closedAt = now, version = it.version + 1) else it }
    }

    /** The boolean must come from explicit user agreement evidence, never merely a COMPLETE communication tag. */
    fun accept(life: LifeState, offers: List<LifeFollowUp>, id: String, expectedVersion: Long, event: LifeEvent,
        userAgreement: Boolean, now: Long): FollowUpAcceptance {
        val latest = advance(life, offers, now)
        val offer = latest.first { it.id == id && it.roleId == life.roleId }
        if (offer.status == FollowUpStatus.ACCEPTED) {
            require(offer.acceptedEventId == event.id)
            return FollowUpAcceptance(life, latest)
        }
        require(offer.status == FollowUpStatus.OPEN && offer.version == expectedVersion && event.startsAt >= now)
        require(!offer.requiresUserAgreement || userAgreement)
        require(offer.proposedStart == null || event.startsAt >= offer.proposedStart)
        require(offer.proposedEnd == null || event.endsAt <= offer.proposedEnd)
        require(event.roleId == life.roleId && event.id == "${offer.id}:accepted")
        val accepted = EventEngine.acceptPlannedEvent(life, life.epoch, life.configVersion, event)
        require(accepted.events.any { it.id == event.id })
        return FollowUpAcceptance(accepted, latest.map { if (it.id == id) it.copy(status = FollowUpStatus.ACCEPTED,
            acceptedEventId = event.id, version = it.version + 1, closedAt = now) else it })
    }
}
