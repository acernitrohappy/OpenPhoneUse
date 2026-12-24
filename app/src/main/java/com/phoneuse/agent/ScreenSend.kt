package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode

/**
 * GOLOS K89 (audit finding S7): a message about to go out with a tap on an app's own send button, as its card and the
 * voice tell it: who gets it and the whole text, not «tap: Отправить». [who]: the open chat's title, or null when the
 * screen shows none; [text]: what the message field holds, or null (a photo, a voice message); [kind] (K96): «группа» or
 * «канал» when the chat is not one person's.
 */
data class ScreenSend(val who: String?, val app: String, val text: String?, val kind: String? = null) {
    /** The card's summary; ui/chat/ConfirmCopy reads it back ([parse]). */
    fun summary(): String = "$MARK" + tr("Send → ", "보내기 → ") +
        (who ?: tr("the recipient is not visible on the screen", "받는 사람이 화면에 보이지 않아요")) + kind?.let { " ($it)" }.orEmpty() + "\n$app\n" +
        (text ?: tr("no text: an attachment or a voice message", "글 없음: 첨부 파일이나 음성 메시지"))

    companion object {
        /** A private-use marker, as the other tools' summaries have (SmsTool, MessengerReply …). */
        const val MARK = '\uE006'

        /** (who, app, text) of a [summary], or null for any other summary. */
        fun parse(summary: String): Triple<String, String, String>? {
            if (summary.firstOrNull() != MARK) return null
            val rest = summary.drop(1).substringAfter("→ ", summary.drop(1))
            val lines = rest.split('\n', limit = 3)
            return Triple(lines[0].trim(), lines.getOrElse(1) { "" }.trim(), lines.getOrElse(2) { "" })
        }

        /**
         * The open chat's title: the first named text at the top of [screen] ([FixedSend.HEADER_FRACTION]), a view whose
         * id names it before others; never a button known only by its description when a text is there. Null: none.
         */
        fun title(screen: CompressedScreen): String? {
            val top = screen.elements.entries.filter { (_, n) ->
                !n.editable && n.bounds.bottom <= screen.displayHeight * FixedSend.HEADER_FRACTION
            }
            fun name(e: Map.Entry<Int, UiNode>): String? =
                (e.value.text?.takeIf { it.isNotBlank() } ?: screen.fullLabels[e.key]?.takeIf { it.isNotBlank() })?.trim()?.lineSequence()?.first()?.trim()
            fun usable(s: String?) = s != null && s.any(Char::isLetterOrDigit) && MessengerGuard.norm(s) !in NOT_A_TITLE
            val named = top.filter { usable(name(it)) }
            return (
                named.firstOrNull { (_, n) -> n.viewId?.substringAfterLast('/')?.lowercase()?.let { id -> TITLE_IDS.any { it in id } } == true }
                    ?: named.firstOrNull { !it.value.text.isNullOrBlank() }
                    ?: named.maxByOrNull { (_, n) -> n.bounds.right - n.bounds.left }
                )?.let(::name)
        }

        /**
         * [title] without what changes by itself after it («Иван, был(а) недавно» and «Иван, печатает…» are one chat). K94:
         * only a status goes; «Мама, работа» and «Мама, дом» are two chats.
         */
        fun titleKey(title: String?): String? = title?.let { t ->
            val parts = t.split(Regex("[,|•·—]")).map { it.trim() }.filter { it.isNotEmpty() }
            MessengerGuard.norm((parts.take(1) + parts.drop(1).filterNot(::status)).joinToString(" "))
        }

        private val STATUS = Regex(
            """(?:был|була|був|бил)[аои]?(?:\(а\))?(?:\s.*)?|(?:не )?в сети.*|онлайн|офлайн|на линия|online|offline|last seen.*|active (?:now|\d.*)|en línea|""" +
                """(?:печата|записыва|отправля|выбира|пише|друку|пишет).*|(?:typing|recording|sending|choosing|escribiendo).*|""" +
                """\d[\d ]*\s*(?:участник|подписчик|учасник|підписник|участниц|абонат|member|subscriber|participant|в сети|онлайн|online|нов|непрочит|new|unread).*|""" +
                """(?:(?:в|at|today|yesterday|сегодня|вчера)\s+)*(?:at\s+)?\d{1,2}:\d{2}(?:\s*[ap]\.?m\.?)?|сегодня|вчера|today|yesterday|недавно""",
        )

        internal fun status(part: String): Boolean = STATUS.matches(part.lowercase().replace('ё', 'е').replace('\u00A0', ' ').trim())

        /**
         * K94: what tells a page of a browser from another one: its address and the words at its top (a web messenger's open
         * chat), without statuses, numbers and buttons known only by their description.
         */
        fun pageKey(screen: CompressedScreen, address: (UiNode) -> Boolean): Set<String> {
            val top = screen.elements.values.filter { n -> address(n) || !n.editable && n.bounds.bottom <= screen.displayHeight * PAGE_HEAD }
            return top.mapNotNullTo(LinkedHashSet()) { n ->
                val text = n.text?.takeIf { it.isNotBlank() } ?: return@mapNotNullTo null
                if (address(n)) return@mapNotNullTo text.trim()
                if (status(text)) null else titleKey(text)?.replace(Regex("\\d+"), "")?.replace(Regex(" +"), " ")?.trim()?.ifEmpty { null }
            }
        }

        private const val PAGE_HEAD = 0.25

        /** K96: a toolbar button's own name, never a chat's. */
        internal fun notATitle(text: String): Boolean = MessengerGuard.norm(text) in NOT_A_TITLE

        private val TITLE_IDS = listOf("title", "name", "conversation_contact", "header")
        private val NOT_A_TITLE = setOf(
            "назад", "back", "navigate up", "перейти вверх", "поиск", "search", "меню", "menu", "ещё", "еще", "more options",
            "другие параметры", "закрыть", "close", "позвонить", "call", "видеозвонок", "video call", "аудиозвонок", "voice call",
        )

        /** The text waiting in the message field of [screen] (never a field's hint, never a password or a code), or null. */
        fun draft(screen: CompressedScreen): String? = screen.elements.values
            .filter { n -> n.editable && !n.password && !n.text.isNullOrBlank() && n.text != n.hint && !SecretField.names(n, screen) }
            .maxByOrNull { it.bounds.bottom }?.text?.trim()

        /** K96: whether the lowest message of the chat on [screen] shows [text]; times and statuses under it aside. */
        fun last(text: String, screen: CompressedScreen): Boolean {
            val want = MessengerGuard.norm(text).ifEmpty { return false }
            val field = MessengerGuard.composer(screen)?.let { screen.elements[it] } ?: return false
            val low = screen.elements.entries.filter { (i, n) ->
                val label = screen.fullLabels[i].orEmpty()
                !n.editable && n.bounds.bottom <= field.bounds.top && n.bounds.top > screen.displayHeight * FixedSend.HEADER_FRACTION &&
                    label.any(Char::isLetterOrDigit) && !status(label) && !SENT_MARK.matches(MessengerGuard.norm(label))
            }.maxByOrNull { it.value.bounds.bottom } ?: return false
            return " $want " in " ${MessengerGuard.norm(screen.fullLabels[low.key].orEmpty())} "
        }

        private val SENT_MARK = Regex("отправлено|доставлено|прочитано|sent|delivered|read|seen")

        /** How many elements of [screen], text fields aside, show [text] (whole words, case and punctuation aside). */
        fun shown(text: String, screen: CompressedScreen): Int {
            val want = MessengerGuard.norm(text).ifEmpty { return screen.elements.values.count { !it.editable && it.text?.trim() == text.trim() } }
            return screen.elements.entries.count { (i, n) ->
                !n.editable && listOfNotNull(screen.fullLabels[i], n.text, n.contentDescription).any { " $want " in " ${MessengerGuard.norm(it)} " }
            }
        }
    }
}

/**
 * GOLOS K89 (S5): a SEND the user confirmed and the tap that went through. [text]: what went out, or null when the
 * screen did not show it; [before]: how many times the screen showed it before the tap; [chat]: sent in a messenger,
 * where the new message must appear.
 */
class SentProof(val text: String?, val before: Int, val chat: Boolean)
