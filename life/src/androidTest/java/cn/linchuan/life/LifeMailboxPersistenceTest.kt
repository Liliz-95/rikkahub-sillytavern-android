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
