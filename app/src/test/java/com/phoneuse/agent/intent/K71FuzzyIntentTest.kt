package com.phoneuse.agent.intent

import com.phoneuse.agent.AppInfo
import com.phoneuse.agent.QuickApps
import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.intent.FuzzyIntent.Kind
import com.phoneuse.agent.intent.FuzzyIntent.Level
import com.phoneuse.agent.skills.SkillPhrases
import com.phoneuse.eyesfree.EyesFreeCommand
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.risk.BankAppPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K71: live speech with recognition slips, polite words and number words, understood without the model. Each
 * phrase has what must happen: the exact rules catch it (nothing changes), the fuzzy layer does it at once ([Level.HIGH]),
 * asks first ([Level.MEDIUM]), or it goes to the model.
 */
class K71FuzzyIntentTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        FuzzyAsk.clear()
    }

    @After fun restore() {
        Lang.choose(null)
        FuzzyAsk.clear()
        FuzzyAsk.clock = { System.currentTimeMillis() }
    }

    /** A phone's usual apps, as the launcher names them. */
    private val apps = listOf(
        AppInfo("com.google.android.youtube", "YouTube"), AppInfo("com.instagram.android", "Instagram"),
        AppInfo("com.whatsapp", "WhatsApp"), AppInfo("org.telegram.messenger", "Telegram"), AppInfo("com.zhiliaoapp.musically", "TikTok"),
        AppInfo("com.facebook.katana", "Facebook"), AppInfo("com.google.android.apps.maps", "Карты"), AppInfo("com.android.camera", "Камера"),
        AppInfo("com.android.calculator2", "Калькулятор"), AppInfo("com.vkontakte.android", "VK"), AppInfo("com.android.settings", "Настройки"),
        AppInfo("ru.sberbankmobile", "СберБанк"), AppInfo("com.android.chrome", "Chrome"), AppInfo("com.google.android.gm", "Gmail"),
        AppInfo("com.android.gallery3d", "Галерея"),
    )

    /** The app [name] opens as the quick path finds it; a bank app is never one (K26: the model's and its policy's). */
    private fun opens(name: String, settings: Boolean = false): Boolean {
        val one = (QuickApps.resolve(QuickIntent.OpenApp(name, settings), apps) as? QuickApps.Found.One)?.app ?: return false
        return !BankAppPolicy.isBlocked(one.packageName, one.label)
    }

    /** Whether the exact rules (K43–K70) do [p] without the model, the app resolved among [apps] as the quick path does. */
    private fun exact(p: String): Boolean {
        if (EyesFreeCommand.parse(p) != null || com.phoneuse.agent.skills.ReactPhrases.parse(p) != null) return true
        when (val ask = SkillPhrases.parse(p)) {
            null -> Unit
            is SkillPhrases.Ask.AppSearch -> return (1..2).any { n ->
                val (app, _) = SkillPhrases.split(ask.words, n) ?: return@any false
                opens(SkillPhrases.spokenApp(app))
            }
            else -> return true
        }
        val i = QuickIntent.parse(p) ?: return QuickIntent.compound(p)?.app?.let { it.settings || opens(it.name) } == true
        return if (i is QuickIntent.OpenApp && !i.settings) opens(i.name) else true
    }

    /** Whether the fuzzy layer's guess is done by the exact rules in turn (the canonical words resolve as well). */
    private fun doneByGuess(g: FuzzyIntent.Guess): Boolean = g.question != null || exact(g.phrase)

    private sealed interface Want

    private data object Exact : Want

    private data object Model : Want

    /** The exact rules catch it (K54's compound path) and the fuzzy layer never reads it as one request. */
    private data object Rules : Want

    private data class Fuzzy(val kind: Kind, val level: Level = Level.HIGH, val phrase: String? = null) : Want

    /** The live phrases (≥ 60) and what each must give. */
    private val cases: List<Pair<String, Want>> = listOf(
        // ---- search in an app: slips, word order, «на» for «в», polite words -------------------------------------------
        "эй голос, найди пожалуйста в ю тубе кофе" to Fuzzy(Kind.APP_SEARCH, phrase = "найди в ютуб кофе"),
        "найди в ю тубе рецепт борща" to Fuzzy(Kind.APP_SEARCH, phrase = "найди в ютуб рецепт борща"),
        "найди кофе в ютубе" to Fuzzy(Kind.APP_SEARCH, phrase = "найди в ютуб кофе"),
        "в ютюбе найди котиков" to Fuzzy(Kind.APP_SEARCH, phrase = "найди в ютуб котиков"),
        "поищи на ютубе мультики" to Fuzzy(Kind.APP_SEARCH, phrase = "найди в ютуб мультики"),
        "найди на ютубе как варить кофе" to Fuzzy(Kind.APP_SEARCH, phrase = "найди в ютуб как варить кофе"),
        "ютуб найди кофе" to Fuzzy(Kind.APP_SEARCH),
        "найди в инстограме платье" to Fuzzy(Kind.APP_SEARCH, phrase = "найди в инстаграм платье"),
        "поищи в инсте рецепты" to Fuzzy(Kind.APP_SEARCH, phrase = "найди в инстаграм рецепты"),
        "слушай, найди мне в фейсбуке новости" to Fuzzy(Kind.APP_SEARCH, phrase = "найди в facebook новости"),
        "будь добр поищи в ютубчике сериалы" to Fuzzy(Kind.APP_SEARCH),
        "включи котиков на ютубе" to Fuzzy(Kind.APP_PLAY, phrase = "найди в ютуб котиков и включи"),
        "поставь музыку для сна на ю тубе" to Fuzzy(Kind.APP_PLAY),
        "найди на ютубе лофи и включи" to Fuzzy(Kind.APP_PLAY),
        "найди в интернете погоду в москве" to Fuzzy(Kind.WEB_SEARCH, phrase = "загугли погоду в москве"),
        // K70's reactions, the app's own replies and statements are never commands.
        "поставь 🔥 на три истории в инстаграме" to Exact,
        "включил первое видео по запросу котиков в ютубе" to Model,
        "выключи будильник" to Exact, // K100: called off through the clock app
        "буду в 5" to Model,
        "ок, буду в 7" to Model,
        "гугли рецепт блинов" to Fuzzy(Kind.WEB_SEARCH, phrase = "загугли рецепт блинов"),
        "найди кофе на двоих в ютубе" to Fuzzy(Kind.APP_SEARCH, phrase = "найди в ютуб кофе на двоих"),
        // the exact rules keep theirs
        "найди в ютубе кофе" to Exact,
        "найди в ютубе маме песню" to Exact,
        "найди в ютубе кофе и включи" to Exact,
        "загугли рецепт блинов" to Exact,
        "найди ближайшую аптеку" to Exact,
        "найди в тиктоке танцы" to Exact,
        "найди в тик токе танцы" to Exact,
        // ---- open an app ----------------------------------------------------------------------------------------------
        "открой инстограм" to Fuzzy(Kind.OPEN_APP, phrase = "открой инстаграм"),
        "открой воцап" to Fuzzy(Kind.OPEN_APP, phrase = "открой ватсап"),
        "запусти ю туб" to Fuzzy(Kind.OPEN_APP, phrase = "открой ютуб"),
        "открой тик ток" to Fuzzy(Kind.OPEN_APP, phrase = "открой тикток"),
        "открой фейсбук" to Fuzzy(Kind.OPEN_APP, phrase = "открой facebook"),
        "открой тг" to Fuzzy(Kind.OPEN_APP, phrase = "открой телеграм"),
        "открой ватс ап" to Fuzzy(Kind.OPEN_APP, phrase = "открой ватсап"),
        "открой мне ютубчик" to Fuzzy(Kind.OPEN_APP, phrase = "открой ютуб"),
        "слушай, а открой камеру" to Exact,
        "открой в контакте" to Fuzzy(Kind.OPEN_APP, phrase = "открой вконтакте"),
        "открой инстаргам" to Fuzzy(Kind.OPEN_APP, Level.MEDIUM, phrase = "открой инстаграм"),
        "найди в инстаргаме платье" to Fuzzy(Kind.APP_SEARCH, Level.MEDIUM, phrase = "найди в инстаграм платье"),
        "ютуб открой" to Exact,
        "включи ютуб" to Fuzzy(Kind.OPEN_APP, Level.MEDIUM, phrase = "открой ютуб"),
        "открой ютуб" to Exact,
        "открой вотсап" to Exact,
        "открой инсту" to Exact,
        "открой телегу" to Exact,
        "эй голос открой ютуб" to Exact,
        "окей голос, открой калькулятор пожалуйста" to Exact,
        "будь добра открой галерею" to Exact,
        // ---- settings pages -----------------------------------------------------------------------------------------
        "зайди в настройки вай фая" to Fuzzy(Kind.SETTINGS_PAGE, phrase = "открой настройки вайфай"),
        "открой блю туз" to Fuzzy(Kind.SETTINGS_PAGE, phrase = "открой настройки блютуз"),
        "покажи уведомления" to Fuzzy(Kind.SETTINGS_PAGE, phrase = "открой настройки уведомления"),
        // K93: the Settings page is opened and said so; nothing is switched.
        "включи вайфай" to Exact,
        "включи вай фай" to Exact,
        "открой вай фай" to Exact,
        "открой настройки блютуса" to Exact,
        // ---- timer, alarm, torch, volume, time, date ---------------------------------------------------------------------
        "поставь будильнек на 7 утра" to Fuzzy(Kind.ALARM, phrase = "будильник на 7 утра"),
        "поставь таймер на десять минут" to Exact,
        "засеки десять минуточек" to Exact,
        "будильник на семь тридцать" to Exact,
        "разбуди меня в семь утра" to Exact,
        "зажги свет" to Fuzzy(Kind.FLASHLIGHT_ON, Level.MEDIUM),
        "включи фонарь пожалуйста" to Exact,
        "сделай погромче пожалуйста" to Exact,
        "сколько щас времени" to Fuzzy(Kind.TIME, phrase = "который час"),
        "какое щас число" to Fuzzy(Kind.DATE, phrase = "какое сегодня число"),
        "скажи время" to Exact,
        // ---- the screen (K65) --------------------------------------------------------------------------------------------
        "что щас на экране" to Fuzzy(Kind.SCREEN, phrase = "что на экране"),
        "покажи что на экране" to Fuzzy(Kind.SCREEN, phrase = "что на экране"),
        "что у меня на экране" to Exact,
        // ---- messages ---------------------------------------------------------------------------------------------------
        "зачитай последние сообщения из воцапа" to Fuzzy(Kind.READ_MESSAGES, phrase = "прочитай сообщения в ватсапе"),
        "прочитай новые сообщения в вотсапе" to Exact,
        // ---- calls: only the existing call path and its card ---------------------------------------------------------
        "маме позвони" to Fuzzy(Kind.CALL, phrase = "позвони маме"),
        "по звони маме" to Fuzzy(Kind.CALL, phrase = "позвони маме"),
        "позвони" to Fuzzy(Kind.CALL_WHO),
        "набери" to Fuzzy(Kind.CALL_WHO),
        "позвони мамочке пожалуйста" to Exact,
        "позвонить маме" to Exact,
        "позвони в такси" to Model,
        "позвони маме по ватсапу" to Model,
        // ---- never guessed: sends, payments, deletions, banks, negations, two requests -----------------------------------
        // K93: the exact rule (a contact, the send card); the fuzzy layer still never guesses a send.
        "напиши маме привет" to Exact,
        "отправь маме фото" to Model,
        "переведи маме 500 рублей" to Model,
        "оплати мобильную связь" to Model,
        "удали фото" to Model,
        "купи билет в кино" to Model,
        "поставь лайк" to Model,
        "найди в сбере перевод" to Model,
        "открой сбербанк" to Model,
        "не открывай ютуб" to Model,
        "открой ютуб, найди кофе" to Rules,
        "открой ютуб и найди кофе" to Rules,
        "в настройках найди блютуз" to Rules,
        "открой инстограм и найди платье" to Model,
        "найди кофе и позвони маме" to Model,
        "как дела" to Model,
        "расскажи анекдот" to Model,
        "что такое черная дыра" to Model,
    )

    @Test fun everyLivePhraseGetsWhatItMust() {
        assertTrue("${cases.size} phrases", cases.size >= 60)
        val wrong = ArrayList<String>()
        for ((p, want) in cases) {
            val caught = exact(p)
            val g = FuzzyIntent.understand(p)
            when (want) {
                Exact -> {
                    if (!caught) wrong += "«$p»: the exact rules no longer catch it"
                    // Strictly added: the fuzzy layer never re-reads a phrase the exact rules read.
                    if (g != null) wrong += "«$p»: the exact rules' phrase guessed again as ${g.kind}"
                }
                Rules -> {
                    if (!caught) wrong += "«$p»: the exact rules no longer catch it"
                    if (g != null) wrong += "«$p»: two requests read as one: ${g.kind} «${g.phrase}»"
                }
                Model -> {
                    if (caught) wrong += "«$p»: caught by the exact rules, expected the model"
                    if (g != null) wrong += "«$p»: guessed ${g.kind} ${g.level} «${g.phrase}», expected the model"
                }
                is Fuzzy -> {
                    if (caught) wrong += "«$p»: already caught by the exact rules (move it to Exact)"
                    when {
                        g == null -> wrong += "«$p»: not guessed, expected ${want.kind} ${want.level}"
                        g.kind != want.kind || g.level != want.level -> wrong += "«$p»: ${g.kind} ${g.level} (%.2f), expected ${want.kind} ${want.level}".format(g.score)
                        want.phrase != null && g.phrase != want.phrase -> wrong += "«$p»: «${g.phrase}», expected «${want.phrase}»"
                        !doneByGuess(g) -> wrong += "«$p»: the guess «${g.phrase}» is not done by the exact rules"
                    }
                }
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** The count for the self-check's S3: how many live phrases the code does without the model, before K71 and after. */
    @Test fun moreLivePhrasesAreCaughtWithoutTheModel() {
        val live = cases.filter { it.second != Model }.map { it.first }
        val before = live.count(::exact)
        val after = live.count { exact(it) || FuzzyIntent.understand(it)?.let(::doneByGuess) == true }
        println("K71 live phrases without the model: before $before of ${live.size}, after $after of ${live.size}")
        assertEquals(live.size, after)
        assertTrue(after > before)
    }

    @Test fun aSearchForAMotherIsNotACall() {
        for (p in listOf("найди в ютубе маме песню", "найди на ютубе песню для мамы", "поищи в ютубе маме подарок")) {
            val g = FuzzyIntent.understand(p)
            assertTrue("$p → $g", g == null || g.kind == Kind.APP_SEARCH)
            assertTrue(p, QuickIntent.parse(p) !is QuickIntent.Call)
        }
    }

    @Test fun aCallWithNoNameIsAQuestionAndNothingElse() {
        val g = FuzzyIntent.understand("позвони пожалуйста")!!
        assertEquals(Kind.CALL_WHO, g.kind)
        assertEquals("", g.phrase)
        assertTrue(g.question!!, g.question!!.startsWith("Кому позвонить"))
        // A call is never asked about with «да / нет»: nothing is kept for the next message.
        FuzzyAsk.ask(g)
        assertNull(FuzzyAsk.answer("да"))
    }

    @Test fun aSendIsOnlyEverTheExactPathsAndTheirCards() {
        for (p in listOf("напиши маме что я еду", "напиши в ватсап маше привет", "отправь себе в телеграм тест", "ответь маше что буду", "скинь фото маме", "сообщи маме что опоздаю")) {
            assertNull(p, FuzzyIntent.understand(p))
        }
        // The exact rules still take their own (K45's note to oneself, K67's reply) with their cards.
        assertTrue(QuickIntent.parse("отправь себе в телеграм тест") is QuickIntent.SendSelf)
        assertTrue(SkillPhrases.parse("ответь маше что буду") is SkillPhrases.Ask.Reply)
    }

    @Test fun aCallGuessIsNeverAskedOnlyGivenToTheCallPath() {
        // «позвонь маме» (a slip in the verb) is not sure enough for the card's path: the model, never a «да / нет» call.
        val g = FuzzyIntent.understand("звякни-ка маме")
        assertTrue("$g", g == null || (g.kind == Kind.CALL && g.level == Level.HIGH && g.question == null))
        for (p in cases.map { it.first }) {
            val x = FuzzyIntent.understand(p) ?: continue
            if (x.kind == Kind.CALL) assertEquals(p, Level.HIGH, x.level)
            if (x.level == Level.MEDIUM) assertTrue(p, x.kind != Kind.CALL && x.kind != Kind.READ_MESSAGES)
        }
    }

    @Test fun aMediumGuessAsksAndTheAnswerDecides() {
        val g = FuzzyIntent.understand("включи ютуб")!!
        assertEquals(Level.MEDIUM, g.level)
        assertEquals("Открыть «YouTube»? Да или нет.", g.question)
        FuzzyAsk.ask(g)
        assertEquals(FuzzyAsk.Answer.Yes("открой ютуб"), FuzzyAsk.answer("Да."))
        // Answered once: a second «да» is just a word.
        assertNull(FuzzyAsk.answer("да"))
        FuzzyAsk.ask(g)
        assertEquals(FuzzyAsk.Answer.No, FuzzyAsk.answer("нет, не надо"))
        // Anything else forgets the question and goes its usual way.
        FuzzyAsk.ask(g)
        assertNull(FuzzyAsk.answer("открой камеру"))
        assertNull(FuzzyAsk.answer("да"))
        // A minute later the question is gone.
        var now = 1_000L
        FuzzyAsk.clock = { now }
        FuzzyAsk.ask(g)
        now += FuzzyAsk.TTL_MS + 1
        assertNull(FuzzyAsk.answer("да"))
    }

    @Test fun theQuestionsSayWhatWouldBeDone() {
        // A slip in the app's name found only by its letters: asked, not done.
        assertEquals("Открыть «Instagram»? Да или нет.", FuzzyIntent.understand("открой инстаргам")?.question)
        assertEquals("Найти в «Instagram» «платье»? Да или нет.", FuzzyIntent.understand("найди в инстаргаме платье")?.question)
        assertEquals("Вы имели в виду «включи фонарик»? Да или нет.", FuzzyIntent.understand("зажги свет")?.question)
        // A sure guess asks nothing.
        assertNull(FuzzyIntent.understand("найди кофе в ютубе")?.question)
    }

    @Test fun normalizationDropsPolitenessAndJoinsAppNames() {
        assertEquals("найди в ютубе кофе", SpeechNorm.normalize("Эй, Голос! Найди, пожалуйста, в Ю тубе кофе."))
        assertEquals("открой вайфай", SpeechNorm.normalize("будь добра, открой wi-fi"))
        assertEquals("открой тикток", SpeechNorm.normalize("Открой-ка тик ток"))
        assertEquals("включи блютуз", SpeechNorm.normalize("включи блю туз, спасибо"))
        assertEquals("позвони маме", SpeechNorm.normalize("по звони маме"))
        assertEquals("открой ватсап", SpeechNorm.normalize("открой What's App"))
        // Number words stay words here (a query keeps them); they become digits only in a number's slot.
        assertEquals("таймер на десять минут", SpeechNorm.normalize("Таймер на десять минут, пожалуйста"))
    }

    @Test fun numberWordsFillTheTimeOfAnAlarmAndATimer() {
        val alarm = FuzzyIntent.understand("поставь будильнек на семь тридцать")!!
        assertEquals("будильник на 7 30", alarm.phrase)
        assertEquals(QuickIntent.Alarm(7, 30), QuickIntent.parse(alarm.phrase))
        val timer = FuzzyIntent.understand("таймэр на десять минут")!!
        assertEquals(QuickIntent.Timer(600), QuickIntent.parse(timer.phrase))
    }

    @Test fun appNamesComeFromTheExistingListsPlusTheSlips() {
        assertEquals("ютуб", AppNames.find("ютюбе")?.app?.say)
        assertEquals("инстаграм", AppNames.find("инстограме")?.app?.say)
        assertEquals("ватсап", AppNames.find("воцапе")?.app?.say)
        assertEquals("телеграм", AppNames.find("тг")?.app?.say)
        assertEquals("facebook", AppNames.find("фейсбуке")?.app?.say)
        assertEquals("камеру", AppNames.find("камеру")?.app?.say)
        // By letters: one slip in a long name, a little less sure.
        val near = AppNames.find("инстаргам")!!
        assertEquals("инстаграм", near.app.say)
        assertTrue(near.score < 1.0 && near.score >= AppNames.MIN_LETTERS)
        // Not an app, and never a bank.
        assertNull(AppNames.find("кофе"))
        assertNull(AppNames.find("сбербанк"))
        // Every name the fuzzy layer says resolves as the quick path resolves names.
        for (p in listOf("инстаграм", "ютуб", "ватсап", "телеграм", "тикток", "facebook", "вконтакте", "камеру")) {
            assertTrue(p, QuickApps.resolve(QuickIntent.OpenApp(p), apps) is QuickApps.Found.One)
        }
    }

    @Test fun matchingIsFastEnoughForThePhone() {
        val phrases = cases.map { it.first }
        repeat(30) { phrases.forEach { FuzzyIntent.understand(it) } }
        val rounds = 30
        val t0 = System.nanoTime()
        repeat(rounds) { phrases.forEach { FuzzyIntent.understand(it) } }
        val perPhraseMs = (System.nanoTime() - t0) / 1e6 / (rounds * phrases.size)
        println("K71 fuzzy matching: %.3f ms per phrase on the JVM (×10 for the phone: %.1f ms)".format(perPhraseMs, perPhraseMs * 10))
        // The phone is about ten times slower than the JVM of the tests: < 20 ms there.
        assertTrue("%.3f ms".format(perPhraseMs), perPhraseMs * 10 < 20.0)
    }
}
