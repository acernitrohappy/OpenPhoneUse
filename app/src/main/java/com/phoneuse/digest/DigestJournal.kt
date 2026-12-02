package com.phoneuse.digest

import com.phoneuse.security.SecretBox
import com.phoneuse.understand.SqlPort
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The SQL of [DigestJournal] (digest.db); exercised on plain SQLite in tests. */
object DigestSql {
    const val VERSION = 1

    val CREATE: List<String> = listOf(
        // id and chat are SHA-256 hashes; body is the SecretBox-sealed {chat, from, text}.
        "CREATE TABLE IF NOT EXISTS digest_messages (" +
            "id TEXT PRIMARY KEY, chat TEXT NOT NULL, package TEXT NOT NULL, app_label TEXT NOT NULL, " +
            "at INTEGER NOT NULL, is_group INTEGER NOT NULL, from_owner INTEGER NOT NULL, body TEXT NOT NULL)",
        "CREATE INDEX IF NOT EXISTS digest_messages_at ON digest_messages(at)",
    )

    /** Args: id, chat, package, app_label, at, is_group, from_owner, body. A message already kept is left as it is. */
    const val INSERT = "INSERT OR IGNORE INTO digest_messages (id, chat, package, app_label, at, is_group, from_owner, body) VALUES (?, ?, ?, ?, ?, ?, ?, ?)"

    /** Args: [count] ids. */
    fun existing(count: Int): String {
        require(count > 0)
        return "SELECT id FROM digest_messages WHERE id IN (${List(count) { "?" }.joinToString(", ")})"
    }

    /** Args: from (epoch ms, inclusive), to (exclusive), limit. Oldest first. */
    const val BETWEEN = "SELECT id, chat, package, app_label, at, is_group, from_owner, body FROM digest_messages WHERE at >= ? AND at < ? ORDER BY at, id LIMIT ?"

    /** Args: since. The owner's own messages: chat and time only, nothing to decrypt. */
    const val OWNER_SINCE = "SELECT chat, at FROM digest_messages WHERE from_owner = 1 AND at >= ?"

    /** Args: cutoff (epoch ms). */
    const val PRUNE = "DELETE FROM digest_messages WHERE at < ?"

    const val CLEAR = "DELETE FROM digest_messages"
}

/**
 * The digest's message journal: one row per message seen in a messenger or e-mail notification, kept on the
 * phone for [RETENTION_MS] and sealed with [box] (AES-GCM, a non-exportable Keystore key on the phone). The same
 * message seen again (a notification updated with one more message) is not added twice. Blocking: call it off
 * the main thread.
 */
class DigestJournal(
    private val db: SqlPort,
    private val box: SecretBox,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var lastPrune = 0L

    /** Adds [n]'s new messages; returns how many were new. */
    fun record(n: IncomingNotice): Int {
        val now = clock()
        if (now - lastPrune > PRUNE_EVERY_MS) prune()
        val cutoff = cutoff(now)
        val messages = DigestCapture.messages(n).filter { it.at >= cutoff }
        if (messages.isEmpty()) return 0
        val known = messages.map { it.id }.chunked(MAX_ARGS).flatMapTo(HashSet<String>()) { ids ->
            db.query(DigestSql.existing(ids.size), ids) { it.string(0) }.filterNotNull()
        }
        val fresh = messages.filter { it.id !in known }
        if (fresh.isEmpty()) return 0
        db.transaction {
            for (m in fresh) {
                db.exec(
                    DigestSql.INSERT,
                    listOf(m.id, m.chatId, m.packageName, m.appLabel, m.at, if (m.group) 1 else 0, if (m.fromOwner) 1 else 0, seal(m)),
                )
            }
        }
        return fresh.size
    }

    /** Messages from [from] (inclusive) to [to] (exclusive), oldest first. A row that no longer opens is left out. */
    fun between(from: Long, to: Long, limit: Int = MAX_ROWS): List<JournalMessage> =
        db.query(DigestSql.BETWEEN, listOf(maxOf(from, cutoff(clock())), to, limit)) { r ->
            val body = r.string(7)?.let(box::open)?.let { runCatching { Json.parseToJsonElement(it) as JsonObject }.getOrNull() } ?: return@query null
            JournalMessage(
                id = r.string(0).orEmpty(),
                chatId = r.string(1).orEmpty(),
                packageName = r.string(2).orEmpty(),
                appLabel = r.string(3).orEmpty(),
                chat = body.text("c"),
                from = body.text("f"),
                text = body.text("t"),
                at = r.long(4) ?: 0L,
                group = r.long(5) == 1L,
                fromOwner = r.long(6) == 1L,
            )
        }.filterNotNull()

    /** When the owner's own messages were seen, by chat id, over the whole retention. */
    fun ownerTimes(): Map<String, List<Long>> =
        db.query(DigestSql.OWNER_SINCE, listOf(cutoff(clock()))) { r -> r.string(0) to r.long(1) }
            .mapNotNull { (chat, at) -> if (chat == null || at == null) null else chat to at }
            .groupBy({ it.first }, { it.second })

    fun prune() {
        lastPrune = clock()
        db.exec(DigestSql.PRUNE, listOf(cutoff(clock())))
    }

    fun clear() = db.exec(DigestSql.CLEAR)

    private fun seal(m: JournalMessage): String = box.seal(
        buildJsonObject {
            put("c", m.chat)
            put("f", m.from)
            put("t", m.text)
        }.toString(),
    )

    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.content.orEmpty()

    companion object {
        const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000
        private const val PRUNE_EVERY_MS = 60L * 60 * 1000
        private const val MAX_ARGS = 500
        const val MAX_ROWS = 2_000

        fun cutoff(now: Long): Long = now - RETENTION_MS
    }
}
