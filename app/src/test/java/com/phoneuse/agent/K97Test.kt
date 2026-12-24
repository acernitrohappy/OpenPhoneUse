package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.intent.FuzzyIntent
import com.phoneuse.agent.intent.HalfPhrase
import com.phoneuse.agent.intent.Utterance
import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.SkillPhrases
import com.phoneuse.digest.JournalQuick
import com.phoneuse.eyesfree.EyesFreeCommand
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K97 «Не переворачивать смысл сказанного»: «X, а не Y» is X; a message's text is whole; the person is the one
 * named; words said to somebody else, or with a «не», do nothing; and the classes of live speech that were not read.
 */
class K97Test {
    @Before fun setUp() {
        Lang.choose(AppLanguage.RUSSIAN)
        reset()
    }

    @After fun tearDown() {
        reset()
        Lang.choose(null)
    }

    private fun reset() {
        PathDemo.clear()
        FuzzyAsk.clear()
        HalfPhrase.clear()
        LastAnswer.clear()
        MediaMemory.paused(false)
    }

    /** What the phone would do with [said], in the runner's own order; «?…»: asked first; «-»: nothing. */
    private fun act(said: String): String {
        val r = Utterance.resolve(said)
        return (if (r.ask) "?" else "") + rules(r.phrase)
    }

    private fun rules(p: String): String {
        JournalQuick.parse(p)?.let { return "JRN:${it.kind}" }
        EyesFreeCommand.parse(p)?.let { return it.toString().substringBefore('@') }
        val q = QuickIntent.parse(p)
        if (q != null && q !is QuickIntent.OpenApp) return word(q)
        SkillPhrases.parse(p)?.let {
            return when (it) {
                is SkillPhrases.Ask.AppSearch -> (if (it.play) "PLAY:" else "FIND:") + it.words.joinToString(" ")
                is SkillPhrases.Ask.Reply -> "REPLY:${it.who}|${it.text}"
                else -> it.toString()
            }
        }
        if (q != null) return word(q)
        val g = FuzzyIntent.understand(p) ?: return "-"
        return if (g.question != null) "?${g.phrase}" else rules(g.phrase)
    }

    private fun word(q: QuickIntent): String = when (q) {
        is QuickIntent.Volume -> "VOL:" + (q.percent ?: q.ringer ?: if (q.delta!! > 0) "+" else "-")
        is QuickIntent.Alarm -> "ALARM:" + time(q)
        is QuickIntent.Timer -> "TIMER:${q.seconds}"
        is QuickIntent.Call -> "CALL:${q.who}"
        is QuickIntent.OpenApp -> "APP:${q.name}"
        is QuickIntent.Message -> "MSG:${q.who}|${q.text}" + (q.app?.let { "|$it" } ?: "")
        is QuickIntent.ReplyLast -> "LAST:${q.text}"
        is QuickIntent.Remind -> "REMIND:${time(q.at)}|${q.text}"
        is QuickIntent.Maybe -> "?${q.phrase}"
        is QuickIntent.SettingsPage -> "PAGE:${q.page}"
        is QuickIntent.ReadMessages -> "READ:${q.app}"
        is QuickIntent.Media -> "MEDIA:${q.action}"
        is QuickIntent.Flashlight -> if (q.on) "TORCH:on" else "TORCH:off"
        is QuickIntent.PhoneStatus -> q.fact.name
        else -> q.toString()
    }

    private fun time(a: QuickIntent.Alarm) = a.inSeconds?.let { "+$it" } ?: "%d:%02d".format(a.hour, a.minute)

    private fun all(vararg table: Pair<String, String>) {
        val wrong = table.mapNotNull { (said, want) -> act(said).takeIf { it != want }?.let { "«$said»: $it, want $want" } }
        assertTrue(wrong.joinToString("\n", "\n"), wrong.isEmpty())
    }

    // ---- 1. «X, а не Y» ------------------------------------------------------------------------------------------------

