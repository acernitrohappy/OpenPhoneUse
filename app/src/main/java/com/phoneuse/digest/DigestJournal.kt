package com.phoneuse.digest

import com.phoneuse.security.SecretBox
import com.phoneuse.understand.SqlPort
import com.phoneuse.understand.SqlRow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId

/** The SQL of [DigestJournal] (digest.db); exercised on plain SQLite in tests. */
object DigestSql {
    /** 1: K05's journal. 2 (K57): is_channel, and the day's counts per app (digest_stats). */
    const val VERSION = 2

    val CREATE: List<String> = listOf(
        // id and chat are SHA-256 hashes; body is the SecretBox-sealed {chat, from, text}.
        "CREATE TABLE IF NOT EXISTS digest_messages (" +
            "id TEXT PRIMARY KEY, chat TEXT NOT NULL, package TEXT NOT NULL, app_label TEXT NOT NULL, " +
            "at INTEGER NOT NULL, is_group INTEGER NOT NULL, from_owner INTEGER NOT NULL, body TEXT NOT NULL, " +
            "is_channel INTEGER NOT NULL DEFAULT 0)",
        "CREATE INDEX IF NOT EXISTS digest_messages_at ON digest_messages(at)",
        STATS_TABLE,
    )

    /**
     * K57: counts only, never names or text. day: the local day (yyyy-MM-dd); seen: notifications of the app read;
     * kept: new messages written; otp, bank: messages dropped as a code/password or a bank notice; dup: already kept.
     */
    const val STATS_TABLE = "CREATE TABLE IF NOT EXISTS digest_stats (" +
        "day TEXT NOT NULL, package TEXT NOT NULL, app_label TEXT NOT NULL, seen INTEGER NOT NULL DEFAULT 0, " +
        "kept INTEGER NOT NULL DEFAULT 0, otp INTEGER NOT NULL DEFAULT 0, bank INTEGER NOT NULL DEFAULT 0, " +
        "dup INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (day, package))"

    /** From version 1 (K05): the new column (old rows are not channels) and the counts table. */
    val MIGRATE_TO_2: List<String> = listOf(
        "ALTER TABLE digest_messages ADD COLUMN is_channel INTEGER NOT NULL DEFAULT 0",
        STATS_TABLE,
    )

    /** The statements that bring a digest.db of [oldVersion] to [VERSION]. */
    fun upgrade(oldVersion: Int): List<String> = buildList {
        if (oldVersion < 2) addAll(MIGRATE_TO_2)
        addAll(CREATE)
    }

    /** Args: id, chat, package, app_label, at, is_group, from_owner, body, is_channel. A message already kept is left as it is. */
    const val INSERT = "INSERT OR IGNORE INTO digest_messages (id, chat, package, app_label, at, is_group, from_owner, body, is_channel) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"

    /** Args: [count] ids. */
    fun existing(count: Int): String {
        require(count > 0)
        return "SELECT id FROM digest_messages WHERE id IN (${List(count) { "?" }.joinToString(", ")})"
    }

    private const val COLUMNS = "id, chat, package, app_label, at, is_group, from_owner, body, is_channel"

    /** Args: from (epoch ms, inclusive), to (exclusive), limit. Oldest first. */
    const val BETWEEN = "SELECT $COLUMNS FROM digest_messages WHERE at >= ? AND at < ? ORDER BY at, id LIMIT ?"

    /** K57: the same rows without the sealed body (nothing to decrypt). Args: from, to, limit. Newest first. */
    const val HEADS = "SELECT id, chat, package, app_label, at, is_group, from_owner, is_channel FROM digest_messages WHERE at >= ? AND at < ? ORDER BY at DESC, id LIMIT ?"

    /** Args: [count] ids. */
    fun byIds(count: Int): String {
        require(count > 0)
        return "SELECT $COLUMNS FROM digest_messages WHERE id IN (${List(count) { "?" }.joinToString(", ")})"
    }

    /** Args: since. The owner's own messages: chat and time only, nothing to decrypt. */
    const val OWNER_SINCE = "SELECT chat, at FROM digest_messages WHERE from_owner = 1 AND at >= ?"

