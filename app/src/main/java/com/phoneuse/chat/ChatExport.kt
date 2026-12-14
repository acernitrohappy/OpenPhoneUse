package com.phoneuse.chat

import android.content.Context
import android.net.Uri
import com.phoneuse.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Settings "대화 내보내기": every conversation with its messages (text, steps, when, attached file names) as one
 * JSON file. Cards and memories are not included; the file is the user's to keep or share.
 *
 * K29 (audit finding 19): the file is no longer dropped into the shared Downloads folder, which apps with file
 * access and sync services read. The user first sees [WARNING] (the file is not encrypted), then picks the place
 * in the system file picker (Storage Access Framework, ACTION_CREATE_DOCUMENT); [saveTo] writes only there.
 */
object ChatExport {
    private val pretty = Json { prettyPrint = true }

    fun json(conversations: List<Pair<Conversation, List<ChatMessage>>>, exportedAt: Long): String {
        val root = buildJsonObject {
            put("app", "Lucirion Voice")
            put("exported_at", Instant.ofEpochMilli(exportedAt).toString())
            putJsonArray("conversations") {
                for ((c, messages) in conversations) {
                    add(
                        buildJsonObject {
                            put("id", c.id)
                            put("title", c.title)
                            put("updated_at", Instant.ofEpochMilli(c.updatedAt).toString())
                            put("messages", messagesJson(messages))
                        },
                    )
                }
            }
        }
        return pretty.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), root)
    }

    private fun messagesJson(messages: List<ChatMessage>): JsonArray = buildJsonArray {
        for (m in messages) {
            add(
                buildJsonObject {
                    put("role", m.role.name.lowercase())
                    put("text", m.text)
                    put("created_at", Instant.ofEpochMilli(m.createdAt).toString())
                    if (m.steps.isNotEmpty()) putJsonArray("steps") { m.steps.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.text)) } }
                    val names = m.attachments.mapNotNull { it.name }
                    if (names.isNotEmpty()) putJsonArray("attachments") { names.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                },
            )
        }
    }

    /** The file name for an export made at [at], e.g. phone-use-chats-20261102-2130.json. */
    fun fileName(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        "phone-use-chats-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(zone).format(Instant.ofEpochMilli(at)) + ".json"

    /** The export's MIME type, for the file picker. */
    const val MIME = "application/json"

    /** What the user reads before choosing where to save: the file is plain text, readable by anything that gets it. */
    val WARNING: String
        get() = tr(
            "The export is an open, unencrypted file with all your chats. Anyone or any app that gets the file can read it. Choose a place only you can reach, and do not put it in shared or synced folders.",
            "내보낸 파일은 암호화되지 않은 열린 파일이고 모든 대화가 들어 있어요. 파일을 가진 사람이나 앱은 누구나 읽을 수 있어요. 나만 열 수 있는 곳을 고르고, 공유 폴더나 동기화 폴더에는 두지 마세요.",
        )

    /** Writes the export into [uri], the document the user created in the system file picker. */
    suspend fun saveTo(context: Context, repo: ChatRepository, uri: Uri, now: Long = System.currentTimeMillis()) {
        // All of it off the main thread: reading every conversation and building the JSON can be large.
        withContext(Dispatchers.IO) {
            val all = repo.conversations().first().map { it to repo.messages(it.id).first() }
            val text = json(all, now)
            // "wt": a file picked again is replaced, not partly overwritten.
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: error("cannot write")
        }
    }
}