    @Test fun whatIsSetAgainstTheOtherIsAlwaysTheOneMeant() = all(
        "громкость на двадцать, а не на сто" to "VOL:20",
        "громкость на двадцать а не на сто процентов" to "VOL:20",
        "громкость не на сто, а на двадцать" to "VOL:20",
        "сделай громкость не сто а двадцать" to "VOL:20",
        "будильник на семь, а не на восемь" to "ALARM:7:00",
        "поставь будильник не на восемь, а на семь" to "ALARM:7:00",
        "не ставь будильник на восемь, а поставь на семь" to "ALARM:7:00",
        "разбуди меня в семь а не в восемь вечера" to "ALARM:19:00",
        "таймер на десять, а не на двадцать минут" to "TIMER:600",
        "таймер не на двадцать а на десять минут" to "TIMER:600",
        "позвони маме, а не папе" to "CALL:маме",
        "позвони не папе, а маме" to "CALL:маме",
        "не папе, а маме позвони" to "CALL:маме",
        "не звони папе, а позвони маме" to "CALL:маме",
        "позвони маме, не папе" to "CALL:маме",
        "позвони маме вместо папы" to "CALL:маме",
        "позвони Ивану Петрову, а не Ивану Сидорову" to "CALL:ивану петрову",
        "открой телеграм, а не ватсап" to "APP:телеграм",
        "открой не ватсап, а телеграм" to "APP:телеграм",
        "включи фонарик, а не музыку" to "TORCH:on",
        "выключи, а не включи фонарик" to "TORCH:off",
        "не включи, а выключи фонарик" to "TORCH:off",
        "листай вниз, а не вверх" to "Scroll(down=true)",
        "сделай тише а не громче" to "VOL:-",
        "прочитай сообщения в телеграме, а не в ватсапе" to "READ:telegram",
        "напиши маме, а не папе, что я еду" to "MSG:маме|Я еду",
        "напиши не папе, а маме, что я еду" to "MSG:маме|Я еду",
        "ответь маме, а не папе, что я еду" to "REPLY:маме|Я еду",
        "напомни в семь, а не в восемь, выпить таблетку" to "REMIND:7:00|выпить таблетку",
        "найди в ютубе кошек, а не собак" to "FIND:ютубе кошек",
    )

    @Test fun theTextOfAMessageKeepsItsOwnContrast() = all(
        "напиши маме приходи в семь, а не в восемь" to "MSG:маме|Приходи в семь, а не в восемь",
        "напиши маме что надо не хлеб, а батон" to "MSG:маме|Надо не хлеб, а батон",
        "запиши в избранное купить хлеб, а не батон" to "SendSelf(text=купить хлеб, а не батон, app=telegram)",
        "загугли почему земля круглая а не плоская" to "WebSearch(query=почему земля круглая а не плоская)",
    )

    @Test fun aContrastInAStoryIsNoRequest() = all(
        "почему ты позвонил маме а не папе" to "-", "я звонил маме а не папе" to "-", "он просил позвонить маме а не папе" to "-",
        "позвони маме нет не папе" to "-", "позвони маме нет времени" to "-", "позвони лене нет сил" to "-", "позвони маме нет связи" to "-",
    )

    @Test fun aWordTakenBackTwice() = all(
        "позвони маме нет папе нет маме" to "CALL:маме",
        "позвони нет не Ире позвони Свете" to "CALL:свете",
        "позвони маме лучше не звони" to "-",
    )

    // ---- 5. the text, word for word ----------------------------------------------------------------------------------------

    @Test fun noWordOfTheTextIsLost() = all(
        "напиши Маше не пиши мне в телеграм" to "MSG:Маше|Не пиши мне в телеграм",
        "напиши маме я не сижу в телеграме" to "MSG:маме|Я не сижу в телеграме",
        "напиши маме телеграм не работает" to "MSG:маме|Телеграм не работает",
        "напиши маме ватсап не работает звони" to "MSG:маме|Ватсап не работает звони",
        "напиши маме текст готов" to "MSG:маме|Текст готов",
        "напиши маме сообщение получила" to "MSG:маме|Сообщение получила",
        "напиши маме смс не приходит" to "MSG:маме|Смс не приходит",
        "напиши маме что телеграм не работает" to "MSG:маме|Телеграм не работает",
        "напиши маме: текст готов" to "MSG:маме|Текст готов",
        "отправь маме жду в телеграме" to "MSG:маме|Жду в телеграме",
        "напиши маме мне мне плохо" to "MSG:маме|Мне мне плохо",
    )

    @Test fun theServiceWordsBesideTheVerbAndBeforeWhatAreNotTheText() = all(
        "напиши маме в телеграме что я еду" to "MSG:маме|Я еду|telegram",
        "напиши маме в телеграм: я еду" to "MSG:маме|Я еду|telegram",
        "напиши маме сообщение что я еду" to "MSG:маме|Я еду",
        "напиши в ватсап маме телеграм не работает" to "MSG:маме|Телеграм не работает|whatsapp",
        "отправь Лене в ватсапе буду через час" to "MSG:Лене|Буду через час|whatsapp",
        "отправь Маше привет в телеграм" to "MSG:Маше|Привет|telegram",
        "отправь смс папе забери меня" to "MSG:папе|Забери меня|sms",
        "отправь Максу сообщение го гулять" to "MSG:Максу|Го гулять",
    )

