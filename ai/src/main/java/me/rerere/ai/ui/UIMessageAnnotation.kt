package me.rerere.ai.ui

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed class UIMessageAnnotation {
    @Serializable
    @SerialName("life_voice_quote")
    data class LifeVoiceQuote(val voiceId: String, val roleId: String, val text: String, val sentAt: Long) : UIMessageAnnotation() {
        init { require(voiceId.isNotBlank() && roleId.isNotBlank() && text.length in 1..2000) }
    }
    @Serializable
    @SerialName("url_citation")
    data class UrlCitation(
        val title: String,
        val url: String
    ) : UIMessageAnnotation()
}
