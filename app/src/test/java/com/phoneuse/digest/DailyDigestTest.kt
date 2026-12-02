package com.phoneuse.digest

import com.phoneuse.digest.DigestTestData.WA
import com.phoneuse.digest.DigestTestData.at
import com.phoneuse.digest.DigestTestData.chat
import com.phoneuse.digest.DigestTestData.now
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** K05-2: daily_digest on a day of 24 stand-in notifications: grouping, unanswered questions, order. */
class DailyDigestTest {
    private fun today(): List<ChatDigest> {
        val j = DigestTestData.journal()
        val day = DigestTestData.day()
        assertTrue(day.size >= 20)
        day.forEach { j.record(it) }
        val w = DailyDigest.window("today", now)
        return DailyDigest.chats(j.between(w.from, w.to), j.ownerTimes())
    }

    @Test fun groupsByPersonOrChatAndCountsIncomingMessages() {
        val chats = today()
        val counts = chats.associate { it.name to it.incoming }
        assertEquals(
            mapOf(
                "Иван Петров" to 2, "Анна" to 2, "Carlos" to 1, "Petr Supplier" to 1, "Bank Notices" to 1, "Сергей" to 1,
                "Белалко логистика" to 2, "CAMP родители" to 3,
            ),
            counts,
        )
        // Codes and the store's notifications are not there; yesterday's message is outside today.
        assertFalse(chats.any { it.name in setOf("Belarusbank", "Google", "Telegram", "Приложения обновлены") })
        assertFalse(chats.flatMap { it.messages }.any { it.text == "Вчерашнее" })
        assertTrue(chats.single { it.name == "Белалко логистика" }.group)
        assertFalse(chats.single { it.name == "Иван Петров" }.group)
        assertEquals(listOf("Олег", "Мария"), chats.single { it.name == "Белалко логистика" }.messages.map { it.from })
    }

    @Test fun findsQuestionsWithoutAnAnswer() {
        val byName = today().associateBy { it.name }
        // The owner wrote to Carlos this morning, so replies show here; none after the question.
        assertEquals(ReplyState.UNANSWERED, byName.getValue("Carlos").reply)
        // No owner reply was ever seen in these chats: not known.
        assertEquals(ReplyState.UNKNOWN, byName.getValue("Иван Петров").reply)
        assertEquals("Сколько стоит контейнер кофе?", byName.getValue("Иван Петров").question?.text)
        assertEquals(ReplyState.UNKNOWN, byName.getValue("Petr Supplier").reply)
        assertEquals(ReplyState.UNKNOWN, byName.getValue("Белалко логистика").reply)
        // "Когда отправите образцы" (no question mark) was answered at 10:10.
        assertEquals(ReplyState.ANSWERED, byName.getValue("Анна").reply)
        assertEquals(ReplyState.NONE, byName.getValue("Сергей").reply)
        assertEquals(ReplyState.NONE, byName.getValue("Bank Notices").reply)
        assertNull(byName.getValue("CAMP родители").question)
    }

    @Test fun personalBeforeGroupsAndQuestionsBeforeInformation() {
        assertEquals(
            listOf("Carlos", "Petr Supplier", "Иван Петров", "Сергей", "Bank Notices", "Анна", "Белалко логистика", "CAMP родители"),
            today().map { it.name },
        )
    }

    @Test fun aReplyAfterThePeriodStillAnswersYesterdaysQuestion() {
        val j = DigestTestData.journal()
        j.record(chat(WA, "WhatsApp", "k", "Иван", Triple("Иван", "Можете прислать прайс?", at(20, daysAgo = 1))))
        val w = DailyDigest.window("yesterday", now)
        assertEquals(ReplyState.UNKNOWN, DailyDigest.chats(j.between(w.from, w.to), j.ownerTimes()).single().reply)
        j.record(chat(WA, "WhatsApp", "k", "Иван", Triple("Иван", "Можете прислать прайс?", at(20, daysAgo = 1)), Triple(null, "Да, утром", at(8))))
        assertEquals(ReplyState.ANSWERED, DailyDigest.chats(j.between(w.from, w.to), j.ownerTimes()).single().reply)
    }

    @Test fun questionHeuristic() {
        listOf(
            "Сколько стоит?", "Когда будет отгрузка", "Можете завтра", "Какая цена за тонну", "how much for 20 bags",
            "please confirm the order", "Cuándo llega", "precio por kilo", "Ready?",
        ).forEach { assertTrue(it, DailyDigest.isQuestion(it)) }
        listOf("Машина вышла", "Спасибо!", "Отличный день", "Your statement is ready", "Llegó el pedido").forEach {
            assertFalse(it, DailyDigest.isQuestion(it))
        }
    }

    @Test fun reportSaysItsBasisAndFitsTheLocalModel() {
        val out = Json.parseToJsonElement(DailyDigest.report(DailyDigest.window(null, now), today(), now)) as JsonObject
        assertEquals("today", (out["period"] as JsonPrimitive).content)
        assertEquals(DailyDigest.basis, (out["basis"] as JsonPrimitive).content)
        assertEquals(13, (out["messages"] as JsonPrimitive).int)
        assertEquals(8, (out["chats"] as JsonPrimitive).int)
        assertEquals(4, (out["open_questions"] as JsonPrimitive).int)
        val first = (out["people"] as JsonArray)[0] as JsonObject
        assertEquals("Carlos", (first["name"] as JsonPrimitive).content)
        assertEquals("unanswered", (first["reply"] as JsonPrimitive).content)
        assertEquals("¿Cuándo llega el pedido?", (first["question"] as JsonPrimitive).content)
        // The owner's own message is marked as theirs.
        assertTrue(((first["last"] as JsonArray).first() as JsonObject)["from"].toString().contains("me"))

        // Two months of chats: still within the local model's tool output, with what was left out counted.
        val j = DigestTestData.journal()
        repeat(60) { i ->
            j.record(chat(WA, "WhatsApp", "k$i", "Клиент $i", Triple("Клиент $i", "Длинное сообщение номер $i ".repeat(12) + "?", at(9, i % 60))))
        }
        val w = DailyDigest.window("today", now)
        val big = DailyDigest.report(w, DailyDigest.chats(j.between(w.from, w.to), j.ownerTimes()), now)
        assertTrue(big.length <= DailyDigest.MAX_CHARS)
        val parsed = Json.parseToJsonElement(big) as JsonObject
        assertEquals(60, (parsed["chats"] as JsonPrimitive).int)
        assertTrue((parsed["more_chats"] as JsonPrimitive).int > 0)
    }

    @Test fun periods() {
        val today = DailyDigest.window("today", now)
        assertEquals(at(0), today.from)
        val y = DailyDigest.window("yesterday", now)
        assertEquals(at(0, daysAgo = 1), y.from)
        assertEquals(at(0), y.to)
        assertEquals("today", DailyDigest.window(null, now).period)
    }
}