    @Test fun hesitationsBeforeTheTextAreNotSent() = all(
        "ну ответь ему это что ну что я согласен" to "LAST:Я согласен",
        "напомни мне это как его в пять часов вечера полить цветы" to "REMIND:17:00|полить цветы",
        "напомни через через десять минут ну чайник" to "REMIND:+600|чайник",
        "напомни через час это сделать" to "REMIND:+3600|это сделать",
        "напиши ну Тане что я приеду завтра" to "MSG:Тане|Я приеду завтра",
        "ответь ей ну что ты как" to "LAST:Ну что ты как",
        "включи ну на ютубе этот фильм ирония судьбы" to "PLAY:ютубе фильм ирония судьбы",
        "найди в ютубе ну погоди" to "FIND:ютубе ну погоди",
    )

    // ---- 6, 11. to whom ----------------------------------------------------------------------------------------------------

    @Test fun theSurnameBelongsToThePerson() = all(
        "напиши Ивану Петрову я на месте" to "MSG:Ивану Петрову|Я на месте",
        "напиши ивану петрову что я на месте" to "MSG:ивану петрову|Я на месте",
        "напиши саше петровой привет" to "MSG:саше петровой|Привет",
        "напиши саше достоевскому привет" to "MSG:саше достоевскому|Привет",
        "ответь ивану петрову я на месте" to "REPLY:ивану петрову|Я на месте",
        // Not sure whether it is a surname: asked.
        "напиши анне карениной привет" to "?напиши анне карениной: привет",
        "напиши ивану машину купил" to "MSG:ивану|Машину купил",
        "напиши маме новой соседке плохо" to "MSG:маме|Новой соседке плохо",
        "напиши ивану завтра приеду" to "MSG:ивану|Завтра приеду",
    )

    @Test fun anotherPersonNamedAtOnceIsAskedAgain() {
        for (p in listOf(
            "напиши маме, ой, папе привет", "напиши маме ой папе привет", "напиши маме а нет папе я еду", "напиши маме стоп папе я еду", "напиши маме тьфу папе я еду",
            "напиши маме извини папе я еду", "напиши маме папе я еду", "напиши маме, папе что я еду", "ответь маме, ой, папе, что я еду", "ответь маме ой папе привет",
            "напиши в ватсап маме нет в телеграм привет",
        )) assertEquals(p, "SayAgain", act(p))
        all("напиши маме папа заболел" to "MSG:маме|Папа заболел", "напиши маме нет хлеба" to "MSG:маме|Нет хлеба", "напиши маме ой как хорошо" to "MSG:маме|Ой как хорошо")
    }

    // ---- 7. said to somebody else, or not to be done -----------------------------------------------------------------------

    @Test fun wordsToAnotherPersonDoNothing() {
        for (p in listOf(
            "Лена, ну ответь на звонок", "Лена ответь на звонок", "лен ответь на звонок", "Мам, положи трубку", "мам положи трубку", "Жена, убери уведомления", "сынок возьми телефон",
            "ну Маша возьми трубку", "Марья Ивановна, положите трубку", "Серёжа, выключи звук", "доченька, позвони бабушке", "пап открой ютуб", "девушка позвони маме",
            "Не бери трубку", "не отвечай на звонок", "не бери трубку это мошенники", "ребята сделайте потише", "Лена позвони", "Вань, включи фонарик",
            "коллега мне удали уведомления", "тут надпись позвони в полицию", "реклама позвони по номеру 88005553535", "написано позвони 112", "диктор позвони в полицию",
            "сестра такая напиши папе что ты врёшь", "в книжке написано ответь ему да", "начальник напиши маме что я уволен", "положи трубку я с тобой не разговариваю",
        )) assertEquals(p, "-", act(p))
        for (p in listOf("Лена, ну ответь на звонок", "Лена, ответь на звонок", "Мам, возьми трубку", "не бери трубку", "мама сказала, возьми трубку")) assertFalse(p, QuickParser.asksToAnswer(p))
        for (p in listOf("ответь на звонок", "Люцирион, возьми трубку", "возьми трубку, пожалуйста")) assertTrue(p, QuickParser.asksToAnswer(p))
    }

    @Test fun theAssistantIsStillAddressed() = all(
        "Люцирион, ответь на звонок" to "PhoneCall(answer=true)", "ну положи трубку" to "PhoneCall(answer=false)", "милая скажи который сейчас час" to "Time",
        "маме позвони" to "CALL:маме", "темно включи фонарик" to "TORCH:on", "срочно позвони в полицию" to "CALL:112", "сильное кровотечение вызови скорую" to "CALL:112", "плохо мне позвони в скорую" to "CALL:112",
        "свет включи на телефоне" to "TORCH:on",
        // Tender words may be for the phone: a harmless request is asked about.
        "доченька открой ватсап" to "?APP:ватсап", "сынок поставь чашку на стол" to "-",
    )

    // ---- the classes of live speech ------------------------------------------------------------------------------------------

