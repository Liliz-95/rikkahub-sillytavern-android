package cn.linchuan.life

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.text.Normalizer

private val jointDigestPattern = Regex("[a-f0-9]{64}")

@Serializable
enum class JointKind { DECISION, NOTICE, SHARE }
@Serializable
enum class JointTag { PENDING, MENTIONED, DISCUSSING, COMPLETE }

@Serializable
data class JointItem(val id: String, val kind: JointKind, val summary: String, val reason: String,
    val ownWish: String, val createdAt: Long, val expiresAt: Long, val fallback: String,
    val options: List<String> = emptyList(), val keywords: List<String> = emptyList(),
    val tag: JointTag = JointTag.PENDING, val progress: String = "", val version: Long = 0) {
    init {
        require(id.isNotBlank() && summary.length in 1..500 && reason.length <= 1000 && ownWish.length <= 500)
        require(expiresAt > createdAt && fallback.length in 1..500 && version >= 0)
        require(options.size <= 10 && options.all { it.length in 1..200 })
        require(keywords.size <= 20 && keywords.all { JointEngine.normalize(it).isNotBlank() && it.length <= 100 })
    }
}

/** Only visible user/assistant TEXT belongs here. Never reasoning, system, tool or attachment data. */
data class JointMessage(val id: String, val speaker: String, val text: String) {
    init { require(id.isNotBlank() && speaker in setOf("USER", "ASSISTANT")) }
}

@Serializable
data class JointMessageRef(val id: String, val digest: String, val sequence: Long) {
    init { require(id.isNotBlank() && digest.matches(jointDigestPattern) && sequence >= 0) }
}
@Serializable
data class JointWindow(val id: String, val messages: List<JointMessageRef>) {
    init { require(id.isNotBlank() && messages.map { it.id }.distinct().size == messages.size) }
}
@Serializable
data class JointEvidence(val id: String, val speaker: String, val text: String, val digest: String) {
    init { require(id.isNotBlank() && speaker in setOf("USER", "ASSISTANT") && digest.matches(jointDigestPattern)) }
}
@Serializable
data class JointCandidate(val id: String, val itemId: String, val windowId: String,
    val hitIds: List<String>, val evidence: List<JointEvidence>, val itemVersion: Long,
    val revision: Long = 0, val settledRevision: Long = -1, val deferredCharacters: Int = 0) {
    init {
        require(id.isNotBlank() && itemId.isNotBlank() && windowId.isNotBlank() && itemVersion >= 0 && revision >= 0)
        require(hitIds.isNotEmpty() && hitIds.distinct().size == hitIds.size && hitIds.all { id -> evidence.any { it.id == id } })
        require(evidence.map { it.id }.distinct().size == evidence.size && settledRevision in -1..revision)
        require(deferredCharacters >= 0 && evidence.sumOf { it.text.length.toLong() } <= 40000)
    }
}
@Serializable
data class JointState(val items: List<JointItem> = emptyList(), val windows: List<JointWindow> = emptyList(),
    val candidates: List<JointCandidate> = emptyList(), val sequence: Long = 0, val cursor: Long = 0,
    val pendingSince: Long? = null, val batchMessages: Int = 20, val intervalMillis: Long = 7200000) {
    init {
        require(sequence >= cursor && cursor >= 0 && batchMessages in 1..1000 && intervalMillis in 60000..86400000)
        require(items.map { it.id }.distinct().size == items.size)
        require(windows.map { it.id }.distinct().size == windows.size)
        require(windows.all { window -> window.messages.all { it.sequence <= sequence } })
        require(candidates.map { it.id }.distinct().size == candidates.size)
    }
}
@Serializable
data class JointClassification(val candidateId: String, val revision: Long, val itemVersion: Long,
    val tag: JointTag, val progress: String, val evidenceIds: List<String>, val sufficient: Boolean)

