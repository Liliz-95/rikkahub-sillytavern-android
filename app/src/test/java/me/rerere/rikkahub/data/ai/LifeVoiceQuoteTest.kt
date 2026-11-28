package me.rerere.rikkahub.data.ai

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import org.junit.Assert.*
import org.junit.Test

class LifeVoiceQuoteTest {
    @Test fun explicitQuoteExpandsOnlyOwningUserMessageWithoutMutatingStoredReply() {
        val stored = UIMessage.user("用户回复").copy(annotations = listOf(UIMessageAnnotation.LifeVoiceQuote("voice", "role", "原始语音文字", 0)))
        val outgoing = stored.expandLifeVoiceQuote("role")
        assertTrue(outgoing.toText().contains("1970-01-01T00:00:00Z"))
        assertTrue(outgoing.toText().contains("原始语音文字"))
        assertTrue(outgoing.toText().endsWith("用户回复"))
        assertEquals("用户回复", stored.toText())
        assertEquals(stored, stored.expandLifeVoiceQuote("other-role"))
    }
}
