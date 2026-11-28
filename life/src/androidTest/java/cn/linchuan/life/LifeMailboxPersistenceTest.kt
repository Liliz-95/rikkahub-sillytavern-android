package cn.linchuan.life

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LifeMailboxPersistenceTest {
    @Test fun explicitResetKeepsCurrentDayUnknownBillingAndOtherRoleWhileErasingPrivatePlans() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        try {
            val repo = LifeRepository(db)
            repo.change("r") { it.copy(enabled = true) }
            repo.change("other") { it.copy(monthlySummary = "其他角色保留") }
            val day = java.time.LocalDate.now().toString()
            val run = LifeRun("charged", "r", day, "FAST_DAY", 0, 0, 4600, privateInput = "PRIVATE_PLAN")
            assertTrue(repo.reserve(run, 3, 10000))
            repo.resetSimulation("r")
            val after = db.dao().run("charged")!!
            assertEquals(4600, after.reservedTokens)
            assertNull(after.actualTokens)
            assertEquals("", after.privateInput)
            assertFalse(repo.states.first().first { it.roleId == "r" }.enabled)
            assertEquals("其他角色保留", repo.states.first().first { it.roleId == "other" }.monthlySummary)
            assertFalse(repo.complete(run.id, 0, emptyList()))
            assertNull(db.dao().run("charged")!!.actualTokens)
            assertEquals(4600, db.dao().run("charged")!!.reservedTokens)
        } finally { db.close() }
    }

    @Test fun cachedWavePlaysAndPausesOfflineWithoutSpeechOrModelRequests() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "offline-life-voice-test.wav")
        val samples = 8000
        val bytes = java.nio.ByteBuffer.allocate(44 + samples * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray()).putInt(16)
        bytes.putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
        bytes.put("data".toByteArray()).putInt(samples * 2)
        file.writeBytes(bytes.array())
        val player = android.media.MediaPlayer()
        try {
            player.setVolume(0f, 0f)
            player.setDataSource(file.absolutePath)
            player.prepare()
            assertTrue(player.duration >= 900)
            player.start()
            player.pause()
            assertFalse(player.isPlaying)
        } finally { player.release(); file.delete() }
    }
    @Test fun readStateCacheRemovalAndMultipleWindowReferencesRemainIndependent() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        try {
            val repo = LifeRepository(db)
            repo.change("r") { it.copy(enabled = true) }
            db.dao().insertVoice(LifeVoice("voice", "r", "run", "day", 0, "原始文案", 1, null, 4,
                status = "READY", audioPath = "/synthetic/audio", durationMillis = 2000))
            db.dao().putVoiceReference(LifeVoiceReference("m1", "window1", "voice", "r", "原始文案", 1))
            db.dao().putVoiceReference(LifeVoiceReference("m2", "window2", "voice", "r", "原始文案", 1))
            repo.markVoiceRead("voice", true)
            repo.clearVoiceAudio("voice")
            assertTrue(repo.voice.first().single().read)
            assertEquals("TEXT_ONLY", repo.voice.first().single().status)
            assertEquals("原始文案", repo.voice.first().single().text)
            assertEquals(2, db.dao().voiceReferences().size)
            val target = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
            try {
                LifeRepository(target).importBackup(repo.exportBackup())
                assertEquals(2, target.dao().voiceReferences().size)
                assertTrue(LifeRepository(target).voice.first().single().read)
            } finally { target.close() }
        } finally { db.close() }
    }

    @Test fun audioBackupUsesSafeRelativeNameAndRestoreRequiresMatchingFile() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        val target = Room.inMemoryDatabaseBuilder(context, LifeDatabase::class.java).build()
        val folder = File(context.cacheDir, "life-mailbox-restore-test").apply { mkdirs() }
        val name = "a".repeat(64) + ".audio"
        try {
            val repo = LifeRepository(source)
            repo.change("r") { it.copy(enabled = true) }
            File(folder, name).writeBytes(byteArrayOf(1, 2, 3))
            source.dao().insertVoice(LifeVoice("voice", "r", "run", "day", 0, "原始文案", 1, null, 4,
                status = "READY", audioPath = File(folder, name).absolutePath, durationMillis = 2000))
            val backup = repo.exportBackup(includeAudio = true)
            assertFalse(backup.contains(folder.absolutePath))
            val published = File(context.filesDir, "life-voice")
            LifeRepository(target).importBackup(backup, folder, published)
            assertEquals(File(published, name).absolutePath, target.dao().voice("voice")!!.audioPath)
            assertEquals("READY", target.dao().voice("voice")!!.status)
            assertFalse(LifeRepository(target).states.first().single().enabled)
        } finally { source.close(); target.close(); File(folder, name).delete(); folder.delete() }
    }
}
