package me.rerere.rikkahub.data.ai

import android.content.Context
import android.media.MediaMetadataRetriever
import cn.linchuan.life.LifeDatabase
import cn.linchuan.life.LifeRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.tts.model.TTSRequest
import me.rerere.tts.provider.TTSManager
import me.rerere.tts.provider.TTSProviderSetting
import org.koin.core.context.GlobalContext
import java.io.File
import java.security.MessageDigest

/** Runs inline in an existing MAIN_ACTION, with no additional Worker, wake, retry or playback. */
object LifeVoiceGenerator {
    suspend fun generate(context: Context, runId: String) = withContext(Dispatchers.IO) {
        val repository = LifeRepository(LifeDatabase.get(context))
        val (voice, providerId) = repository.claimVoice("$runId:voice") ?: return@withContext
        var audio: File? = null
        try {
            val settings = GlobalContext.get().get<SettingsStore>().settingsFlow.first()
            val provider = settings.ttsProviders.filterIsInstance<TTSProviderSetting.ElevenLabs>()
                .find { it.id.toString() == providerId && it.apiKey.isNotBlank() } ?: error("VOICE_PROVIDER_UNAVAILABLE")
            val name = MessageDigest.getInstance("SHA-256").digest(voice.id.toByteArray()).joinToString("") { "%02x".format(it) }
            val directory = File(context.filesDir, "life-voice").apply { mkdirs() }
            val file = File(directory, "$name.audio.partial")
            audio = file
            withTimeout(60000) {
                var size = 0L
                file.outputStream().use { stream ->
                    GlobalContext.get().get<TTSManager>().generateSpeech(provider, TTSRequest(voice.text)).collect { chunk ->
                        size += chunk.data.size
                        require(size <= 10 * 1024 * 1024) { "VOICE_AUDIO_TOO_LARGE" }
                        stream.write(chunk.data)
                    }
                }
                require(size > 0) { "VOICE_EMPTY_AUDIO" }
            }
            val retriever = MediaMetadataRetriever()
            val duration = try {
                retriever.setDataSource(file.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            } finally { retriever.release() }
            require(duration != null && duration > 0) { "VOICE_INVALID_AUDIO" }
            val complete = File(directory, "$name.audio")
            check(file.renameTo(complete)) { "VOICE_CACHE_PUBLISH_FAILED" }
            audio = complete
            if (!repository.finishVoice(voice.id, complete.absolutePath, duration, null)) complete.delete()
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            audio?.delete()
            repository.finishVoice(voice.id, null, null, "SYNTHESIS_TIMEOUT")
        } catch (cancelled: CancellationException) {
            audio?.delete()
            // Preserve an uncertain charged reservation. A process restart never retries synthesis.
            throw cancelled
        } catch (_: Exception) {
            audio?.delete()
            repository.finishVoice(voice.id, null, null, "SYNTHESIS_FAILED")
        }
    }
}