    /** Args: day, package, app_label. Then [STATS_ADD]. */
    const val STATS_ROW = "INSERT OR IGNORE INTO digest_stats (day, package, app_label) VALUES (?, ?, ?)"

    /** Args: seen, kept, otp, bank, dup, day, package. */
    const val STATS_ADD = "UPDATE digest_stats SET seen = seen + ?, kept = kept + ?, otp = otp + ?, bank = bank + ?, dup = dup + ? WHERE day = ? AND package = ?"

    /** Args: first day (inclusive). */
    const val STATS_SINCE = "SELECT day, package, app_label, seen, kept, otp, bank, dup FROM digest_stats WHERE day >= ? ORDER BY day, package"

    /** Args: cutoff (epoch ms). */
    const val PRUNE = "DELETE FROM digest_messages WHERE at < ?"

    /** Args: the first day kept. */
    const val PRUNE_STATS = "DELETE FROM digest_stats WHERE day < ?"

    const val CLEAR = "DELETE FROM digest_messages"

    const val CLEAR_STATS = "DELETE FROM digest_stats"
}

/** K57: one journal row without its sealed text: enough to count by app and chat without decrypting anything. */
data class MessageHead(
    val id: String,
    val chatId: String,
    val packageName: String,
    val appLabel: String,
    val at: Long,
    val group: Boolean,
    val fromOwner: Boolean,
    val channel: Boolean,
)

/** K57: one app's counts of a day (digest_stats). */
data class AppDayStats(
    val day: String,
    val packageName: String,
    val appLabel: String,
    val seen: Int,
    val kept: Int,
    val otp: Int,
    val bank: Int,
    val dup: Int,
)

/**
 * The phone's message journal (K05, K57): one row per message seen in a messenger, SMS or e-mail notification,
 * append-only, kept on the phone for [retentionDays] (Settings, 30 by default) and sealed with [box] (AES-GCM, a
 * non-exportable Keystore key on the phone): chat name, sender and text; the app, the time and the flags stay plain
 * for counting. The same message seen again (a notification posted again or updated with one more message) is not
 * added twice. One-time codes, passwords and bank notices are never written ([DigestCapture.capture]); the day's counts
 * per app ([AppDayStats]) say what came and what was dropped. Blocking: call it off the main thread.
 */
