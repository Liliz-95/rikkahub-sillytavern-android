package me.rerere.rikkahub.data.ai

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import java.time.Instant

/** Outgoing text only; the stored user reply, tools, system prefix and audio are untouched. */
internal fun UIMessage.expandLifeVoiceQuote(roleId: String): UIMessage {
    if (role != MessageRole.USER) return this
    val quote = annotations.filterIsInstance<UIMessageAnnotation.LifeVoiceQuote>().singleOrNull()
        ?.takeIf { it.roleId == roleId } ?: return this
    return copy(parts = listOf(UIMessagePart.Text("[用户明确引用的模拟语音｜${Instant.ofEpochMilli(quote.sentAt)}]\n${quote.text}\n[用户回复]\n")) + parts)
}
