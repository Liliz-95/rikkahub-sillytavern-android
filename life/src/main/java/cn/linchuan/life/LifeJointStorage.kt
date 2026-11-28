package cn.linchuan.life

import androidx.room.Entity

/** One small row per source message; full-history cursors must not grow a single SQLite TEXT cell. */
@Entity(tableName = "life_joint_source", primaryKeys = ["roleId", "windowId", "messageId"])
data class StoredJointSource(val roleId: String, val windowId: String, val messageId: String,
    val position: Int, val digest: String, val sequence: Long)

/** Evidence is bounded per candidate; unrelated windows never share a blob or a continuity claim. */
@Entity(tableName = "life_joint_candidate", primaryKeys = ["roleId", "id"])
data class StoredJointCandidate(val roleId: String, val id: String, val payload: String)