class DigestJournal(
    private val db: SqlPort,
    private val box: SecretBox,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    @Volatile private var lastPrune = 0L

    /** Settings «Хранить журнал сообщений» (K57); clamped to [MIN_DAYS]..[MAX_DAYS]. */
    @Volatile var retentionDays: Int = DEFAULT_DAYS
        set(v) {
            field = v.coerceIn(MIN_DAYS, MAX_DAYS)
        }

    /** Adds [n]'s new messages; returns how many were new. */
    fun record(n: IncomingNotice): Int {
        val now = clock()
        if (now - lastPrune > PRUNE_EVERY_MS) prune()
        val cutoff = cutoff(now)
        val capture = DigestCapture.capture(n)
        val messages = capture.messages.filter { it.at >= cutoff }
        val known = if (messages.isEmpty()) {
            emptySet()
        } else {
            messages.map { it.id }.chunked(MAX_ARGS).flatMapTo(HashSet<String>()) { ids ->
                db.query(DigestSql.existing(ids.size), ids) { it.string(0) }.filterNotNull()
            }
        }
        val fresh = messages.filter { it.id !in known }
        db.transaction {
            for (m in fresh) {
                db.exec(
                    DigestSql.INSERT,
                    listOf(m.id, m.chatId, m.packageName, m.appLabel, m.at, if (m.group) 1 else 0, if (m.fromOwner) 1 else 0, seal(m), if (m.channel) 1 else 0),
                )
            }
            if (DigestCapture.isConversation(n)) count(n, now, fresh.size, capture.otp, capture.bank, messages.size - fresh.size)
        }
        return fresh.size
    }

    private fun count(n: IncomingNotice, now: Long, kept: Int, otp: Int, bank: Int, dup: Int) {
        val day = day(now)
        db.exec(DigestSql.STATS_ROW, listOf(day, n.packageName, n.appLabel.take(DigestCapture.MAX_NAME)))
        db.exec(DigestSql.STATS_ADD, listOf(1, kept, otp, bank, dup, day, n.packageName))
    }

    /** Messages from [from] (inclusive) to [to] (exclusive), oldest first. A row that no longer opens is left out. */
    fun between(from: Long, to: Long, limit: Int = MAX_ROWS): List<JournalMessage> =
        db.query(DigestSql.BETWEEN, listOf(maxOf(from, cutoff(clock())), to, limit), ::message).filterNotNull()

    /** K57: the rows of [from, to) without their text, newest first: counting needs no decryption. */
    fun heads(from: Long, to: Long, limit: Int = MAX_ROWS): List<MessageHead> =
        db.query(DigestSql.HEADS, listOf(maxOf(from, cutoff(clock())), to, limit)) { r ->
            MessageHead(
                id = r.string(0).orEmpty(),
                chatId = r.string(1).orEmpty(),
                packageName = r.string(2).orEmpty(),
                appLabel = r.string(3).orEmpty(),
                at = r.long(4) ?: 0L,
                group = r.long(5) == 1L,
                fromOwner = r.long(6) == 1L,
                channel = r.long(7) == 1L,
            )
        }

    /** K57: the messages [ids], opened; a row that no longer opens is left out. */
    fun open(ids: Collection<String>): List<JournalMessage> =
        ids.distinct().chunked(MAX_ARGS).flatMap { chunk -> db.query(DigestSql.byIds(chunk.size), chunk, ::message).filterNotNull() }

    private fun message(r: SqlRow): JournalMessage? {
        val body = r.string(7)?.let(box::open)?.let { runCatching { Json.parseToJsonElement(it) as JsonObject }.getOrNull() } ?: return null
        return JournalMessage(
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
            channel = r.long(8) == 1L,
        )
    }

    /** When the owner's own messages were seen, by chat id, over the whole retention. */
    fun ownerTimes(): Map<String, List<Long>> =
        db.query(DigestSql.OWNER_SINCE, listOf(cutoff(clock()))) { r -> r.string(0) to r.long(1) }
            .mapNotNull { (chat, at) -> if (chat == null || at == null) null else chat to at }
            .groupBy({ it.first }, { it.second })

    /** K57: the counts per app of the days from [since] (epoch ms) on. */
    fun stats(since: Long): List<AppDayStats> =
        db.query(DigestSql.STATS_SINCE, listOf(day(since))) { r ->
            AppDayStats(
                day = r.string(0).orEmpty(),
                packageName = r.string(1).orEmpty(),
                appLabel = r.string(2).orEmpty(),
                seen = (r.long(3) ?: 0L).toInt(),
                kept = (r.long(4) ?: 0L).toInt(),
                otp = (r.long(5) ?: 0L).toInt(),
                bank = (r.long(6) ?: 0L).toInt(),
                dup = (r.long(7) ?: 0L).toInt(),
            )
        }

    fun prune() {
        val now = clock()
        lastPrune = now
        db.exec(DigestSql.PRUNE, listOf(cutoff(now)))
        db.exec(DigestSql.PRUNE_STATS, listOf(day(cutoff(now))))
    }

    /** Settings «Удалить все чаты и память» (FullWipe): every message and every count. */
    fun clear() {
        db.exec(DigestSql.CLEAR)
        db.exec(DigestSql.CLEAR_STATS)
    }

    /** Rows before this are past the retention. */
    fun cutoff(now: Long): Long = now - retentionDays * DAY_MS

    /** The local day of [at], as digest_stats keeps it. */
    fun day(at: Long): String = Instant.ofEpochMilli(at).atZone(zone()).toLocalDate().toString()

    private fun seal(m: JournalMessage): String = box.seal(
        buildJsonObject {
            put("c", m.chat)
            put("f", m.from)
            put("t", m.text)
        }.toString(),
    )

    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.content.orEmpty()

    companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val DEFAULT_DAYS = 30
        const val MIN_DAYS = 1
        const val MAX_DAYS = 365
        private const val PRUNE_EVERY_MS = 60L * 60 * 1000
        private const val MAX_ARGS = 500
        const val MAX_ROWS = 2_000
    }
}
