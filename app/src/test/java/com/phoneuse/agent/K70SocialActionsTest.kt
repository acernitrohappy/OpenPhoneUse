package com.phoneuse.agent

import com.phoneuse.agent.skills.FeedReactPath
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
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K70 «Действия в приложениях: без ложных отказов + реакции в ленте», on a fake Instagram: the model's false
 * refusal («нет доступа к вашему аккаунту») gets one reminder and is never shown; the feed's likes go with one card,
 * human pauses, already liked posts left alone, a «no» touches nothing, more than 10 becomes 10 with the reason, and
 * 🔥 on Direct messages without named chats is a question with no touch.
 */
class K70SocialActionsTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
    }

    private val ig = "com.instagram.android"

    private class Script(turns: List<ModelTurn>) : ModelClient {
        private val queue = ArrayDeque(turns)
        var calls = 0
        val inputs = ArrayList<List<InputItem>>()
        var instructions = ""

        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            calls++
            this.instructions = instructions
            inputs += input.toList()
            return queue.removeFirstOrNull() ?: ModelTurn("", listOf(InputItem.FunctionCall("end$calls", "finish", """{"summary":"Открыл Instagram."}""")), null)
        }
    }

    private fun node(
        text: String?, top: Int, i: Int, desc: String? = null, id: String? = null, left: Int = 0, right: Int = 1080,
        clickable: Boolean = true, height: Int = 100,
    ) = UiNode(
        windowId = 0, path = listOf(i), className = "android.widget.TextView", text = text, contentDescription = desc, hint = null,
        viewId = id, bounds = Bounds(left, top, right, top + height), clickable = clickable,
    )

    private val home = ScreenSnapshot("com.android.launcher3", 1080, 2400, listOf(node("Instagram", 400, 0)))

    // ---- the fake Instagram feed: posts with their like state; a tap on a like toggles it (so a second tap would unlike) --

    private class Post(val author: String, var liked: Boolean)

    private inner class Feed(authors: List<String>, likedAt: Set<Int> = emptySet()) {
        val posts = authors.mapIndexed { i, a -> Post(a, i in likedAt) }
        var offset = 0
        val unliked = ArrayList<String>()
        private var seen = 0
        val dev = FakeDeviceController(listOf(home)).also { it.apps = listOf(AppInfo(ig, "Instagram"), AppInfo("ru.sberbankmobile", "СберБанк")) }

        /** Three posts a screen: a profile name at y, the like button at y+500. */
        private fun layout(): List<Pair<Post, Int>> = posts.drop(offset).take(3).mapIndexed { k, p -> p to (300 + k * 650) }

        private fun replay() {
            while (seen < dev.calls.size) {
                val c = dev.calls[seen++]
                when {
                    c.startsWith("scroll(") -> offset = minOf(offset + 2, maxOf(posts.size - 3, 0))
                    c.startsWith("tap(") -> {
                        val (x, y) = c.removePrefix("tap(").removeSuffix(")").split(',').map { it.toInt() }
                        for ((p, top) in layout()) if (x in 0 until 120 && y in (top + 500) until (top + 600)) {
                            if (p.liked) unliked += p.author
                            p.liked = !p.liked
                        }
                    }
                }
            }
        }

        init {
            dev.snapshotHook = {
                replay()
                if (dev.calls.none { it.startsWith("launchApp(") }) {
                    home
                } else {
                    var i = 0
                    val nodes = ArrayList<UiNode>()
                    nodes += node(null, 2250, i++, desc = "Главная", left = 0, right = 200)
                    nodes += node(null, 2250, i++, desc = "Поиск и интересное", left = 220, right = 420)
                    for ((p, top) in layout()) {
                        nodes += node(p.author, top, i++, id = "$ig:id/row_feed_photo_profile_name")
                        nodes += node(null, top + 120, i++, desc = "Фото: ${p.author}", clickable = false, height = 360)
                        nodes += node(null, top + 500, i++, desc = if (p.liked) "Вам нравится" else "Нравится", id = "$ig:id/row_feed_button_like", left = 0, right = 120)
                        nodes += node(null, top + 500, i++, desc = "Комментировать", id = "$ig:id/row_feed_button_comment", left = 140, right = 260)
                    }
                    ScreenSnapshot(ig, 1080, 2400, nodes)
                }
            }
        }

        /** Taps on a like button (left column, above the tab bar). */
        fun likeTaps() = dev.calls.count { c ->
            c.startsWith("tap(") && c.removePrefix("tap(").removeSuffix(")").split(',').map { it.toInt() }.let { (x, y) -> x < 120 && y < 2250 }
        }
    }

    private suspend fun FeedReactPath.say(ask: ReactPhrases.Ask): AgentEvent.Finished {
        val events = ArrayList<AgentEvent>()
        val collector = FlowCollector<AgentEvent> { events += it }
        return with(this) { collector.perform(ask) }!!
    }

    private fun path(feed: Feed, gate: FakeUserGate, pauses: MutableList<Long>) =
        FeedReactPath(ToolExecutor(feed.dev, gate), RunEvidence(), lookWaitMs = 0, pause = { pauses += it })

    // ---- 1. the phrases ------------------------------------------------------------------------------------------------

    @Test fun dimasPhrasesAreReadByRule() {
        val dima = ReactPhrases.parse("зайди в инстаграм и поставь мне в ленте по десять лайков и реакций по пять огоньков сообщения")!!
        assertEquals(listOf(ReactPhrases.Part(ReactPhrases.Target.FEED_LIKES, 10), ReactPhrases.Part(ReactPhrases.Target.DIRECT_FIRE, 5)), dima.parts)
        assertTrue(dima.chats.isEmpty())
        assertEquals(ReactPhrases.Part(ReactPhrases.Target.FEED_LIKES, 10), ReactPhrases.parse("поставь 10 лайков в ленте инстаграма")!!.parts.single())
        assertEquals(ReactPhrases.Part(ReactPhrases.Target.FEED_LIKES, 5), ReactPhrases.parse("лайкни 5 постов в инстаграме")!!.parts.single())
        assertEquals(ReactPhrases.Part(ReactPhrases.Target.STORIES_FIRE, 3), ReactPhrases.parse("поставь огонёк на 3 истории")!!.parts.single())
        assertEquals(ReactPhrases.Part(ReactPhrases.Target.STORIES_FIRE, 3), ReactPhrases.parse("поставь 🔥 на три истории в инстаграме")!!.parts.single())
        val chat = ReactPhrases.parse("поставь огонёк на сообщения в чате с Машей")!!
        assertEquals(ReactPhrases.Target.DIRECT_FIRE, chat.parts.single().target)
        assertEquals(listOf("Маша"), chat.chats)
        assertTrue(ReactPhrases.parse("поставь 10 лайков в ленте и подпишись на всех")!!.extra)
        // Not this skill: a search with one like, one person's post, another app, no reaction at all.
        assertNull(ReactPhrases.parse("Найди в инстаграме платье и поставь лайк"))
        assertNull(ReactPhrases.parse("поставь лайк на последний пост Маши"))
        assertNull(ReactPhrases.parse("поставь 10 лайков в тиктоке"))
        assertNull(ReactPhrases.parse("открой инстаграм"))
        assertNull(ReactPhrases.parse("поставь будильник на 7"))
    }

    @Test fun riskGuardCallsALikeSafeSoTheSkillAsksItsOwnCard() {
        // A like is not a send or a payment for RiskGuard: no card of its own, hence the skill's one card for the series.
        assertNull(RiskGuard.match("Нравится", ig))
        assertNull(RiskGuard.match("Like", ig))
    }

    // ---- 2. likes: one card, pauses, already liked left alone ----------------------------------------------------------

    @Test fun tenLikesWithOneCardHumanPausesAndLikedPostsLeftAlone() = runTest {
        val authors = (1..14).map { "user$it" }
        // user2 and user5 were liked before: left as they were, never tapped (a tap would take the like back).
        val feed = Feed(authors, likedAt = setOf(1, 4))
        val gate = FakeUserGate()
        val pauses = ArrayList<Long>()
        val done = path(feed, gate, pauses).say(ReactPhrases.parse("поставь 10 лайков в ленте инстаграма")!!)
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals(gate.confirms.toString(), 1, gate.confirms.size)
        assertEquals(RiskCategory.SEND, gate.confirms.single().first)
        assertEquals("Поставить 10 лайков в ленте Instagram от вашего имени? Это увидят авторы постов.", gate.confirms.single().second)
        assertEquals(10, feed.posts.count { it.liked } - 2)
        assertTrue(feed.posts[1].liked && feed.posts[4].liked)
        assertTrue(feed.unliked.toString(), feed.unliked.isEmpty())
        assertEquals(feed.dev.calls.toString(), 10, feed.likeTaps())
        assertTrue(done.summary, done.summary.startsWith("Поставил 10 лайков: @user1, @user3, @user4 и ещё 7."))
        assertTrue(done.summary, "Уже были лайкнуты" in done.summary)
        // Human pauses between the likes: nine of them, each 1.5–3 s.
        assertEquals(9, pauses.size)
        assertTrue(pauses.toString(), pauses.all { it in 1_500L..3_000L })
        // No comment button was ever touched.
        assertTrue(feed.dev.calls.none { it.startsWith("tap(") && it.removePrefix("tap(").substringBefore(',').toInt() in 140..260 })
    }

    @Test fun aNoOnTheCardTouchesNothing() = runTest {
        val feed = Feed((1..12).map { "user$it" })
        val gate = FakeUserGate().apply { confirmResult = false }
        val done = path(feed, gate, ArrayList()).say(ReactPhrases.parse("поставь 10 лайков в ленте инстаграма")!!)
        assertEquals(TaskStatus.FAILED, done.status)
        assertEquals(1, gate.confirms.size)
        assertTrue(feed.dev.calls.toString(), feed.dev.calls.none { it.startsWith("tap(") || it.startsWith("launchApp(") || it.startsWith("scroll(") })
        assertTrue(feed.posts.none { it.liked })
        assertTrue(done.note, "не подтвердили" in done.note.orEmpty())
    }

    @Test fun fiftyBecomesTenWithTheReason() = runTest {
        val feed = Feed((1..30).map { "user$it" })
        val gate = FakeUserGate()
        val done = path(feed, gate, ArrayList()).say(ReactPhrases.parse("поставь 50 лайков в ленте")!!)
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals("Поставить 10 лайков в ленте Instagram от вашего имени? Это увидят авторы постов.", gate.confirms.single().second)
        assertEquals(10, feed.posts.count { it.liked })
        assertTrue(done.summary, "Больше 10 за раз не ставлю" in done.summary && "блокир" in done.summary)
    }

    @Test fun tooFewPostsIsAnHonestPartialStop() = runTest {
        val feed = Feed(listOf("anna", "boris", "vera"))
        val done = path(feed, FakeUserGate(), ArrayList()).say(ReactPhrases.parse("поставь 10 лайков в ленте")!!)
        assertEquals(done.toString(), TaskStatus.PARTIAL, done.status)
        assertEquals(3, feed.posts.count { it.liked })
        assertTrue(done.note, done.note.orEmpty().startsWith("Поставил 3 лайка из 10: @anna, @boris, @vera."))
    }

    // ---- 3. 🔥 on Direct messages: only named chats --------------------------------------------------------------------

    @Test fun reactionsInDirectWithoutNamedChatsAreAQuestionWithoutATouch() = runTest {
        val feed = Feed((1..5).map { "user$it" })
        val gate = FakeUserGate()
        val done = path(feed, gate, ArrayList()).say(ReactPhrases.parse("поставь огоньки на пять сообщений в директе")!!)
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertTrue(done.summary, done.summary.startsWith("В какие чаты Директа поставить 🔥?"))
        assertTrue(gate.confirms.isEmpty())
        assertTrue(feed.dev.calls.toString(), feed.dev.calls.none { it.startsWith("tap(") || it.startsWith("launchApp(") || it.startsWith("longPress(") })
    }

    @Test fun dimasWholePhraseLikesWithOneCardAndAsksForTheChats() = runTest {
        val feed = Feed((1..14).map { "user$it" })
        val gate = FakeUserGate()
        val model = Script(emptyList())
        val loop = AgentLoop(model, ToolExecutor(feed.dev, gate), SteeringQueue(), checkResults = false, quickCommands = true, skills = SkillBook())
        val done = loop.run(emptyList(), "зайди в инстаграм и поставь мне в ленте по десять лайков и реакций по пять огоньков сообщения", observeFirst = false)
            .toList().last() as AgentEvent.Finished
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals(0, model.calls)
        assertEquals(1, gate.confirms.size)
        assertFalse(gate.confirms.single().second, "Директ" in gate.confirms.single().second)
        assertEquals(10, feed.posts.count { it.liked })
        assertTrue(done.summary, "Поставил 10 лайков" in done.summary && "В какие чаты Директа поставить 🔥?" in done.summary)
    }

    // ---- 4. the false refusal ------------------------------------------------------------------------------------------

    private val refusal = "Я понимаю, что вы хотите, чтобы я открыл Instagram и сделал лайки. Однако, как я уже объяснил ранее, у меня нет доступа к вашему личному аккаунту Instagram, и я не могу выполнять действия внутри приложений, которые требуют взаимодействия с вашими аккаунтами."

    @Test fun theRefusalIsToldFalse() {
        assertTrue(FalseRefusal.isFalse(refusal))
        assertTrue(FalseRefusal.isFalse("I don't have access to your account, so I can't like posts."))
        assertTrue(FalseRefusal.isFalse("К сожалению, я не могу поставить лайк за вас."))
        // A safety refusal names its rule; a question or an answer is not a refusal.
        assertFalse(FalseRefusal.isFalse("Это банковское приложение. Lucirion Voice им не управляет — дальше вы сами."))
        assertFalse(FalseRefusal.isFalse("Нет доступа к уведомлениям: разрешите его в настройках."))
        assertFalse(FalseRefusal.isFalse("Поставил 10 лайков: @a, @b, @c и ещё 7."))
    }

    private fun refusingModel(vararg after: ModelTurn) = Script(listOf(ModelTurn(refusal, emptyList(), null)) + after)

    @Test fun aFalseRefusalGetsOneReminderAndTheModelActs() = runTest {
        val feed = Feed(listOf("anna"))
        val gate = FakeUserGate()
        val model = refusingModel(
            ModelTurn(null, listOf(InputItem.FunctionCall("o1", "open_app", """{"name":"Instagram","package":"$ig"}""")), null),
            ModelTurn(null, listOf(InputItem.FunctionCall("f1", "finish", """{"summary":"Открыл Instagram, лента на экране."}""")), null),
        )
        val events = AgentLoop(model, ToolExecutor(feed.dev, gate), SteeringQueue(), checkResults = false)
            .run(emptyList(), "лайкни последний пост Маши в инстаграме", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals("Открыл Instagram, лента на экране.", done.summary)
        assertEquals(3, model.calls)
        // The second call carried the reminder; the model then called a tool.
        assertTrue(model.inputs[1].any { it is InputItem.UserText && it.text == FalseRefusal.REMINDER })
        assertTrue(feed.dev.calls.any { it.startsWith("launchApp($ig") })
        // The refusal never reached the user: no log line, no reply, and the reminder's words not either.
        assertTrue(events.none { it is AgentEvent.Log && "нет доступа" in it.text })
        assertTrue(events.filterIsInstance<AgentEvent.Finished>().none { "нет доступа" in it.summary || "нет доступа" in it.note.orEmpty() })
    }

    @Test fun aFalseRefusalInFinishGetsTheReminderToo() = runTest {
        val feed = Feed(listOf("anna"))
        val model = Script(
            listOf(
                ModelTurn(null, listOf(InputItem.FunctionCall("f0", "finish", """{"summary":"У меня нет доступа к вашему аккаунту Instagram.","success":false}""")), null),
                ModelTurn(null, listOf(InputItem.FunctionCall("o1", "open_app", """{"name":"Instagram","package":"$ig"}""")), null),
            ),
        )
        val events = AgentLoop(model, ToolExecutor(feed.dev, FakeUserGate()), SteeringQueue(), checkResults = false)
            .run(emptyList(), "лайкни последний пост Маши в инстаграме", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertTrue(model.inputs[1].filterIsInstance<InputItem.FunctionOutput>().any { it.callId == "f0" && FalseRefusal.REMINDER in it.output })
        assertTrue(events.filterIsInstance<AgentEvent.Finished>().none { "нет доступа" in it.summary })
    }

    @Test fun aSecondRefusalEndsHonestlyAndIsNeverShown() = runTest {
        val feed = Feed(listOf("anna"))
        val model = refusingModel(ModelTurn(refusal, emptyList(), null))
        val events = AgentLoop(model, ToolExecutor(feed.dev, FakeUserGate()), SteeringQueue(), checkResults = false)
            .run(emptyList(), "зайди в инстаграм", observeFirst = false).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals(TaskStatus.FAILED, done.status)
        assertEquals("", done.summary)
        assertEquals(FalseRefusal.note(), done.note)
        assertTrue(done.note, "ошибочно" in done.note.orEmpty())
        // The note itself is not read as a refusal in the next task's history.
        assertFalse(FalseRefusal.isFalse(TaskReply.text(done.status, done.summary, done.note)))
        assertEquals(2, model.calls)
        val reply = TaskReply.text(done.status, done.summary, done.note)
        assertFalse(reply, "нет доступа к вашему" in reply || "Помощник сообщил" in reply)
    }

    @Test fun anEarlierRefusalIsNotCarriedIntoTheNextTask() = runTest {
        val feed = Feed(listOf("anna"))
        val model = Script(listOf(ModelTurn(null, listOf(InputItem.FunctionCall("o1", "open_app", """{"name":"Instagram","package":"$ig"}""")), null)))
        val stored = TaskReply.text(TaskStatus.FAILED, refusal, "Ничего не сделано на телефоне: не использованы ни инструменты, ни действия.")
        val history = listOf(InputItem.UserText("зайди в инстаграм"), InputItem.AssistantText(stored), InputItem.AssistantText("Статус: не выполнено. Нет сети.\n\nПомощник сообщил: Сеть недоступна."))
        AgentLoop(model, ToolExecutor(feed.dev, FakeUserGate()), SteeringQueue(), checkResults = false)
            .run(history, "поставь лайк", observeFirst = false).toList()
        val first = model.inputs.first()
        assertTrue(first.none { it is InputItem.AssistantText && "нет доступа" in it.text })
        assertTrue(first.any { it is InputItem.AssistantText && it.text == FalseRefusal.HISTORY_MARK })
        // Other replies keep their words, without the «Помощник сообщил:» label a small model echoed back.
        assertTrue(first.any { it is InputItem.AssistantText && it.text == "Статус: не выполнено. Нет сети.\n\nСеть недоступна." })
    }

    // ---- 5. «мощник сообщил»: an echoed or cut label never doubles in the reply -----------------------------------------

    @Test fun anEchoedLabelIsDropped() {
        val reply = TaskReply.text(TaskStatus.FAILED, "мощник сообщил: Сеть недоступна.", "Ничего не сделано.")
        assertEquals("Статус: не выполнено. Ничего не сделано.\n\nПомощник сообщил: Сеть недоступна.", reply)
        assertEquals("Сеть недоступна.", TaskReply.clean("Помощник сообщил: Сеть недоступна."))
        assertEquals("Сеть недоступна.", TaskReply.clean("Статус: не выполнено. Помощник сообщил: Сеть недоступна."))
        assertEquals("Помощник уже в пути.", TaskReply.clean("Помощник уже в пути."))
    }

    // ---- 6. the prompts ------------------------------------------------------------------------------------------------

    @Test fun bothPromptsSayTheAppsAreSignedIn() {
        assertTrue(AgentPrompt.APPS_SIGNED_IN in AgentPrompt.INSTRUCTIONS)
        val compact = CompactPrompt.build("", memoryOn = true, autoRemember = true, plans = true)
        assertTrue("signed in as the owner" in compact && "Never say you have no access" in compact)
        val core = CompactPrompt.CORE.map { name -> CompactPrompt.spec(ToolSpec(name, "", kotlinx.serialization.json.JsonObject(emptyMap()))) } + CompactPrompt.moreToolsSpec
        val size = CompactPrompt.size(compact, core)
        assertTrue("compact prompt is $size characters", size <= CompactPrompt.MAX_CHARS)
    }
}
