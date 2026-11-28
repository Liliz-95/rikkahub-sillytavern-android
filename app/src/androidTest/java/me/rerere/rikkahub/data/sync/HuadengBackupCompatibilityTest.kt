package me.rerere.rikkahub.data.sync

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.AppDatabaseFactory
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.plugin.data.PluginDataStore
import me.rerere.rikkahub.plugin.crypto.PluginCrypto
import me.rerere.rikkahub.plugin.repository.PluginRepository
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.tts.provider.TTSProviderSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

/** Exercises the actual archive staging path with synthetic Huadeng-shaped data. */
@RunWith(AndroidJUnit4::class)
class HuadengBackupCompatibilityTest {
    @Test
    fun stagesRepresentativeFullBackupAndReportsOutOfArchiveData() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val koin = GlobalContext.get()
        val database = koin.get<AppDatabase>()
        val settingsStore = koin.get<SettingsStore>()
        val backupManager = koin.get<BackupManager>()
        val original = settingsStore.awaitLoaded()
        val assistant = Assistant(name = "Synthetic Huadeng card")
        val lorebook = Lorebook(
            name = "Synthetic world book",
            description = "migration fixture",
            entries = listOf(PromptInjection.RegexInjection(
                name = "Synthetic entry", content = "synthetic lore", keywords = listOf("fixture")
            )),
        )
        val provider = ProviderSetting.OpenAI(name = "Synthetic provider", apiKey = "synthetic-test-key")
        val tts = TTSProviderSetting.ElevenLabs(apiKey = "synthetic-test-key")
        val conversationId = UUID.randomUUID().toString()
        val nodeId = UUID.randomUUID().toString()
        val message = UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("synthetic chat")))
        val attachment = File(context.filesDir, "upload/synthetic-migration.txt")
        val restoreRoot = File(context.noBackupFilesDir, "backup-restore")
        val healthPrefs = context.getSharedPreferences("tumin_health_cycle", Context.MODE_PRIVATE)
        val pluginRepository = koin.get<PluginRepository>()
        val pluginData = PluginDataStore(context, "synthetic-plugin")
        var archive: File? = null
        try {
            assertEquals("synthetic plugin payload", PluginCrypto.decrypt(PluginCrypto.encrypt("synthetic plugin payload")))
            restoreRoot.deleteRecursively()
            settingsStore.update {
                it.copy(
                    assistants = it.assistants + assistant,
                    lorebooks = it.lorebooks + lorebook,
                    providers = it.providers + provider,
                    ttsProviders = it.ttsProviders + tts,
                    selectedTTSProviderId = tts.id,
                    mcpServers = it.mcpServers + McpServerConfig.StreamableHTTPServer(
                        url = "https://example.invalid/mcp"
                    ),
                )
            }
            val sql = database.openHelper.writableDatabase
            sql.execSQL(
                "INSERT INTO ConversationEntity (id, assistant_id, title, nodes, create_at, update_at, suggestions, is_pinned) " +
                    "VALUES (?, ?, ?, '[]', 1, 1, '[]', 0)",
                arrayOf(conversationId, assistant.id.toString(), "Synthetic chat"),
            )
            sql.execSQL(
                "INSERT INTO message_node (id, conversation_id, node_index, messages, select_index) " +
                    "VALUES (?, ?, 0, ?, 0)",
                arrayOf(nodeId, conversationId, JsonInstant.encodeToString(listOf(message))),
            )
            sql.execSQL(
                "INSERT INTO memory_file (assistant_id, path, content, updated_at) VALUES (?, ?, ?, 1)",
                arrayOf(assistant.id.toString(), "memory.md", "synthetic memory"),
            )
            attachment.parentFile?.mkdirs()
            attachment.writeText("synthetic attachment")
            healthPrefs.edit()
                .putString("periods", "[{\"start\":\"2026-01-01\"}]")
                .putString("daily_logs", "[{\"date\":\"2026-01-02\",\"note\":\"synthetic\"}]")
                .commit()
            pluginRepository.savePluginConfig("synthetic-plugin", mapOf("mode" to JsonPrimitive("test")))
            pluginData.setData("private", "synthetic plugin state")

            val backup = backupManager.createBackup(includeDatabase = true, includeFiles = true)
            archive = backup
            ZipFile(backup).use { zip ->
                assertTrue(zip.getEntry("settings.json") != null)
                assertTrue(zip.getEntry("rikka_hub.db") != null)
                assertTrue(zip.getEntry("upload/synthetic-migration.txt") != null)
                assertFalse(zip.entries().asSequence().any { it.name.startsWith("shared_prefs/") })
                assertFalse(zip.entries().asSequence().any { it.name.startsWith("plugin_data/") })
                assertFalse(zip.entries().asSequence().any { it.name.startsWith("Rikkahub/plugins/") })
            }

            backupManager.stageRestore(backup, includeDatabase = true, includeFiles = true)
            val pending = File(restoreRoot, "pending")
            val stagedSettings = JsonInstant.decodeFromString<me.rerere.rikkahub.data.datastore.Settings>(
                File(pending, "settings.json").readText()
            )
            assertTrue(stagedSettings.assistants.any { it.id == assistant.id })
            assertTrue(stagedSettings.lorebooks.any {
                it.id == lorebook.id && it.entries.any { entry -> entry.content == "synthetic lore" }
            })
            assertTrue(stagedSettings.providers.any { it.id == provider.id })
            assertTrue(stagedSettings.ttsProviders.any { it.id == tts.id })
            assertEquals(tts.id, stagedSettings.selectedTTSProviderId)
            assertTrue(stagedSettings.mcpServers.any { it is McpServerConfig.StreamableHTTPServer })

            val stagedDatabase = AppDatabaseFactory.create(
                context, File(pending, "payload/database/rikka_hub.db").absolutePath
            )
            try {
                stagedDatabase.openHelper.readableDatabase.apply {
                    query("SELECT COUNT(*) FROM ConversationEntity WHERE id = ?", arrayOf(conversationId)).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(1, it.getInt(0))
                    }
                    query("SELECT messages FROM message_node WHERE id = ?", arrayOf(nodeId)).use {
                        assertTrue(it.moveToFirst())
                        assertTrue(it.getString(0).contains("synthetic chat"))
                    }
                    query("SELECT content FROM memory_file WHERE assistant_id = ?", arrayOf(assistant.id.toString())).use {
                        assertTrue(it.moveToFirst())
                        assertEquals("synthetic memory", it.getString(0))
                    }
                }
            } finally {
                stagedDatabase.close()
            }
            assertTrue(File(pending, "payload/files/upload/synthetic-migration.txt").isFile)
        } finally {
            archive?.delete()
            restoreRoot.deleteRecursively()
            attachment.delete()
            healthPrefs.edit().clear().commit()
            pluginRepository.removePlugin("synthetic-plugin")
            pluginData.clearAll()
            database.openHelper.writableDatabase.apply {
                execSQL("DELETE FROM message_node WHERE id = ?", arrayOf(nodeId))
                execSQL("DELETE FROM ConversationEntity WHERE id = ?", arrayOf(conversationId))
                execSQL("DELETE FROM memory_file WHERE assistant_id = ?", arrayOf(assistant.id.toString()))
            }
            settingsStore.update(original)
        }
    }
}
