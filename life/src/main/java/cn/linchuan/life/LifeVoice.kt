package cn.linchuan.life

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/** Separate mailbox; never a queued foreground message and never automatically injected into chat. */
@Entity(tableName = "life_voice", indices = [Index(value = ["roleId", "day"])])
@Serializable
data class LifeVoice(@PrimaryKey val id: String, val roleId: String, val runId: String, val day: String,
    val epoch: Long, val text: String, val sentAt: Long, val placeId: String?, val reservedCharacters: Int,
    val status: String = "QUEUED", val audioPath: String? = null, val durationMillis: Long? = null,
    val read: Boolean = false, val errorCode: String? = null) {
    init {
        require(id.isNotBlank() && roleId.isNotBlank() && text.length in 1..2000 && reservedCharacters >= text.length)
        require(status in setOf("QUEUED", "GENERATING", "READY", "FAILED", "CANCELLED", "TEXT_ONLY"))
        require(durationMillis == null || durationMillis >= 0)
    }
}

/** A user-created chat reference; the mailbox and unread state remain independent. */
@Entity(tableName = "life_voice_reference")
@Serializable
data class LifeVoiceReference(@PrimaryKey val messageId: String, val conversationId: String,
    val voiceId: String, val roleId: String, val text: String, val sentAt: Long) {
    init { require(messageId.isNotBlank() && conversationId.isNotBlank() && voiceId.isNotBlank() && text.length in 1..2000) }
}
