package com.phoneuse.digest

import com.phoneuse.security.SecretBox
import com.phoneuse.understand.JdbcSqlPort
import java.sql.DriverManager
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Base64

/** A reversible stand-in for the Keystore box: the stored body is not readable as plain text. */
class FakeBox : SecretBox {
    override fun seal(plain: String) = "sealed:" + Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))

    override fun open(sealed: String): String? =
        if (!sealed.startsWith("sealed:")) null else String(Base64.getDecoder().decode(sealed.removePrefix("sealed:")), Charsets.UTF_8)
}

object DigestTestData {
    val zone: ZoneId = ZoneId.of("Europe/Sofia")
    val now: ZonedDateTime = ZonedDateTime.of(2026, 12, 2, 21, 0, 0, 0, zone)
    val nowMs: Long = now.toInstant().toEpochMilli()

    fun at(hour: Int, minute: Int = 0, daysAgo: Long = 0): Long =
        now.minusDays(daysAgo).withHour(hour).withMinute(minute).toInstant().toEpochMilli()

    fun freshDb(): JdbcSqlPort = JdbcSqlPort(DriverManager.getConnection("jdbc:sqlite::memory:")).also { db ->
        DigestSql.CREATE.forEach { db.exec(it) }
    }

    /** K05's tests keep their 7 days; K57 made the phone's default 30 (Settings), tested in K57JournalDbTest. */
    fun journal(db: JdbcSqlPort = freshDb(), days: Int = 7, clock: () -> Long = { nowMs }) =
        DigestJournal(db, FakeBox(), clock).also { it.retentionDays = days }

    /** A MessagingStyle chat notification; a null sender is the owner. */
    fun chat(
        pkg: String,
        app: String,
        key: String,
        title: String,
        vararg messages: Triple<String?, String, Long>,
        group: Boolean = false,
        conversation: String? = null,
    ) = IncomingNotice(
        key = key,
        packageName = pkg,
        appLabel = app,
        category = "msg",
        title = title,
        text = messages.last().second,
        postedAt = messages.maxOf { it.third },
        conversationTitle = conversation,
        group = group,
        messages = messages.map { IncomingNotice.Message(it.first, it.second, it.third) },
    )

    /** A plain notification (e-mail, a simple SMS app). */
    fun plain(pkg: String, app: String, key: String, title: String, text: String, at: Long, category: String? = null) =
        IncomingNotice(key, pkg, app, category, title, text, at)

    const val WA = "com.whatsapp"
    const val TG = "org.telegram.messenger"
    const val GM = "com.google.android.gm"
    const val SMS = "com.google.android.apps.messaging"
    const val VIBER = "com.viber.voip"

    /**
     * The owner's day: 24 posted notifications (updates of the same chat included) from WhatsApp, Telegram, Viber,
     * Gmail and SMS, one-time codes, a store update and yesterday's message.
     */
    fun day(): List<IncomingNotice> {
        val ivan1 = Triple("Иван Петров", "Доброе утро", at(9))
        val ivan2 = Triple("Иван Петров", "Сколько стоит контейнер кофе?", at(9, 5))
        val anna1 = Triple("Анна", "Когда отправите образцы", at(10))
        val annaMe = Triple<String?, String, Long>(null, "Завтра утром", at(10, 10))
        val anna2 = Triple("Анна", "Спасибо!", at(11))
        val carlosMe = Triple<String?, String, Long>(null, "Hola Carlos", at(8))
        val carlos = Triple("Carlos", "¿Cuándo llega el pedido?", at(12))
        val oleg = Triple("Олег", "Машина вышла из Бреста", at(16))
        val maria = Triple("Мария", "Кто встретит на таможне?", at(16, 30))
        val camp1 = Triple("Ольга", "Фото с лагеря", at(17))
        val camp2 = Triple("Ирина", "Спасибо организаторам", at(17, 10))
        val camp3 = Triple("Павел", "Отличный день", at(17, 20))
        return listOf(
            chat(WA, "WhatsApp", "wa|ivan", "Иван Петров", Triple("Иван Петров", "Вчерашнее", at(20, daysAgo = 1))),
            chat(WA, "WhatsApp", "wa|ivan", "Иван Петров", ivan1),
            // The same chat updated with one more message: only the new one is added.
            chat(WA, "WhatsApp", "wa|ivan", "Иван Петров (2 сообщения)", ivan1, ivan2),
            chat(WA, "WhatsApp", "wa|ivan", "Иван Петров (2 сообщения)", ivan1, ivan2),
            chat(TG, "Telegram", "tg|anna", "Анна", anna1),
            chat(TG, "Telegram", "tg|anna", "Анна", anna1, annaMe),
            chat(TG, "Telegram", "tg|anna", "Анна", anna1, annaMe, anna2),
            chat(WA, "WhatsApp", "wa|carlos", "Carlos", carlosMe),
            chat(WA, "WhatsApp", "wa|carlos", "Carlos", carlosMe, carlos),
            plain(GM, "Gmail", "gm|petr", "Petr Supplier", "Price list attached, please confirm the order", at(13), "email"),
            // Gmail posts the same mail again (sound, then silent update): no second message.
            plain(GM, "Gmail", "gm|petr", "Petr Supplier", "Price list attached, please confirm the order", at(13, 1), "email"),
            plain(GM, "Gmail", "gm|bank", "Bank Notices", "Your statement is ready", at(14), "email"),
            chat(VIBER, "Viber", "vb|sergey", "Сергей", Triple("Сергей", "Я на месте", at(15))),
            chat(WA, "WhatsApp", "wa|belalko", "Белалко логистика: Олег", oleg, group = true, conversation = "Белалко логистика"),
            chat(WA, "WhatsApp", "wa|belalko", "Белалко логистика: Мария", oleg, maria, group = true, conversation = "Белалко логистика"),
            chat(TG, "Telegram", "tg|camp", "CAMP родители", camp1, group = true, conversation = "CAMP родители"),
            chat(TG, "Telegram", "tg|camp", "CAMP родители", camp1, camp2, group = true, conversation = "CAMP родители"),
            chat(TG, "Telegram", "tg|camp", "CAMP родители", camp1, camp2, camp3, group = true, conversation = "CAMP родители"),
            // One-time codes: never stored.
            chat(SMS, "Messages", "sms|bank", "Belarusbank", Triple("Belarusbank", "Ваш код подтверждения: 482913", at(18))),
            plain(SMS, "Messages", "sms|g", "Google", "G-123456 is your Google verification code", at(18, 5), "msg"),
            chat(TG, "Telegram", "tg|777000", "Telegram", Triple("Telegram", "Код для входа в Telegram: 55821", at(18, 10))),
            // Not a messenger: not stored.
            plain("com.android.vending", "Google Play", "play|1", "Приложения обновлены", "Обновлено 5 приложений", at(19)),
            plain("com.android.vending", "Google Play", "play|2", "Сколько места?", "Освободите место", at(19, 5)),
            chat(VIBER, "Viber", "vb|sergey", "Сергей", Triple("Сергей", "Я на месте", at(15))),
        )
    }
}
