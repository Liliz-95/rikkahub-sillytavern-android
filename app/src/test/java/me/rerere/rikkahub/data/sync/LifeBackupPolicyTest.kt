package me.rerere.rikkahub.data.sync

import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.tts.provider.TTSProviderSetting
import org.junit.Assert.*
import org.junit.Test

class LifeBackupPolicyTest {
    @Test fun backupPreservesVoiceSelectionButExcludesElevenLabsKey() {
        val provider = TTSProviderSetting.ElevenLabs(apiKey = "synthetic-not-a-real-key", voiceId = "voice-fixture")
        val settings = Settings(ttsProviders = listOf(provider))
        val backup = settings.withoutMailboxSecrets()
        val restored = backup.ttsProviders.single() as TTSProviderSetting.ElevenLabs
        assertEquals("", restored.apiKey)
        assertEquals(provider.id, restored.id)
        assertEquals("voice-fixture", restored.voiceId)
        assertEquals("synthetic-not-a-real-key", (settings.ttsProviders.single() as TTSProviderSetting.ElevenLabs).apiKey)
    }
}