    @Test fun wordsPutInsideARequest() = all(
        "открой ну этот телеграм что ли" to "APP:телеграм", "выключи это ну фонарик этот" to "TORCH:off", "включи мне там сейчас фонарик" to "TORCH:on",
        "таймер мне ну на эти на десять минут" to "TIMER:600", "прочитай что мне там написали" to "READ:all", "что у меня сейчас на экране написано" to "Describe",
        "найди мне в этом в интернете ну расписание электричек" to "WebSearch(query=расписание электричек)", "поставь эту ну паузу" to "MEDIA:pause",
        "следующую давай ну песню эту следующую" to "MEDIA:next", "так а где это где я сейчас" to "Where", "домой ну на главный этот экран" to "Home",
        "прочитай вслух всё что на экране" to "ReadAll", "как мне это доехать до ну до поликлиники" to "Nearby(what=поликлиника, said=поликлиника)",
    )

    @Test fun anExplanationAfterTheRequest() = all(
        "сделай потише я по телефону говорю" to "VOL:-", "открой галерею хочу фотографии посмотреть" to "APP:галерею", "открой галерею фотографии посмотреть" to "APP:галерею",
        "потише сделай орёт на весь дом" to "VOL:-", "включи фонарик ключи найти надо" to "?включи фонарик",
        // The rest changes the request, or is another person's: nothing.
        "поставь будильник на семь хочу на восемь" to "-", "открой окно хочу подышать" to "-", "сделай потише сказала она" to "-",
    )

    @Test fun theOtherWayRoundAndTheInfinitive() = all(
        "вайфай включать" to "PAGE:WIFI", "вайфай мне включи" to "PAGE:WIFI", "мне бы фонарик включить" to "TORCH:on", "сделать громко" to "VOL:+", "число нынче какое" to "Date",
        "какое нынче число" to "Date", "а день недели сегодня какой" to "Date", "время-то сколько уже" to "Time", "идти назад" to "Back", "вернись на предыдущую страницу" to "Back",
        "читать мне сообщения" to "READ:all", "я хотеть звонить мама" to "CALL:мама", "убавь музыку" to "VOL:-", "музыку потише" to "VOL:-", "поставь вибрацию" to "VOL:vibrate",
        "подключён ли вайфай" to "PhoneState(network=true)", "переключи трек назад" to "MEDIA:previous",
    )

    @Test fun aQuestionARefusalAndATenseAreNotTheRequest() = all(
        "стоит ли включать вайфай" to "-", "можно ли включать вайфай" to "-", "зачем включать фонарик" to "-", "не надо включать фонарик" to "-", "он будет включать фонарик" to "-",
        "я люблю включать музыку" to "-", "внук умеет включать фонарик" to "-", "вредно громко включать музыку" to "-", "страшно звонить маме" to "-",
        "включать фонарик или нет" to "-", "хватит звонить маме" to "-", "какое число ты назвал" to "-", "скажи маме спасибо" to "-",
    )

    @Test fun aNameWithAPatronymicInAnyCase() {
        assertTrue("николай сергеевич" in QuickParser.nameForms("николая сергеевича"))
        assertTrue("игорь петрович" in QuickParser.nameForms("игоря петровича"))
        assertTrue("саша петрова" in QuickParser.nameForms("саше петровой"))
        assertTrue("саша достоевский" in QuickParser.nameForms("саше достоевскому"))
        assertEquals("мама", QuickParser.nameForms("мама").first())
        assertFalse("мам" in QuickParser.nameForms("мама"))
    }

    @Test fun sayToAPersonIsWriting() = all(
        "скажи Андрею, что я опаздываю минут на десять" to "MSG:Андрею|Я опаздываю минут на десять",
        "кинь Максу сообщение го гулять" to "MSG:Максу|Го гулять",
        "открой ватсап и напиши Кате с днём рождения" to "MSG:Кате|С днём рождения|whatsapp",
        "открой телеграм и напиши Кате что я еду" to "MSG:Кате|Я еду|telegram",
        "скажи сколько времени" to "Time", "скажи мне что на экране" to "Describe",
    )

    @Test fun aSongByItsWordsIsPlayedFromYouTube() = all(
        "включи песни Аллы Пугачёвой" to "PLAY:ютуб песни Аллы Пугачёвой", "поставь песню про зайцев" to "PLAY:ютуб песню про зайцев", "включи фильм ирония судьбы" to "PLAY:ютуб фильм ирония судьбы",
        "хочу это послушать ну Высоцкого" to "?найди в ютубе высоцкого и включи",
        "найди видео про ремонт крана" to "FIND:ютуб про ремонт крана",
        "включи следующую песню" to "MEDIA:next", "включи песню дальше" to "MEDIA:play", "не включай песни Пугачёвой" to "-", "мама включила песни Пугачёвой" to "-",
    )
}
