package com.phoneuse.agent

import com.phoneuse.agent.intent.HalfPhrase
import com.phoneuse.agent.skills.ReactPhrases
import com.phoneuse.agent.skills.SkillBook
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.risk.RiskCategory
import com.phoneuse.risk.RiskGuard
import com.phoneuse.risk.RiskMatch
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K75 «Недоговорённая фраза и слепые нажатия». From Dima's phone (0.6.21, gemma on the phone, Sherpa): «открой
 * пожалуйста мой инстаграм копия и поставь» (the «лайки» cut off) went to the model, which tapped ten times at random
 * («Нажатие: 5111 репостов») and ended «выполнено частично». Now: a phrase cut short is asked about and joined with the
 * answer; «…инстаграм копия и поставь лайки» is the like skill's (K70) in the copy (K73); a repost, follow or publish
 * tap in a social app asks on a strong card; four blind taps in a row in such an app stop the run.
 */
class K75UnfinishedPhraseTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        HalfPhrase.clear()
    }

    @After fun restore() {
        Lang.choose(null)
        HalfPhrase.clear()
        HalfPhrase.clock = { System.currentTimeMillis() }
    }

    private val ig = "com.instagram.android"

    // ---- 1. a phrase cut short: a question, not the model ----------------------------------------------------------------

    @Test fun cutPhrasesAreAskedAbout() {
        val cut = listOf(
            "открой пожалуйста мой инстаграм копия и поставь",
            "открой инстаграм и поставь",
            "открой инсту и поставь пожалуйста",
            "напиши",
            "отправь",
            "ответь",
            "найди",
            "включи",
            "открой",
            "открой ютуб и сделай",
            "зайди в телеграм и перешли",
            "открой тикток и лайкни",
            "открой ютуб и найди",
            "открой ватсап и напиши",
            "открой ютуб и найди котиков в",
            "поставь будильник на",
            "напиши маме что",
            "открой настройки и",
            "позвони маме и",
            "скажи что",
            "open youtube and",
        )
        assertTrue(cut.size >= 15)
        for (p in cut) assertNotNull(p, HalfPhrase.cut(p))
        val dima = HalfPhrase.cut("открой пожалуйста мой инстаграм копия и поставь")!!
        assertEquals("Не расслышал до конца: «…и поставь» — что поставить?", HalfPhrase.question(dima))
        assertEquals("Не расслышал до конца: «…в» — договори, пожалуйста.", HalfPhrase.question(HalfPhrase.cut("открой ютуб и найди котиков в")!!))
        assertEquals("Не расслышал до конца: «напиши» — что написать?", HalfPhrase.question(HalfPhrase.cut("напиши")!!))
        assertEquals(listOf("лайки", "Отмена"), HalfPhrase.options(dima))
    }

    @Test fun wholePhrasesAreLeftAlone() {
        val whole = listOf(
            "открой инстаграм", "открой мой инстаграм копию и поставь лайки", "поставь 10 лайков в ленте инстаграма",
            "открой второй инстаграм и лайкни 5 постов", "зайди в инстаграм и поставь мне в ленте по десять лайков",
            "фонарик включи", "включи фонарик", "будильник на семь поставь", "поставь будильник на 7 утра", "поставь таймер на 5 минут",
            "позвони", "позвони маме", "напиши маме привет", "отправь маме что я скоро буду", "ответь Маше ок",
            "найди в ютубе кофе", "найди в ютубе кофе и включи", "найди песню и поставь", "найди в ютуб котиков и включи",
            "который час", "какое сегодня число", "что на экране", "прочитай всё", "назад", "открой третий",
            "открой настройки и найди сведения о телефоне", "открой телеграм и прочитай последние сообщения",
            "что ты умеешь?", "Отправить", "громче", "сделай громче", "выключи фонарик", "найди в настройках bluetooth",
            "запомни как навык утро", "мои навыки", "поставь огонёк на 3 истории", "открой камеру и включи фонарик",
            "давай", "пожалуйста", "нет", "да", "открой ссылку example.com", "напиши себе купить хлеб",
            "открой ютуб и поставь что-нибудь…",
        )
        for (p in whole) assertNull(p, HalfPhrase.cut(p))
    }

    @Test fun theAnswerIsJoinedToThePhrase() {
        val dima = HalfPhrase.cut("открой пожалуйста мой инстаграм копия и поставь")!!
        assertEquals("открой пожалуйста мой инстаграм копия и поставь лайки", HalfPhrase.join(dima, "лайки"))
        // The answer repeats the verb: said once.
        assertEquals("открой пожалуйста мой инстаграм копия и поставь лайки", HalfPhrase.join(dima, "поставь лайки"))
        // A whole request of its own: taken as it is.
        assertEquals("открой инстаграм копию и поставь 5 лайков", HalfPhrase.join(dima, "открой инстаграм копию и поставь 5 лайков"))
        val hanging = HalfPhrase.cut("открой ютуб и найди котиков в")!!
        assertEquals("открой ютуб и найди котиков в шляпах", HalfPhrase.join(hanging, "шляпах"))
        assertEquals("открой ютуб и найди котиков в шляпах", HalfPhrase.join(hanging, "в шляпах"))
        assertTrue(HalfPhrase.cancels("Отмена"))
        assertTrue(HalfPhrase.cancels("нет"))
        assertTrue(HalfPhrase.cancels(""))
        assertFalse(HalfPhrase.cancels("лайки"))
        // The joined phrase is the like skill's (K70), in the copy (K73).
        val ask = ReactPhrases.parse(HalfPhrase.join(dima, "лайки"))!!
        assertEquals(listOf(ReactPhrases.Part(ReactPhrases.Target.FEED_LIKES, null)), ask.parts)
        assertEquals(AppCopy.Want.COPY, ask.copy)
    }

    @Test fun withoutAskUserTheQuestionWaitsForTheNextMessage() {
        var now = 1_000L
        HalfPhrase.clock = { now }
        HalfPhrase.ask(HalfPhrase.cut("открой инстаграм и поставь")!!)
        assertEquals(HalfPhrase.Answer.Joined("открой инстаграм и поставь лайки"), HalfPhrase.answer("лайки"))
        // Asked once: the next message goes its usual way.
        assertNull(HalfPhrase.answer("лайки"))
        HalfPhrase.ask(HalfPhrase.cut("напиши")!!)
        assertEquals(HalfPhrase.Answer.Cancelled, HalfPhrase.answer("отмена"))
        HalfPhrase.ask(HalfPhrase.cut("напиши")!!)
        now += HalfPhrase.TTL_MS + 1
        assertNull(HalfPhrase.answer("маме привет"))
    }

    // ---- 2. «открой <приложение> [копию] и поставь лайки» is the like skill's -----------------------------------------

    @Test fun compoundLikePhrasesAreTheSkills() {
        val copy = ReactPhrases.parse("открой второй инстаграм и лайкни 5 постов")!!
        assertEquals(listOf(ReactPhrases.Part(ReactPhrases.Target.FEED_LIKES, 5)), copy.parts)
        assertEquals(AppCopy.Want.COPY, copy.copy)
        val mine = ReactPhrases.parse("мой инстаграм копия и поставь лайки")!!
        assertEquals(listOf(ReactPhrases.Part(ReactPhrases.Target.FEED_LIKES, null)), mine.parts)
        assertEquals(AppCopy.Want.COPY, mine.copy)
        assertEquals(AppCopy.Want.MAIN, ReactPhrases.parse("открой основной инстаграм и поставь 3 лайка")!!.copy)
        // A number is not a copy («2 лайка»), and the plain phrase asks for no copy.
        assertEquals(AppCopy.Want.ANY, ReactPhrases.parse("поставь 2 лайка в инстаграме")!!.copy)
        assertEquals(AppCopy.Want.ANY, ReactPhrases.parse("открой инстаграм и поставь лайки")!!.copy)
        // Someone's posts, or one post: still the model's, as in K70.
        assertNull(ReactPhrases.parse("поставь лайк на последний пост Маши в инстаграме"))
        assertNull(ReactPhrases.parse("поставь лайки на посты Маши в инстаграме"))
        assertNull(ReactPhrases.parse("поставь лайки у маши в инстаграме"))
    }

    private class Script(turns: List<ModelTurn>) : ModelClient {
        private val queue = ArrayDeque(turns)
        var calls = 0

        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            calls++
            return queue.removeFirstOrNull() ?: ModelTurn("", listOf(InputItem.FunctionCall("end$calls", "finish", """{"summary":"Готово."}""")), null)
        }
    }

    private fun node(text: String?, top: Int, i: Int, desc: String? = null, id: String? = null, left: Int = 0, right: Int = 1080) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = desc, hint = null,
        viewId = id, bounds = Bounds(left, top, right, top + 100), clickable = true,
    )

    private val home = ScreenSnapshot("com.android.launcher3", 1080, 2400, listOf(node("Instagram", 400, 0)))

    /** Two Instagrams (the phone's own and a clone); a launch of the clone is recorded as «launchApp(pkg, copy 1)». */
    private class Phone(val inner: FakeDeviceController) : DeviceController by inner {
        override suspend fun appCopies(packageName: String): List<Int> =
            if (packageName == "com.instagram.android") listOf(AppCopy.MAIN, 1) else listOf(AppCopy.MAIN)

        override suspend fun launchApp(packageName: String, fresh: Boolean, copy: Int): Boolean {
            if (copy == AppCopy.MAIN) return inner.launchApp(packageName, fresh)
            inner.calls += "launchApp($packageName, copy $copy)"
            return true
        }
    }

    /** An Instagram feed of three posts; a tap on a like turns it into «Вам нравится». */
    private fun feedPhone(): Phone {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = listOf(AppInfo(ig, "Instagram"))
        val liked = HashSet<Int>()
        var seen = 0
        dev.snapshotHook = {
            while (seen < dev.calls.size) {
                val c = dev.calls[seen++]
                if (c.startsWith("tap(")) {
                    val (x, y) = c.removePrefix("tap(").removeSuffix(")").split(',').map { it.toInt() }
                    for (k in 0 until 3) if (x < 120 && y in (800 + k * 650) until (900 + k * 650)) liked += k
                }
            }
            if (dev.calls.none { it.startsWith("launchApp(") }) {
                home
            } else {
                var i = 0
                val nodes = ArrayList<UiNode>()
                nodes += node(null, 2250, i++, desc = "Главная", left = 0, right = 200)
                for (k in 0 until 3) {
                    val top = 300 + k * 650
                    nodes += node("author$k", top, i++, id = "$ig:id/row_feed_photo_profile_name")
                    nodes += node(null, top + 500, i++, desc = if (k in liked) "Вам нравится" else "Нравится", id = "$ig:id/row_feed_button_like", left = 0, right = 120)
                }
                ScreenSnapshot(ig, 1080, 2400, nodes)
            }
        }
        return Phone(dev)
    }

    @Test fun dimasCutPhraseIsAskedThenLikedInTheCopyWithoutTheModel() = runTest {
        val p = feedPhone()
        val gate = FakeUserGate().apply { askResult = "лайки" }
        val model = Script(emptyList())
        val events = AgentLoop(model, ToolExecutor(p, gate), SteeringQueue(), checkResults = false, quickCommands = true, skills = SkillBook())
            .run(emptyList(), "открой пожалуйста мой инстаграм копия и поставь", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(0, model.calls)
        assertEquals("Не расслышал до конца: «…и поставь» — что поставить?", gate.asks.first().first)
        // No second question about the copy: the user named it.
        assertEquals(1, gate.asks.size)
        assertTrue(p.inner.calls.toString(), p.inner.calls.any { it == "launchApp($ig, copy 1)" })
        // K70: one card for the series, then the likes.
        assertEquals(1, gate.confirms.size)
        assertTrue(done.toString(), "лайк" in (done.summary + done.note.orEmpty()))
    }

    @Test fun aCancelledQuestionTouchesNothing() = runTest {
        val p = feedPhone()
        val gate = FakeUserGate().apply { askResult = "Отмена" }
        val model = Script(emptyList())
        val done = AgentLoop(model, ToolExecutor(p, gate), SteeringQueue(), checkResults = false, quickCommands = true, skills = SkillBook())
            .run(emptyList(), "открой инстаграм и поставь", observeFirst = false).toList().last() as AgentEvent.Finished
        assertEquals(0, model.calls)
        assertEquals(HalfPhrase.NOT_DONE, done.summary)
        assertTrue(p.inner.calls.none { it.startsWith("launchApp(") || it.startsWith("tap(") })
    }

    @Test fun theSecondInstagramAndFiveLikesGoToTheSkill() = runTest {
        val p = feedPhone()
        val gate = FakeUserGate()
        val model = Script(emptyList())
        AgentLoop(model, ToolExecutor(p, gate), SteeringQueue(), checkResults = false, quickCommands = true, skills = SkillBook())
            .run(emptyList(), "открой второй инстаграм и лайкни 5 постов", observeFirst = false).toList()
        assertEquals(0, model.calls)
        assertTrue(gate.asks.isEmpty())
        assertTrue(p.inner.calls.any { it == "launchApp($ig, copy 1)" })
    }

    // ---- 3. a repost, a follow, a publication in a social app: a strong card ------------------------------------------

    @Test fun socialActionsAskOnAStrongCard() {
        val strong = RiskMatch(RiskCategory.SEND, true)
        for (pkg in listOf(ig, "com.facebook.katana", "com.zhiliaoapp.musically", "com.google.android.youtube", "org.telegram.messenger", "com.whatsapp")) {
            for (l in listOf("5111 репостов", "Репост", "Сделать репост", "Подписаться", "Отписаться", "Вы подписаны", "Follow", "Following", "Unfollow", "Repost", "Опубликовать", "Publish", "Subscribe")) {
                assertEquals("$l in $pkg", strong, RiskGuard.match(l, pkg))
            }
            assertEquals("share in $pkg", RiskCategory.SEND, RiskGuard.classify("Поделиться", pkg))
            assertEquals("forward in $pkg", RiskCategory.SEND, RiskGuard.classify("Forward", pkg))
        }
        // A like asks nothing (K70); counters of likes and comments open lists; tabs are not actions.
        for (l in listOf("5111 лайков", "Нравится", "120 комментариев", "Подписки", "Подписчики", "Главная", "Reels")) assertNull(l, RiskGuard.match(l, ig))
        assertNull(RiskGuard.match("Подписки", "com.google.android.youtube"))
        // Outside the social apps nothing changes.
        assertNull(RiskGuard.match("5111 репостов", "com.example.app"))
        assertNull(RiskGuard.classify("Subscribe", null))
        assertEquals(RiskMatch(RiskCategory.SEND, false), RiskGuard.match("Share", ig))
        // A caption that mentions a repost is not a button.
        assertNull(RiskGuard.match("Сегодня утром сделали репост нашего видео про кофе и горы", ig))
    }

    private fun igScreen(n: Int, extra: List<UiNode> = emptyList()) = ScreenSnapshot(
        ig, 1080, 2400,
        listOf(
            item("экран $n", 100, 0, clickable = false),
            item(null, 600, 1, clickable = true, desc = "Нравится"),
            item("5111 репостов", 700, 2),
            item("Комментарии", 800, 3),
            item("Профиль", 900, 4),
            item("Reels", 1000, 5),
            item("Поиск", 1100, 6),
        ) + extra,
    )

    private fun item(text: String?, top: Int, i: Int, clickable: Boolean = true, desc: String? = null) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = desc, hint = null,
        viewId = null, bounds = Bounds(0, top, 1080, top + 100), clickable = clickable,
    )

    /** Instagram whose screen changes after every tap (so K35's «nothing changed» does not stop the run first). */
    private fun changingInstagram(): FakeDeviceController {
        val dev = FakeDeviceController(listOf(igScreen(0)))
        dev.apps = listOf(AppInfo(ig, "Instagram"))
        dev.snapshotHook = { igScreen(dev.calls.count { it.startsWith("tap(") }) }
        return dev
    }

    private fun indexOf(label: String): Int = TreeCompressor.compress(igScreen(0)).fullLabels.entries.first { label in it.value }.key

    private val look = ModelTurn(null, listOf(InputItem.FunctionCall("g0", "get_screen", "{}")), null)

    private fun tap(id: String, label: String) = ModelTurn(null, listOf(InputItem.FunctionCall(id, "tap", """{"index":${indexOf(label)}}""")), null)

    @Test fun theModelsTapOnACounterOfRepostsAsksFirst() = runTest {
        val dev = changingInstagram()
        val gate = FakeUserGate().apply { confirmResult = false }
        val model = Script(listOf(look, tap("t1", "5111 репостов")))
        val ev = AgentLoop(model, ToolExecutor(dev, gate), SteeringQueue(), checkResults = false)
            .run(emptyList(), "посмотри что нового в инстаграме", observeFirst = false).toList()
        assertEquals(ev.toString(), 1, gate.confirms.size)
        assertEquals(RiskCategory.SEND, gate.confirms.single().first)
        assertTrue(gate.confirms.single().second, "5111 репостов" in gate.confirms.single().second)
        // Declined: never touched.
        assertTrue(dev.calls.none { it.startsWith("tap(") })
    }

    // ---- 4. blind taps: four in a row stop the run --------------------------------------------------------------------

    @Test fun fourBlindTapsStopTheRun() = runTest {
        val dev = changingInstagram()
        val model = Script(listOf(look, tap("t1", "Комментарии"), tap("t2", "Профиль"), tap("t3", "Reels"), tap("t4", "Поиск"), tap("t5", "Профиль"), tap("t6", "Reels")))
        val done = AgentLoop(model, ToolExecutor(dev, FakeUserGate()), SteeringQueue(), checkResults = false)
            .run(emptyList(), "открой пожалуйста мой инстаграм и посмотри новое", observeFirst = false).toList().last() as AgentEvent.Finished
        // One look, then four blind taps: the fifth is never asked for.
        assertEquals(5, model.calls)
        assertEquals(4, dev.calls.count { it.startsWith("tap(") })
        assertEquals(GoalGuard.blindNote(false), done.note)
        assertEquals(TaskStatus.PARTIAL, done.status)
    }

    @Test fun blindTapsCountOnlyInSocialAppsAndResetOnAnAimedTap() {
        fun screen(pkg: String) = TreeCompressor.compress(ScreenSnapshot(pkg, 1080, 2400, igScreen(0).roots))
        val s = screen(ig)
        val b = GoalGuard.BlindTaps("открой инстаграм и зайди в профиль")
        val profile = s.fullLabels.entries.first { "Профиль" in it.value }.key
        val reels = s.fullLabels.entries.first { "Reels" in it.value }.key
        repeat(3) { assertFalse(b.record("tap", reels, s, s, true)) }
        // A tap on what the user named starts the count again.
        assertFalse(b.record("tap", profile, s, s, true))
        repeat(3) { assertFalse(b.record("tap", reels, s, s, true)) }
        assertTrue(b.record("tap", reels, s, s, true))
        // A scroll, typing or an opened app resets; a failed tap does not count.
        val c = GoalGuard.BlindTaps("что нового")
        repeat(3) { c.record("tap", reels, s, s, true) }
        c.record("scroll", null, s, s, true)
        repeat(3) { assertFalse(c.record("tap", reels, s, s, true)) }
        assertFalse(c.record("tap", reels, s, s, false))
        // Settings or any other app: never counted.
        val settings = screen("com.android.settings")
        val d = GoalGuard.BlindTaps("найди сведения о телефоне")
        repeat(10) { assertFalse(d.record("tap", reels, settings, settings, true)) }
        assertTrue("Мой компьютер" in GoalGuard.blindNote(true))
        assertTrue("модель на телефоне" in GoalGuard.blindNote(true))
    }
}
