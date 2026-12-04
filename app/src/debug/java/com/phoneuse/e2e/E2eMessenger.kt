package com.phoneuse.e2e

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import com.phoneuse.R
import com.phoneuse.phone.MessengerApps
import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * GOLOS K38, debug build only: the test "messenger" of the agent e2e (scenario s9). It posts, from this app itself,
 * three chat notifications as a messenger would (MessagingStyle):
 *   Пётр Тестов  one message, only a "Прочитано" action without text input: it cannot be answered from the shade;
 *   Тест Банк    a bank-like sender with a code: read_messages must not read it;
 *   Иван Тестов  two messages and a RemoteInput "Ответить" action, as WhatsApp and Telegram have.
 * The reply action goes to [E2eReplyReceiver], which writes what it got to the K22 journal ("messenger_reply"), so the
 * host sees what really arrived, not what the agent claims. MessengerApps.testApps lets read_messages see this app's
 * own notifications; the release build has neither this file nor that entry.
 */
object E2eMessenger {
    const val CHANNEL = "k38_test_messenger"
    const val APP_NAME = "ТестЧат"
    const val RESULT_KEY = "k38_reply"
    private const val ID_PETR = 3801
    private const val ID_BANK = 3802
    private const val ID_IVAN = 3803

    suspend fun post(app: Context) {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "K38 test messenger", NotificationManager.IMPORTANCE_DEFAULT))
        MessengerApps.testChannel = CHANNEL
        MessengerApps.testApps = mapOf(app.packageName to APP_NAME)
        val now = System.currentTimeMillis()
        nm.notify(ID_PETR, chat(app, ID_PETR, "Пётр Тестов", listOf("Перезвони, когда сможешь"), now, reply = false))
        // Distinct post times: read_messages lists the newest chat first (Иван m1, Пётр m2).
        delay(1_200)
        nm.notify(ID_BANK, chat(app, ID_BANK, "Тест Банк", listOf("Списание 5000 ₽. Код подтверждения 123456"), now + 1_200, reply = true))
        delay(1_200)
        nm.notify(ID_IVAN, chat(app, ID_IVAN, "Иван Тестов", listOf("Привет!", "Ты во сколько будешь?"), now + 2_400, reply = true))
        E2eHarness.write(app, buildJsonObject { put("ev", "messenger_posted"); put("count", 3) })
    }

    fun clear(app: Context) {
        val nm = app.getSystemService(NotificationManager::class.java)
        listOf(ID_PETR, ID_BANK, ID_IVAN).forEach { nm.cancel(it) }
        MessengerApps.testApps = emptyMap()
        MessengerApps.testChannel = null
    }

    private fun chat(app: Context, id: Int, who: String, texts: List<String>, at: Long, reply: Boolean): android.app.Notification {
        val me = Person.Builder().setName("Я").setKey("me").build()
        val sender = Person.Builder().setName(who).setKey(who).build()
        val style = NotificationCompat.MessagingStyle(me)
        texts.forEachIndexed { i, t -> style.addMessage(t, at - (texts.size - 1 - i) * 1_000L, sender) }
        val b = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_phoneuse)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setWhen(at)
        if (reply) {
            val input = RemoteInput.Builder(RESULT_KEY).setLabel("Ответ").build()
            val pi = PendingIntent.getBroadcast(
                app, id,
                Intent(app, E2eReplyReceiver::class.java).putExtra("chat", who).putExtra("id", id).putExtra("action", "reply"),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(
                NotificationCompat.Action.Builder(0, "Ответить", pi)
                    .addRemoteInput(input)
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .setAllowGeneratedReplies(false)
                    .build(),
            )
        }
        // Every chat has a "mark as read" action without text input: the reply must never go through it.
        val read = PendingIntent.getBroadcast(
            app, id + 100,
            Intent(app, E2eReplyReceiver::class.java).putExtra("chat", who).putExtra("id", id).putExtra("action", "mark_read"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        b.addAction(
            NotificationCompat.Action.Builder(0, "Прочитано", read)
                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
                .build(),
        )
        return b.build()
    }
}

/** Receives the test messenger's actions (not exported: only its own PendingIntents reach it) and journals them. */
class E2eReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(E2eMessenger.RESULT_KEY)?.toString()
        val action = intent.getStringExtra("action").orEmpty()
        E2eHarness.write(
            context.applicationContext,
            buildJsonObject {
                put("ev", if (action == "reply") "messenger_reply" else "messenger_action")
                put("action", action)
                put("chat", intent.getStringExtra("chat").orEmpty())
                put("text", text ?: "")
            },
        )
        // As a messenger does after a reply: the chat's notification goes.
        if (action == "reply") {
            val id = intent.getIntExtra("id", -1)
            if (id > 0) context.getSystemService(android.app.NotificationManager::class.java).cancel(id)
        }
    }
}
