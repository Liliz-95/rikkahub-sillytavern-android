package me.rerere.rikkahub.data.sync

import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.tts.provider.TTSProviderSetting

/** Ordinary archives retain provider selection/voice configuration, never the mailbox provider's key. */
internal fun Settings.withoutMailboxSecrets(): Settings = copy(ttsProviders = ttsProviders.map {
    if (it is TTSProviderSetting.ElevenLabs) it.copy(apiKey = "") else it
})
