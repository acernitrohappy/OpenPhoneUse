package com.phoneuse.digest

import com.phoneuse.i18n.tr
import com.phoneuse.phone.SmsParsers
import com.phoneuse.phone.StoredNotification
import com.phoneuse.risk.BankAppPolicy
import java.time.ZonedDateTime

/**
 * GOLOS K93: «прочитай уведомления» without the model: the notifications still in the shade, newest first, each as its app,
 * title and text. A bank's notice is only counted, a code is masked ([SmsParsers.maskCodes]), as everywhere. Pure.
 */
object NoticesQuick {
    private const val MAX_SAID = 6
    private const val MAX_TEXT = 140

    fun speak(all: List<StoredNotification>, now: ZonedDateTime, accessOn: Boolean): String {
        if (!accessOn) return MessagesToday.NO_ACCESS
        val shade = all.filter { it.removedAt == null && (it.title.isNotBlank() || it.text.isNotBlank()) }
            .sortedByDescending { it.postedAt }.distinctBy { listOf(it.packageName, it.title, it.text) }
        val (bank, open) = shade.partition { BankAppPolicy.isBlocked(it.packageName, it.appLabel) }
        val lines = ArrayList<String>()
        if (open.isEmpty()) {
            lines += if (bank.isEmpty()) tr("There are no notifications.", "알림이 없어요.") else tr("There are no notifications except the bank's.", "은행 알림 말고는 알림이 없어요.")
        } else {
            val n = open.size
            lines += tr("Notifications: $n.", "알림 ${n}개.")
            for (s in open.take(MAX_SAID)) {
                val both = s.title + "\n" + s.text
                val words = listOf(s.title, s.text).map { SmsParsers.maskCodes(it.replace(Regex("\\s+"), " ").trim(), both) }.filter { it.isNotEmpty() }.distinct()
                lines += "• ${s.appLabel}, ${DailyDigest.clock(s.postedAt, now)}: " + words.joinToString(": ").take(MAX_TEXT)
            }
            val more = open.size - MAX_SAID
            if (more > 0) lines += tr("…and $more more.", "…그리고 ${more}개 더.")
        }
        if (bank.isNotEmpty()) {
            val b = bank.size
            lines += tr("From banks: $b, I do not read them aloud.", "은행 알림 ${b}개는 읽지 않아요.")
        }
        return lines.joinToString("\n")
    }
}
