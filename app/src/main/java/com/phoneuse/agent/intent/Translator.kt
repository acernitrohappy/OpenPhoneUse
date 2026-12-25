package com.phoneuse.agent.intent

import com.phoneuse.agent.OtherMessenger
import com.phoneuse.agent.QuickExtra
import com.phoneuse.agent.QuickIntent
import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * GOLOS K108: live words no rule read («хочу поговорить с Натальей Ивановной») → ONE ready command («позвони Наталье
 * Ивановне»), by the model on the owner's own computer (its graphics card answers in 0.2 s). The model never acts and never
 * sees a screen here: it only rewrites a phrase, and what it wrote is used only when the exact rules read it, every name and
 * word in it was said by the person ([accept]) and the person says «да» to the question. Measured 26.12 on the owner's RTX 4060
 * (212 phrases): alone the model took 69 of 156 stories and refusals for commands, so its answer is never done unasked.
 */
class Translator(private val model: ModelClient) {
    /** The command [message] means, in the exact rules' words, or null (not one, not sure, too slow, no computer). */
    suspend fun command(message: String): String? {
        val said = Utterance.fluent(message)
        if (!worth(said)) return null
        val answer = try {
            withTimeoutOrNull(WAIT_MS) { model.next(PROMPT, SHOTS + InputItem.UserText(said), emptyList()).text }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        return accept(said, answer)
    }

    companion object {
        /** A cold model takes 10 s to load; the request then goes its usual way (and warms the model). */
        const val WAIT_MS = 3_000L
        private const val MAX_CHARS = 200
        private const val STEM = 4

        fun question(command: String): String = tr("Did you mean «$command»? Yes or no.", "«$command»라는 뜻인가요? 예 또는 아니요.")

        /** Whether [said] may be a request to the phone at all: no refusal, no story, nobody else's words, no «why». */
        fun worth(said: String): Boolean {
            if (said.length > MAX_CHARS || Spoken.toOther(said) || OtherMessenger.parse(said) != null) return false
            val w = words(said)
            return w.size in 2..24 && w.none { it in NOT_ASKED } && !Spoken.told(w)
        }

        /** [answer] of the model, when it is one command the rules read and it holds nothing the person did not say; else null. */
        fun accept(said: String, answer: String): String? {
            val a = answer.replace(Regex("(?s)<think>.*?</think>"), "").trim().trim('«', '»', '"', '.', ' ')
            if (a.isEmpty() || a.length > MAX_CHARS || '\n' in a || '<' in a || a.lowercase() == "нет") return null
            if (!worth(said) || OtherMessenger.parse(a) != null) return null
            val low = said.lowercase().replace('ё', 'е')
            WHOLE[a.lowercase()]?.let { need -> return a.takeIf { need.containsMatchIn(low) } }
            val intent = QuickIntent.parse(a) ?: return null
            val anchor = anchor(intent) ?: return null
            if (!anchor.containsMatchIn(low)) return null
            val stems = words(said).map { it.take(STEM) }.toSet()
            for (w in words(a)) {
                if (w in COMMAND || w.length < 3) continue
                if (w.first().isDigit()) {
                    if (intent !is QuickIntent.Timer && w !in words(said)) return null
                } else if (w.take(STEM) !in stems) {
                    return null
                }
            }
            // The text of a message is the person's own words, in their order.
            if (intent is QuickIntent.Message && !squeezed(low).contains(squeezed(intent.text.lowercase().replace('ё', 'е')))) return null
            return a
        }

        private fun words(s: String): List<String> = s.lowercase().replace('ё', 'е').split(Regex("[^a-zа-я0-9]+")).filter { it.isNotEmpty() }
        private fun squeezed(s: String): String = words(s).joinToString(" ")

        private val NOT_ASKED = setOf("не", "нельзя", "незачем", "никому", "никогда", "зачем", "почему", "отчего", "если", "вчера", "позавчера", "раньше", "передумал", "передумала")

        /** The command's own words, which the person need not have said. */
        private val COMMAND = setOf(
            "открой", "позвони", "напиши", "ответь", "ватсап", "телеграм", "прочитай", "сообщения", "кто", "мне", "писал", "звонил", "звонит", "возьми", "положи", "трубку",
            "уведомления", "что", "экране", "повтори", "поставь", "таймер", "минут", "минуты", "минуту", "будильник", "отмени", "напомни", "какие", "меня", "напоминания", "громче", "тише",
            "включи", "выключи", "фонарик", "настройки", "сколько", "заряда", "свободной", "памяти", "который", "час", "какое", "сегодня", "число", "музыку", "паузу", "следующий",
            "предыдущий", "трек", "найди", "интернете", "маршрут", "говори", "медленнее", "быстрее", "запиши", "заметку",
        )

        /** Commands of the journal, the screen and the player: no words of the person in them, so only what must have been said. */
        private val WHOLE = mapOf(
            "прочитай уведомления" to Regex("уведомлен|оповещен"),
            "что на экране" to Regex("экран"),
            "включи музыку" to Regex("музык|послуш"),
            "повтори" to Regex("повтор|разок|ещ[её] раз"),
            "что ты умеешь" to Regex("помоги|пользова|умеешь"),
        )

        private val CALLS = Regex("звон|звяк|набер|набра|набир|соедин|поговор|связ|вызов|вызв")
        private val WRITES = Regex("напиш|пиши|черкн|скаж|сообщ|отправ|скинь|скину|переда|спроси|написа|кинь|поздрав")
        private val READS = Regex("проч|чита|сообщени|писал|пишет|прислал|переписк|новеньк|новог")

        /** What the person must have said for this kind of command to be asked about; null: never by the translator. */
        private fun anchor(i: QuickIntent): Regex? = when (i) {
            is QuickIntent.OpenApp -> Regex("откр|запуст|зайд|зайти|перейд|перейти|включ|покаж|нуж|хочу|хоч")
            is QuickIntent.Call -> CALLS
            is QuickIntent.Message, is QuickIntent.ReplyLast -> WRITES
            is QuickIntent.ReadMessages -> READS
            is QuickIntent.Timer -> Regex("таймер|минут|час|секунд|засек|пикн")
            is QuickIntent.Alarm -> Regex("будильн|буди|подним|подъем|вста")
            is QuickIntent.Remind -> Regex("напомн|напомин|забы")
            is QuickIntent.Volume -> Regex("тиш|тих|громк|громч|громос|звук|орет|оглох")
            is QuickIntent.Flashlight -> Regex("фонар|свет|посвет|темн")
            is QuickIntent.Media -> Regex("музык|трек|песн|пауз|послуш|играй|следующ|предыдущ|плеер")
            is QuickIntent.PhoneStatus -> Regex("заряд|батаре|акумул|аккумул|процент|памят|сел|сяд|садит|разряд")
            QuickIntent.Time -> Regex("времен|врем|час")
            QuickIntent.Date -> Regex("числ|дат|день")
            is QuickIntent.RecentCalls -> Regex("звон|вызов|пропущ")
            is QuickIntent.SettingsPage -> Regex("настро")
            is QuickIntent.Route -> Regex("маршрут|дорог|доехать|добра|дойти|проехать|пройти|как")
            is QuickIntent.Extra -> if (i.what is QuickExtra.Note) Regex("запиш|запомн|заметк") else null
            else -> null
        }

        const val PROMPT = """Ты переводишь живую русскую речь в ОДНУ готовую команду телефона. Ответь только командой из списка, подставив слова человека. Ничего не добавляй от себя.
Команды:
открой <приложение>
позвони <кому>
напиши <кому>: <текст>
напиши в ватсап <кому>: <текст>
напиши в телеграм <кому>: <текст>
ответь: <текст>
прочитай сообщения
кто мне писал
кто мне звонил
кто звонит
возьми трубку
положи трубку
прочитай уведомления
что на экране
повтори
поставь таймер на <время>
поставь будильник на <время и дни>
отмени будильник
напомни <когда> <что>
какие у меня напоминания
громче
тише
включи фонарик
выключи фонарик
открой настройки <раздел>
сколько заряда
сколько свободной памяти
который час
какое сегодня число
включи музыку
поставь на паузу
следующий трек
найди в интернете <что>
маршрут до <места>
говори медленнее
говори быстрее
запиши заметку <текст>
стоп
что ты умеешь
НЕТ
Правила:
1. Команда НЕТ, если человек рассказывает, рассуждает, спрашивает совета, передаёт чужие слова, просит НЕ делать или говорит не с телефоном.
2. НЕТ, если такой команды в списке нет или ты не уверен.
3. Имена, время и текст сообщения бери из фразы дословно.
4. Человек поправился («маме, нет, папе») — бери последнее."""
        val SHOTS: List<InputItem> = listOf(
            "ой слушай а набери-ка мне пожалуйста Витю" to "позвони Вите", "вчера мама просила позвонить врачу" to "НЕТ",
            "в ватсапе жене черкни что задержусь на час" to "напиши в ватсап жене: задержусь на час", "не надо никому звонить" to "НЕТ",
            "темно тут посвети" to "включи фонарик", "закажи мне пиццу" to "НЕТ",
        ).flatMap { (a, b) -> listOf(InputItem.UserText(a), InputItem.AssistantText(b)) }
    }
}
