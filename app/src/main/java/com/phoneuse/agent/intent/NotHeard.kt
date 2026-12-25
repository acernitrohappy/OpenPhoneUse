package com.phoneuse.agent.intent

import com.phoneuse.agent.skills.KinNames
import com.phoneuse.i18n.tr

/**
 * GOLOS K100: a request the rules did not read, with no model to take it: instead of a dead end, one short question with the
 * nearest thing that can be done and how to say it («Не понял, на какое время будильник. Скажите, например: «поставь
 * будильник на семь утра».»). Only words are said: nothing is done, and nothing waits for a «да». A story, a refusal and words
 * said to somebody else get no question.
 */
internal object NotHeard {
    private const val B = "(?<![а-я])"
    private fun re(p: String) = Regex(B + "(?:" + p + ")")

    private val ALARM = re("будил|разбуд|буди")
    private val TIMER = re("таймер|таймир|засек|засеч")
    private val REMIND = re("напомн")
    private val WRITE = re("напиш|отправ|сообщени|смс|ответь|скинь")
    private val CALL = re("позвон|звони|набер|набра|перезвон|дозвон")
    private val VOLUME = re("громк|громч|тише|потише|звук")
    private val LIGHT = re("фонар|посвет")
    private val MUSIC = re("музык|песн|радио")
    private val READ = re("прочит|прочти|читай|уведомлен")
    private val SCREEN = re("экран")
    private val FIND = re("найди|поищи|найти|загугл")
    private val OPEN = re("откр|запуст|зайди|включи|приложени")

    /** The question for [message], or null: the caller's own reason is said. [on]: the quick commands are on. */
    fun hint(message: String, on: Boolean): String? {
        if (!on || Spoken.toOther(message)) return null
        val t = Spoken.core(message).lowercase().replace('ё', 'е')
        val w = t.split(Regex("[^а-яa-z0-9-]+")).filter { it.isNotEmpty() }
        if (w.isEmpty() || w.size > MAX_WORDS || Spoken.told(w) || w.any { it == "не" || it == "нет" || it == "если" }) return null
        fun has(re: Regex) = re.containsMatchIn(t)
        val who = w.firstOrNull { KinNames.known(it) }
        return when {
            has(REMIND) -> tr("I did not catch what to remind you of and when. Say, for example: «remind me at six in the evening to take a pill».", "무엇을 언제 알려 드릴지 못 알아들었어요. 예를 들어 «저녁 6시에 약 먹으라고 알려 줘»라고 말해 주세요.")
            has(ALARM) -> tr("I did not catch the time of the alarm. Say, for example: «set an alarm for seven in the morning».", "알람 시간을 못 알아들었어요. 예를 들어 «아침 7시 알람 맞춰 줘»라고 말해 주세요.")
            has(TIMER) -> tr("I did not catch the length of the timer. Say, for example: «a timer for ten minutes».", "타이머 길이를 못 알아들었어요. 예를 들어 «10분 타이머»라고 말해 주세요.")
            // «напиши письмо начальнику про отпуск» is a task for a model, and that is said.
            has(WRITE) -> if (who == null && w.size > MAX_BARE) null else tr("I did not catch whom to write to and what. Say, for example: «write to mom that I am home».", "누구에게 무엇을 쓸지 못 알아들었어요. 예를 들어 «엄마에게 집에 왔다고 써 줘»라고 말해 주세요.")
            has(CALL) -> if (who != null) {
                tr("I did not catch it all. To call, say shortly, for example: «call $who».", "다 알아듣지 못했어요. 전화하려면 짧게 말해 주세요. 예: «$who 전화해».")
            } else {
                tr("I did not catch whom to call. Say it shortly, for example: «call mom».", "누구에게 전화할지 못 알아들었어요. 짧게 말해 주세요. 예: «엄마에게 전화해».")
            }
            has(VOLUME) -> tr("I did not catch what to do with the sound. Say «louder», «quieter» or «volume fifty».", "소리를 어떻게 할지 못 알아들었어요. «크게», «작게», «음량 50»이라고 말해 주세요.")
            has(LIGHT) -> tr("Should I turn the flashlight on or off? Say «turn on the flashlight» or «turn off the flashlight».", "손전등을 켤까요, 끌까요? «손전등 켜» 또는 «손전등 꺼»라고 말해 주세요.")
            has(MUSIC) -> tr("I did not catch what to play. Say, for example: «find songs on youtube».", "무엇을 틀지 못 알아들었어요. 예를 들어 «유튜브에서 노래 찾아 줘»라고 말해 주세요.")
            has(READ) -> tr("I did not catch what to read. Say «read my messages», «read my notifications» or «what is on the screen».", "무엇을 읽을지 못 알아들었어요. «메시지 읽어 줘», «알림 읽어 줘», «화면에 뭐가 있어»라고 말해 주세요.")
            has(SCREEN) -> tr("I did not catch it. Say «what is on the screen» or «read everything».", "못 알아들었어요. «화면에 뭐가 있어» 또는 «전부 읽어 줘»라고 말해 주세요.")
            has(FIND) -> tr("I did not catch what to find and where. Say, for example: «find a bread recipe on the internet».", "무엇을 어디서 찾을지 못 알아들었어요. 예를 들어 «인터넷에서 빵 만드는 법 찾아 줘»라고 말해 주세요.")
            has(OPEN) -> tr("I did not catch what to open. Say the name shortly, for example: «open WhatsApp».", "무엇을 열지 못 알아들었어요. 이름을 짧게 말해 주세요. 예: «왓츠앱 열어 줘».")
            else -> null
        }
    }

    /** A longer request is a task for a model; its own reason is said then. */
    private const val MAX_WORDS = 12
    private const val MAX_BARE = 3
}
