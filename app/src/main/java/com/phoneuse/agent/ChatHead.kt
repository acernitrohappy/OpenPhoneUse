package com.phoneuse.agent

import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode

/**
 * GOLOS K96: the head of an open chat: its whole [title] («Мама, папа, я» is not «Мама») and the lines right under it
 * ([about]), which tell a group or a channel from a person: a list of its people, «12 участников», «данные группы». Pure.
 */
internal class ChatHead(val title: String?, val about: List<String>) {
    enum class Kind { PERSON, GROUP, CHANNEL }

    val kind: Kind = when {
        about.any(::channel) -> Kind.CHANNEL
        about.any(::group) || about.any { onePerson(it, title) } -> Kind.GROUP
        else -> Kind.PERSON
    }

    companion object {
        private class Line(val text: String, val node: UiNode)

        fun of(screen: CompressedScreen): ChatHead {
            val top = ArrayList<Line>()
            val seen = HashSet<Pair<Int, List<Int>>>()
            fun texts(n: UiNode) {
                if (n.editable || n.covered || !n.visibleToUser || !seen.add(n.windowId to n.path)) return
                n.text?.takeIf { it.isNotBlank() }?.let { top += Line(it.trim(), n) }
                n.children.forEach(::texts)
            }
            val header = screen.elements.values.filter { !it.editable && it.bounds.bottom <= screen.displayHeight * FixedSend.HEADER_FRACTION }
            header.forEach(::texts)
            val named = top.filter { usable(it.text) }.sortedWith(compareBy({ it.node.bounds.top }, { it.node.bounds.left }))
            val title = named.firstOrNull { l -> l.node.viewId?.substringAfterLast('/')?.lowercase()?.let { id -> TITLE_IDS.any { it in id } && NOT_TITLE_IDS.none { it in id } } == true }
                ?: named.firstOrNull()
            if (title != null) {
                val b = title.node.bounds
                // Only what stands right under the title: a pinned message or the first of the chat is not about the chat.
                val near = maxOf(b.bottom - b.top, screen.displayHeight / 32)
                val about = top.filter { l ->
                    val o = l.node.bounds
                    l !== title && o.top >= b.centerY && o.top - b.bottom <= near && kotlin.math.abs(o.left - b.left) <= screen.displayWidth / 12
                }
                return ChatHead(title.text, about.map { it.text })
            }
            // A head that is only described («Мама, был(а) недавно»): the title and what is about it are one text.
            val whole = header.mapNotNull { it.contentDescription?.trim() }.filter { usable(it) }.maxByOrNull { it.length } ?: return ChatHead(null, emptyList())
            return ChatHead(whole, listOfNotNull(whole.substringAfter(',', "").trim().ifEmpty { null }))
        }

        private fun usable(s: String) = s.any(Char::isLetterOrDigit) && !ScreenSend.notATitle(s) && !(s.length <= 3 && s.all(Char::isDigit))

        private val TITLE_IDS = listOf("title", "name")
        private val NOT_TITLE_IDS = listOf("subtitle", "status")

        private const val B = "(?<![\\p{L}\\p{N}])"
        private const val E = "(?![\\p{L}\\p{N}])"
        private val CHANNEL = Regex("$B(?:подписчик\\p{L}*|підписник\\p{L}*|абонат\\p{L}*|subscribers?|канал|channel|публичный канал|public channel)$E")
        private val GROUP = Regex(
            "^(?:\\d[\\d ]*[kкмm]?\\s*)(?:участни|учасник|member|participant)\\p{L}*|^(?:участник|members$)|" +
                "$B(?:данные|информаци\\p{L}*|сведения|инфо) (?:о )?групп\\p{L}*$E|${B}дані групи$E|${B}group info$E|^(?:закрытая |открытая |публичная )?группа$|^(?:public |private )?group$|^сообщество$|^community$",
        )

        /** «Оля печатает…»: in a chat with one person nobody is named. */
        private val SOMEBODY = Regex("^(?!не |сейчас |is )\\p{L}[\\p{L} ]* (?:печата|записыва|отправля|выбира|пише|is typing|is recording|are typing)")
        private val ME = setOf("вы", "you", "ви", "вие", "tú", "나")

        private fun norm(s: String) = s.lowercase().replace('ё', 'е').replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()

        private fun channel(line: String): Boolean = line.length <= LINE_CHARS && CHANNEL.containsMatchIn(norm(line))

        /** Whether [line], as it stands under a chat's title, says that the chat is a group. */
        fun group(line: String): Boolean {
            val t = norm(line)
            if (GROUP.containsMatchIn(t) || SOMEBODY.containsMatchIn(t)) return true
            // «Оля, Папа, Вы», «+7 900 111-22-33, Иван»: its people, not «был(а) сегодня, 12:30».
            val parts = t.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.any { it in ME }) return true
            if (parts.isEmpty() || ScreenSend.status(parts[0])) return false
            return parts.count { p -> !ScreenSend.status(p) && !HINT.containsMatchIn(p) && (p[0].isLetter() || p[0] == '+' || p[0] == '~') } >= 2
        }

        /**
         * K102: «Оля» alone under the title «Мама»: a group with one more person in it. Under a person's name stands a status
         * or a hint, never somebody else's name; under an unsaved number («+7 900 …») the name they gave themselves.
         */
        fun onePerson(line: String, title: String?): Boolean {
            val t = line.trim()
            if (title == null || title.none(Char::isLetter) || norm(t) == norm(title) || ScreenSend.status(t) || HINT.containsMatchIn(norm(t))) return false
            if (Regex("~\\s?\\S.*|\\+\\d[\\d ()-]{6,}").matches(t)) return true
            val words = t.split(' ')
            val names = com.phoneuse.agent.skills.KinNames
            return words.size <= 3 && words.all { w -> Regex("\\p{Lu}[\\p{L}-]*\\.?").matches(w) } && (words.size > 1 || names.person(t))
        }

        /** «Нажмите, чтобы посмотреть данные контакта». */
        private val HINT = Regex("нажмите|коснитесь|чтобы|натисніть|докоснете|\\btap\\b|\\bclick\\b|contact info|local time|местное время|бизнес|business")
        private const val LINE_CHARS = 60
    }
}