object JointEngine {
    fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase(java.util.Locale.ROOT).filterNot { it.isWhitespace() || Character.isSpaceChar(it) }
    private fun digest(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun put(state: JointState, item: JointItem, expectedVersion: Long? = null): JointState {
        val old = state.items.find { it.id == item.id }
        require((old == null && expectedVersion == null) || old?.version == expectedVersion)
        val stored = item.copy(version = (old?.version ?: -1) + 1)
        return state.copy(items = state.items.filterNot { it.id == stored.id } + stored,
            candidates = state.candidates.map { if (it.itemId == stored.id)
                it.copy(itemVersion = stored.version, settledRevision = it.revision) else it })
    }

    /** A complete visible window is passed after chat persistence. Sequence counts IDs, not streaming chunks. */
    fun index(state: JointState, windowId: String, messages: List<JointMessage>, now: Long, baseline: Boolean = false): JointState {
        require(messages.map { it.id }.distinct().size == messages.size)
        val previous = state.windows.find { it.id == windowId }?.messages.orEmpty().associateBy { it.id }
        val initializeOnly = baseline && state.windows.none { it.id == windowId }
        var sequence = state.sequence
        val refs = messages.map {
            JointMessageRef(it.id, digest(it.speaker + "\n" + it.text), previous[it.id]?.sequence ?: if (initializeOnly) sequence else ++sequence)
        }
        val changed = if (initializeOnly) emptySet() else refs.filter { previous[it.id]?.digest != it.digest }.map { it.id }.toSet()
        val positions = messages.mapIndexed { index, message -> message.id to index }.toMap()
        val active = state.items.filter { it.expiresAt > now && it.tag != JointTag.COMPLETE }
        val candidates = state.candidates.filter { it.windowId != windowId }.toMutableList()
        for (item in active) {
            val old = state.candidates.filter { it.windowId == windowId && it.itemId == item.id }
            val hits = messages.filter { message ->
                (message.id in changed || old.any { message.id in it.hitIds }) &&
                    item.keywords.any { normalize(it) in normalize(message.text) }
            }.map { it.id }
            // Each overlap group remains inside one window; stable anchor IDs preserve dedup on new suffixes.
            val groups = mutableListOf<MutableList<String>>()
            for (id in hits) {
                val last = groups.lastOrNull()
                if (last != null && positions.getValue(id) - positions.getValue(last.last()) <= 10) last.add(id)
                else groups.add(mutableListOf(id))
            }
            for (group in groups) {
                val start = maxOf(0, positions.getValue(group.first()) - 5)
                val end = minOf(messages.lastIndex, positions.getValue(group.last()) + 5)
                val completeEvidence = (start..end).map { index ->
                    val message = messages[index]
                    JointEvidence(message.id, message.speaker, message.text, refs[index].digest)
                }
                val size = completeEvidence.sumOf { it.text.length }
                // Oversize bodies stay in canonical chat storage, referenced by ID+digest here for reconciliation.
                val deferredCharacters = if (size > 40000) size else 0
                val evidence = if (deferredCharacters > 0) completeEvidence.map { it.copy(text = "") } else completeEvidence
                val matches = old.filter { candidate -> candidate.hitIds.any { it in group } }
                val existing = matches.firstOrNull()
                val same = existing != null && existing.evidence == evidence && existing.deferredCharacters == deferredCharacters && existing.itemVersion == item.version && existing.hitIds == group
                candidates += JointCandidate(existing?.id ?: "$windowId:${item.id}:${group.first()}", item.id,
                    windowId, group, evidence, item.version, if (same) existing!!.revision else (existing?.revision ?: -1) + 1,
                    // Merging a pending overlapping range must not silently acknowledge its evidence.
                    if (same) existing!!.settledRevision else -1, deferredCharacters)
            }
        }
        val pending = candidates.any { it.revision != it.settledRevision }
        return state.copy(windows = state.windows.filterNot { it.id == windowId } + JointWindow(windowId, refs),
            sequence = sequence, candidates = candidates,
            pendingSince = if (pending) state.pendingSince ?: now else null)
    }

    fun due(state: JointState, now: Long): Boolean = state.pendingSince != null &&
        state.candidates.any { it.revision != it.settledRevision } &&
        (state.sequence - state.cursor >= state.batchMessages || now - state.pendingSince >= state.intervalMillis)

    /** Select whole candidates only. Oversize evidence stays pending and is reported, never truncated/dropped. */
    fun batch(state: JointState, maxChars: Int): List<JointCandidate> {
        var used = 0
        return state.candidates.filter { candidate ->
            if (candidate.revision == candidate.settledRevision || candidate.deferredCharacters > 0) false else {
                val size = candidate.evidence.sumOf { it.text.length + it.id.length + 100 } + 1500
                if (used + size > maxChars) false else { used += size; true }
            }
        }
    }

    fun apply(state: JointState, results: List<JointClassification>, throughSequence: Long): JointState {
        require(throughSequence in state.cursor..state.sequence)
        require(results.map { it.candidateId }.distinct().size == results.size)
        var items = state.items
        var candidates = state.candidates
        for (result in results) {
            val candidate = candidates.find { it.id == result.candidateId } ?: continue
            val item = items.find { it.id == candidate.itemId } ?: continue
            if (result.revision != candidate.revision || result.itemVersion != item.version ||
                candidate.itemVersion != item.version || candidate.settledRevision == candidate.revision) continue
            require(result.progress.length <= 1000 && result.evidenceIds.all { id -> candidate.evidence.any { it.id == id } })
            if (result.sufficient) {
                require(result.evidenceIds.isNotEmpty())
                // A batch may contain several windows for one item; do not let a stale second result overwrite the first.
                items = items.map { if (it.id == item.id) it.copy(tag = result.tag, progress = result.progress, version = it.version + 1) else it }
            }
            candidates = candidates.map { if (it.id == candidate.id) it.copy(settledRevision = it.revision) else it }
        }
        val pending = candidates.any { it.settledRevision != it.revision }
        candidates = candidates.map { candidate ->
            val latestVersion = items.find { it.id == candidate.itemId }?.version
            if (candidate.revision != candidate.settledRevision && latestVersion != null && candidate.itemVersion != latestVersion)
                candidate.copy(itemVersion = latestVersion, revision = candidate.revision + 1, settledRevision = -1)
            else if (latestVersion != null && candidate.itemVersion != latestVersion) candidate.copy(itemVersion = latestVersion)
            else candidate
        }
        return state.copy(items = items, candidates = candidates, cursor = if (pending) state.cursor else throughSequence,
            pendingSince = if (pending) state.pendingSince else null)
    }

    fun injection(state: JointState, now: Long): String = state.items.filter {
        it.expiresAt > now && it.tag != JointTag.COMPLETE && (it.kind == JointKind.DECISION || it.tag == JointTag.PENDING)
    }.sortedBy { it.expiresAt }.take(3).joinToString("\n") {
        "共同事项[${it.kind}/${it.tag}] ${it.summary.take(80)}；我的意愿：${it.ownWish.take(60)}；进展：${it.progress.take(80)}；到期=${it.expiresAt}；未答复=${it.fallback.take(80)}。不代表用户已同意，不执行真实交易。"
    }
}
