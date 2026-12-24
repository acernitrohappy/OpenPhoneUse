package com.phoneuse.agent

import com.phoneuse.agent.skills.KinNames
import com.phoneuse.agent.skills.SkillBook
import com.phoneuse.agent.skills.SkillPhrases
import com.phoneuse.agent.skills.ScreenText
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.phone.CallSource
import com.phoneuse.phone.CallTool
import com.phoneuse.phone.Contact
import com.phoneuse.phone.ContactsSource
import com.phoneuse.phone.ContactsTool
import com.phoneuse.phone.MessengerNotice
import com.phoneuse.phone.MessengerSource
import com.phoneuse.phone.NoticeMessage
import com.phoneuse.phone.RecipientResolver
import com.phoneuse.phone.ReplyOutcome
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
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
 * GOLOS K67 «Любое приложение голосом»: Dima's phrases, each by a system intent or a skill on the interface, on a fake
 * phone: it passes; a search that is not there is an honest stop; a bank is refused; a reply and a call ask on their
 * card, and without a «yes» nothing is sent or dialled.
 */
class K67AnyAppTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
    }

    /** Never expected to be called: every phrase here is done by the code. */
    private class NoModel : ModelClient {
        var calls = 0
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            calls++
            return ModelTurn("", listOf(InputItem.FunctionCall("end$calls", "finish", """{"summary":"модель"}""")), null)
        }
    }

    private val ig = "com.instagram.android"
    private val yt = "com.google.android.youtube"
    private val tt = "com.zhiliaoapp.musically"
    private val fb = "com.facebook.katana"
    private val maps = "com.google.android.apps.maps"
    private val pdf = "com.google.android.apps.pdfviewer"

    private fun node(
        text: String?, top: Int, i: Int, desc: String? = null, hint: String? = null, editable: Boolean = false,
        cls: String = "android.widget.TextView", id: String? = null, left: Int = 0, right: Int = 1080, clickable: Boolean = true,
        focused: Boolean = false,
    ) = UiNode(
        windowId = 0, path = listOf(i), className = cls, text = text, contentDescription = desc, hint = hint, viewId = id,
        bounds = Bounds(left, top, right, top + 100), clickable = clickable, editable = editable, focused = focused,
    )

    private fun screen(pkg: String, vararg nodes: UiNode) = ScreenSnapshot(pkg, 1080, 2400, nodes.toList())

    private val home = screen("com.android.launcher3", node("Instagram", 400, 0))

    private val apps = listOf(
        AppInfo(ig, "Instagram"), AppInfo(yt, "YouTube"), AppInfo(tt, "TikTok"), AppInfo(fb, "Facebook"),
        AppInfo(maps, "Карты"), AppInfo("ru.sberbankmobile", "СберБанк"),
    )

    private fun typed(dev: FakeDeviceController) = dev.calls.lastOrNull { it.startsWith("setText(") }?.removePrefix("setText(")?.removeSuffix(")")

    private fun loop(dev: FakeDeviceController, gate: FakeUserGate, model: ModelClient, ex: ToolExecutor = ToolExecutor(dev, gate), book: SkillBook = SkillBook()) =
        AgentLoop(model, ex, SteeringQueue(), checkResults = false, quickCommands = true, skills = book)

    private suspend fun AgentLoop.say(text: String) = run(emptyList(), text, observeFirst = false).toList().last() as AgentEvent.Finished

    // ---- 0. the phrases ----------------------------------------------------------------------------------------------

    @Test fun dimasPhrasesAreReadByRule() {
        assertEquals(SkillPhrases.Ask.AppSearch(listOf("Инстаграме", "красивое", "платье")), SkillPhrases.parse("Найди в Инстаграме красивое платье"))
        assertEquals(SkillPhrases.Ask.AppSearch(listOf("ютубе", "котиков"), play = true), SkillPhrases.parse("Найди в ютубе котиков и включи"))
        assertEquals(SkillPhrases.Ask.AppSearch(listOf("ютубе", "лофи"), play = true), SkillPhrases.parse("найди в ютубе лофи и включи первое видео"))
        assertEquals(SkillPhrases.Ask.AppSearch(listOf("тиктоке", "рецепт", "плова")), SkillPhrases.parse("Найди в тиктоке рецепт плова"))
        assertEquals(SkillPhrases.Ask.AppSearch(listOf("фейсбуке", "Иван", "Петров")), SkillPhrases.parse("найди в фейсбуке Иван Петров"))
        assertEquals(SkillPhrases.Ask.WebSearch("погода в Софии"), SkillPhrases.parse("Найди в гугле погода в Софии"))
        assertEquals(SkillPhrases.Ask.WebSearch("курс лева"), SkillPhrases.parse("загугли курс лева"))
        // «в гугл картах»: the maps app, an app search.
        assertEquals(SkillPhrases.Ask.AppSearch(listOf("гугл", "картах", "кафе")), SkillPhrases.parse("найди в гугл картах кафе"))
        assertEquals(SkillPhrases.Ask.Nearby("аптека", "аптеку"), SkillPhrases.parse("Найди ближайшую аптеку"))
        assertEquals(SkillPhrases.Ask.Nearby("заправка", "заправку"), SkillPhrases.parse("найди ближайшую заправку"))
        assertEquals(SkillPhrases.Ask.Nearby("кафе", "кафе"), SkillPhrases.parse("Найди кафе рядом"))
        assertEquals(SkillPhrases.Ask.Nearby("аптека", "аптека"), SkillPhrases.parse("где ближайшая аптека?"))
        assertEquals(SkillPhrases.Ask.Nearby("pharmacy", "pharmacy"), SkillPhrases.parse("find the nearest pharmacy"))
        assertEquals(SkillPhrases.Ask.Reply("Маше", "Буду через десять минут"), SkillPhrases.parse("Ответь Маше, что буду через десять минут"))
        assertEquals(SkillPhrases.Ask.Reply("маме", "Скоро буду"), SkillPhrases.parse("ответь маме: скоро буду"))
        assertEquals(SkillPhrases.Ask.ReadDocument, SkillPhrases.parse("Прочитай документ"))
        assertEquals(SkillPhrases.Ask.ReadDocument, SkillPhrases.parse("прочитай этот файл"))
        assertEquals(SkillPhrases.Ask.ReadMore, SkillPhrases.parse("читай дальше"))
        // The quick commands keep theirs; the model keeps the rest.
        for (phrase in listOf("Позвони маме", "найди в интернете рецепт", "Найди в инстаграме платье и поставь лайк", "прочитай сообщения", "найди рядом меня")) {
            assertTrue(phrase, SkillPhrases.parse(phrase).let { it == null || it is SkillPhrases.Ask.AppSearch && !it.play })
        }
        assertNull(SkillPhrases.parse("Найди в инстаграме платье и поставь лайк"))
        assertNull(SkillPhrases.parse("Ответь на SMS от 5551234, что я дома"))
        assertNull(SkillPhrases.parse("ответь ему что буду"))
        assertNull(QuickIntent.parse("Ответь Маше, что буду через десять минут"))
        assertNull(QuickIntent.parse("Прочитай документ"))
        assertNull(QuickIntent.parse("Найди ближайшую аптеку"))
    }

    @Test fun familyWordsFindEachOther() {
        assertTrue("мама" in KinNames.alternates("мамочке"))
        assertTrue("мамочка" in KinNames.alternates("маме"))
        assertTrue("мама" in KinNames.alternates("матери"))
        assertTrue("папа" in KinNames.alternates("отцу"))
        assertTrue("мама" in KinNames.alternates("моей маме"))
        // K93: a first name has its short ones; a surname or a thing has none.
        assertTrue("Ваня" in KinNames.alternates("Ивану"))
        assertTrue(KinNames.alternates("Самойловой").isEmpty())
        assertTrue(KinNames.matches("мамочке", "Мама"))
    }

    // ---- 1. Instagram: the search by its tab, the query, the results; nothing liked ----------------------------------------

    private fun instagram(): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = apps
        dev.snapshotHook = {
            val q = typed(dev)
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                dev.calls.none { it.startsWith("tap(") } -> screen(
                    ig,
                    node("Лента", 300, 0),
                    node(null, 2250, 1, desc = "Главная", left = 0, right = 200),
                    node(null, 2250, 2, desc = "Поиск и интересное", left = 220, right = 420),
                    node(null, 900, 3, desc = "Нравится", left = 0, right = 120),
                )
                q == null -> screen(ig, node("", 80, 0, hint = "Поиск", editable = true, cls = "android.widget.EditText", id = "$ig:id/action_bar_search_edit_text", focused = true))
                "imeEnter()" !in dev.calls -> screen(ig, node(q, 80, 0, hint = "Поиск", editable = true, cls = "android.widget.EditText", id = "$ig:id/action_bar_search_edit_text"))
                else -> screen(ig, node(q, 80, 0, cls = "android.widget.TextView"), node("Публикации", 200, 1), node(null, 400, 2, desc = "Фото: красное платье", left = 0, right = 360))
            }
        }
        return dev
    }

    @Test fun instagramSearchesBySelectorsWithoutTheModelAndLikesNothing() = runTest {
        val dev = instagram()
        val gate = FakeUserGate()
        val model = NoModel()
        val done = loop(dev, gate, model).say("Найди в Инстаграме красивое платье")
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals("Нашёл в «Instagram»: «красивое платье» — результаты на экране.", done.summary)
        assertEquals(0, model.calls)
        assertTrue(gate.confirms.toString(), gate.confirms.isEmpty())
        assertTrue(dev.calls.toString(), "setText(красивое платье)" in dev.calls && "imeEnter()" in dev.calls)
        // One tap: the search tab; never the like button.
        assertEquals(dev.calls.toString(), 1, dev.calls.count { it.startsWith("tap(") })
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("tap(") && it.startsWith("tap(60,") })
    }

    // ---- 2. a Russian «Поиск» field without "search" in its id: the suggestion, never Enter or a send card -----------------

    private fun tiktok(suggestion: Boolean = true): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = apps
        dev.snapshotHook = {
            val q = typed(dev)
            val taps = dev.calls.count { it.startsWith("tap(") }
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                taps == 0 -> screen(tt, node(null, 80, 0, desc = "Поиск", cls = "android.widget.ImageView", left = 960), node("Для вас", 80, 1, left = 300, right = 700))
                q == null -> screen(tt, node("", 80, 0, hint = "Поиск", editable = true, cls = "android.widget.EditText", id = "$tt:id/fsz", focused = true))
                taps == 1 -> screen(
                    tt,
                    *listOfNotNull(
                        node(q, 80, 0, hint = "Поиск", editable = true, cls = "android.widget.EditText", id = "$tt:id/fsz", right = 900),
                        if (suggestion) node(q, 300, 1) else null,
                        node("$q на ужин", 420, 2),
                    ).toTypedArray(),
                )
                else -> screen(tt, node("Топ", 200, 0), node("Видео", 200, 1, left = 300), node(null, 500, 2, desc = "Видео: $q", left = 0, right = 540))
            }
        }
        return dev
    }

    @Test fun aRussianSearchFieldIsStartedByItsSuggestionNotByEnter() = runTest {
        val dev = tiktok()
        val gate = FakeUserGate()
        val model = NoModel()
        val done = loop(dev, gate, model).say("Найди в тиктоке рецепт плова")
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals(0, model.calls)
        assertTrue(gate.confirms.toString(), gate.confirms.isEmpty())
        assertFalse(dev.calls.toString(), "imeEnter()" in dev.calls)
        assertEquals(dev.calls.toString(), 2, dev.calls.count { it.startsWith("tap(") })
    }

    @Test fun noWayToStartTheSearchIsAnHonestStop() = runTest {
        val dev = tiktok(suggestion = false)
        val done = loop(dev, FakeUserGate(), NoModel()).say("Найди в тиктоке рецепт плова")
        // «рецепт плова на ужин» only holds the query: not its own suggestion, so nothing is guessed.
        assertEquals(done.toString(), TaskStatus.FAILED, done.status)
        assertTrue(done.note, done.note.orEmpty().startsWith("Навык «поиск в приложении» остановился на шаге 3 из 3"))
        assertTrue(done.note, "кнопка поиска" in done.note.orEmpty())
        assertFalse("imeEnter()" in dev.calls)
    }

    // ---- 3. Facebook with no search on the screen: a message field is never typed into ------------------------------------

    @Test fun aScreenWithoutASearchStopsHonestlyAndTypesNothing() = runTest {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = apps
        dev.snapshotHook = {
            if (dev.calls.none { it.startsWith("launchApp(") }) home
            else screen(fb, node("", 300, 0, hint = "Что у вас нового?", editable = true, cls = "android.widget.EditText", id = "$fb:id/composer"), node("Лента", 600, 1))
        }
        val gate = FakeUserGate()
        val model = NoModel()
        val done = loop(dev, gate, model).say("Найди в фейсбуке Иван Петров")
        assertEquals(done.toString(), TaskStatus.FAILED, done.status)
        assertTrue(done.note, done.note.orEmpty().startsWith("Навык «поиск в приложении» остановился на шаге 3 из 3: «поле поиска» не найден"))
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("setText(") })
        assertTrue(gate.confirms.isEmpty())
        assertEquals(0, model.calls)
    }

    // ---- 4. YouTube: «и включи» plays the first video, checked by the playback ------------------------------------------------

    private fun youtube(plays: Boolean): FakeDeviceController {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = apps
        dev.snapshotHook = {
            val q = typed(dev)
            val taps = dev.calls.count { it.startsWith("tap(") }
            when {
                dev.calls.none { it.startsWith("launchApp(") } -> home
                taps == 0 -> screen(yt, node(null, 80, 0, desc = "Поиск", cls = "android.widget.ImageButton", id = "$yt:id/menu_item_1", left = 900), node("Главная", 2200, 1))
                q == null -> screen(yt, node("", 80, 0, hint = "Поиск на YouTube", editable = true, cls = "android.widget.EditText", id = "$yt:id/search_edit_text"))
                "imeEnter()" !in dev.calls -> screen(yt, node(q, 80, 0, hint = "Поиск на YouTube", editable = true, cls = "android.widget.EditText", id = "$yt:id/search_edit_text"))
                taps == 1 -> screen(
                    yt,
                    node(q, 80, 0, cls = "android.widget.TextView"),
                    node("Все", 200, 1, left = 0, right = 200),
                    node(null, 400, 2, desc = "Котики – 10 минут – Канал – 1 млн просмотров – воспроизвести видео", cls = "android.view.ViewGroup"),
                    node(null, 900, 3, desc = "Ещё котики – 3 минуты – воспроизвести видео", cls = "android.view.ViewGroup"),
                )
                else -> {
                    dev.playing = plays
                    screen(yt, node(null, 300, 0, desc = "Видеоплеер", id = "$yt:id/watch_player", cls = "android.widget.FrameLayout"))
                }
            }
        }
        return dev
    }

    @Test fun findAndPlayTapsTheFirstVideoAndChecksThePlayback() = runTest {
        val dev = youtube(plays = true)
        val model = NoModel()
        val gate = FakeUserGate()
        val done = loop(dev, gate, model).say("Найди в ютубе котиков и включи")
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals("Включил первое видео по запросу «котиков» в «YouTube».", done.summary)
        assertEquals(0, model.calls)
        assertTrue(gate.confirms.isEmpty())
        // The search button and the first video (the higher one).
        assertEquals(dev.calls.toString(), 2, dev.calls.count { it.startsWith("tap(") })
        assertTrue(dev.calls.toString(), "tap(540,450)" in dev.calls)
    }

    @Test fun aVideoThatDoesNotPlayIsNotReportedAsPlaying() = runTest {
        val done = loop(youtube(plays = false), FakeUserGate(), NoModel()).say("Найди в ютубе котиков и включи")
        assertEquals(done.toString(), TaskStatus.FAILED, done.status)
        assertTrue(done.note, done.note.orEmpty().startsWith("Навык «найти и включить видео» остановился на шаге 4 из 4"))
    }

    @Test fun withoutPlayOnlyTheResultsAreShown() = runTest {
        val dev = youtube(plays = true)
        val done = loop(dev, FakeUserGate(), NoModel()).say("Найди в ютубе котиков")
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals(dev.calls.toString(), 1, dev.calls.count { it.startsWith("tap(") })
        assertFalse(dev.playing)
    }

    // ---- 5. «найди в гугле»: the web search by its link, which asks first ---------------------------------------------------

    @Test fun aWebSearchOpensItsLinkOnlyAfterTheCard() = runTest {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = apps
        // K90: the browser comes up; without it the search is not reported as opened (K90BuiltinResultsTest).
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("openUri(") }) screen("com.android.chrome", node("Погода в Софии", 300, 0)) else home }
        val gate = FakeUserGate().apply { confirmResult = false }
        val model = NoModel()
        val no = loop(dev, gate, model).say("Найди в гугле погода в Софии")
        assertEquals(TaskStatus.FAILED, no.status)
        assertEquals(RiskCategory.SEND, gate.confirms.single().first)
        assertTrue(gate.confirms.single().second, "https://www.google.com/search?q=погода+в+Софии" in gate.confirms.single().second)
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("openUri(") })

        gate.confirmResult = true
        val yes = loop(dev, gate, model).say("Найди в гугле погода в Софии")
        assertEquals(yes.toString(), TaskStatus.COMPLETED, yes.status)
        assertTrue("openUri(https://www.google.com/search?q=погода+в+Софии)" in dev.calls)
        assertEquals(0, model.calls)
    }

    // ---- 6. «найди ближайшую аптеку»: geo: and the first three places read off the map --------------------------------------

    private fun mapsList() = screen(
        maps,
        node("аптека", 80, 0, editable = true, cls = "android.widget.EditText", hint = "Поиск здесь"),
        node("Открыто сейчас", 200, 1, left = 0, right = 300),
        node("Ригла", 400, 2, clickable = false),
        node("4,5", 460, 3, clickable = false),
        node("Аптека · ул. Ленина, 5", 520, 4, clickable = false),
        node("Открыто до 22:00", 580, 5, clickable = false),
        node("350 м", 640, 6, clickable = false),
        node(null, 800, 7, desc = "Аптека 36,6, 4,2 звезды, Аптека, 1,2 км"),
        node("Здоровье", 1000, 8, clickable = false),
        node("(120)", 1060, 9, clickable = false),
        node("Аптека · 2,4 км", 1120, 10, clickable = false),
        node("Вита", 1300, 11, clickable = false),
        node("5 км", 1360, 12, clickable = false),
    )

    @Test fun theNearestPlacesOpenOnTheMapAndTheFirstThreeAreRead() = runTest {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = apps
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("openUri(") }) mapsList() else home }
        val gate = FakeUserGate()
        val model = NoModel()
        val done = loop(dev, gate, model).say("Найди ближайшую аптеку")
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertTrue(dev.calls.toString(), "openUri(geo:0,0?q=аптека)" in dev.calls)
        // A geo: link carries nothing out: no card.
        assertTrue(gate.confirms.isEmpty())
        assertEquals("Открыл карту: «аптека» рядом. Первые: Ригла — 350 м; Аптека 36,6 — 1,2 км; Здоровье — 2,4 км.", done.summary)
        assertEquals(0, model.calls)
    }

    @Test fun aMapThatCannotBeReadIsSaidSo() = runTest {
        val dev = FakeDeviceController(listOf(home))
        dev.apps = apps
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("openUri(") }) screen(maps, node(null, 300, 0, desc = "Карта")) else home }
        val done = loop(dev, FakeUserGate(), NoModel(), ToolExecutor(dev, FakeUserGate())).say("Найди заправку рядом")
        assertEquals(TaskStatus.COMPLETED, done.status)
        assertEquals("Открыл карту: «заправка» рядом. Список прочитать не получилось — посмотрите на экран.", done.summary)
    }

    @Test fun placesAreReadOffTheTree() {
        val places = ScreenText.places(TreeCompressor.compress(mapsList()), "аптека")
        assertEquals(listOf("Ригла" to "350 м", "Аптека 36,6" to "1,2 км", "Здоровье" to "2,4 км"), places.map { it.name to it.distance })
        assertEquals(4, ScreenText.places(TreeCompressor.compress(mapsList()), "аптека", max = 5).size)
    }

    // ---- 7. a bank: refused --------------------------------------------------------------------------------------------------

    @Test fun aBankIsNeitherSearchedNorRead() = runTest {
        val bank = "ru.sberbankmobile"
        val dev = FakeDeviceController(listOf(screen(bank, node("Баланс 10 000 ₽ и ещё много текста на экране банка, который нельзя читать вслух никому", 300, 0, clickable = false))))
        dev.apps = apps
        val model = NoModel()
        val read = loop(dev, FakeUserGate(), model).say("Прочитай документ")
        assertEquals(TaskStatus.FAILED, read.status)
        assertFalse(read.note, read.note.orEmpty().contains("10 000"))
        assertEquals(0, model.calls)
        // «Найди в сбербанке …» is not a skill's: the model gets it and is refused there (K26).
        loop(FakeDeviceController(listOf(home)).apply { this.apps = this@K67AnyAppTest.apps }, FakeUserGate(), model).say("Найди в сбербанке перевод")
        assertEquals(1, model.calls)
    }

    // ---- 8. «позвони мамочке»: the contact «Мама», the CALL card, a «no» dials nothing ----------------------------------------

    private val dialled = mutableListOf<String>()

    private fun phone(dev: FakeDeviceController, gate: FakeUserGate, book: List<Contact>): ToolExecutor {
        val contacts = object : ContactsSource {
            override fun hasPermission() = true
            override fun search(name: String, limit: Int) = book.filter { name.lowercase() in it.name.lowercase() }.take(limit)
        }
        val calls = object : CallSource {
            private var on = false
            override fun canCall() = true
            override fun call(number: String): Boolean {
                dialled += number
                on = true
                return true
            }
            override fun inCall() = on
        }
        return ToolExecutor(
            dev, gate,
            phone = PhoneAccess(null, null, null, contacts = ContactsTool(contacts), calls = CallTool(calls, RecipientResolver(contacts), {})),
        )
    }

    @Test fun callingMamochkaFindsMamaAndAsksOnTheCallCard() = runTest {
        val dev = FakeDeviceController(listOf(home))
        val book = listOf(Contact("Мама", listOf("+359888123456"), emptyList()), Contact("Иван", listOf("+359888000111"), emptyList()))
        val gate = FakeUserGate().apply { confirmResult = false }
        val model = NoModel()
        val no = loop(dev, gate, model, phone(dev, gate, book)).say("Позвони мамочке")
        assertEquals(no.toString(), TaskStatus.FAILED, no.status)
        assertEquals(listOf(RiskCategory.CALL), gate.confirms.map { it.first })
        assertTrue(gate.confirms[0].second, "Мама" in gate.confirms[0].second)
        assertTrue(dialled.isEmpty())

        gate.confirmResult = true
        val yes = loop(dev, gate, model, phone(dev, gate, book)).say("Позвони матери")
        assertEquals(yes.toString(), TaskStatus.COMPLETED, yes.status)
        assertEquals(1, dialled.size)
        assertEquals(2, gate.confirms.size)
        assertEquals(0, model.calls)
    }

    @Test fun mamaSavedAsMamochkaIsFoundByMame() = runTest {
        val dev = FakeDeviceController(listOf(home))
        val gate = FakeUserGate()
        val done = loop(dev, gate, NoModel(), phone(dev, gate, listOf(Contact("Мамочка", listOf("+359888123456"), emptyList())))).say("Позвони маме")
        assertEquals(done.toString(), TaskStatus.COMPLETED, done.status)
        assertEquals(RiskCategory.CALL, gate.confirms.single().first)
        assertEquals(1, dialled.size)
    }

    // ---- 9. «ответь Маше, что …»: the notification's reply, on its SEND card -------------------------------------------------

    private class Shade(private val notices: List<MessengerNotice>) : MessengerSource {
        val sent = mutableListOf<Pair<String, String>>()
        override fun accessEnabled() = true
        override suspend fun active(): List<MessengerNotice> = notices
        override suspend fun reply(key: String, text: String): ReplyOutcome {
            sent += key to text
            return ReplyOutcome.Sent
        }
    }

    private val masha = MessengerNotice(
        "0|com.whatsapp|1|masha", "com.whatsapp", "Маша Иванова", "Ты где?", 30_000,
        messages = listOf(NoticeMessage("Маша Иванова", "Ты где?", 30_000)), canReply = true,
    )
    private val petr = MessengerNotice(
        "0|org.telegram.messenger|2|petr", "org.telegram.messenger", "Пётр", "Перезвони", 20_000,
        messages = listOf(NoticeMessage("Пётр", "Перезвони", 20_000)), canReply = false,
    )

    private fun messenger(dev: FakeDeviceController, gate: FakeUserGate, shade: Shade, local: Boolean = true) = ToolExecutor(
        dev, gate, registry = { d -> ToolRegistry.modules(d) + MessengerModule(shade, d.gate) { local } },
    )

    @Test fun aReplyShowsTheSenderAndTheTextOnItsCardAndANoSendsNothing() = runTest {
        val dev = FakeDeviceController(listOf(home))
        val shade = Shade(listOf(masha, petr))
        val gate = FakeUserGate().apply { confirmResult = false }
        val model = NoModel()
        val no = loop(dev, gate, model, messenger(dev, gate, shade)).say("Ответь Маше, что буду через десять минут")
        assertEquals(no.toString(), TaskStatus.FAILED, no.status)
        val (category, card) = gate.confirms.single()
        assertEquals(RiskCategory.SEND, category)
        assertTrue(card, "Маша Иванова" in card && "WhatsApp" in card && "Буду через десять минут" in card)
        assertTrue(shade.sent.isEmpty())

        gate.confirmResult = true
        val yes = loop(dev, gate, model, messenger(dev, gate, shade)).say("Ответь Маше, что буду через десять минут")
        assertEquals(yes.toString(), TaskStatus.COMPLETED, yes.status)
        assertEquals(listOf("0|com.whatsapp|1|masha" to "Буду через десять минут"), shade.sent)
        assertEquals("Ответ для Маша Иванова (WhatsApp) передан приложению: «Буду через десять минут».", yes.summary)
        assertEquals(0, model.calls)
        // Nothing on the screen was touched.
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("tap(") || it.startsWith("setText(") })
    }

    @Test fun aReplyToSomeoneWhoDidNotWriteOrCannotBeAnsweredIsHonest() = runTest {
        val dev = FakeDeviceController(listOf(home))
        val shade = Shade(listOf(masha, petr))
        val gate = FakeUserGate()
        val nobody = loop(dev, gate, NoModel(), messenger(dev, gate, shade)).say("Ответь Ивану, что перезвоню")
        assertEquals(TaskStatus.FAILED, nobody.status)
        assertTrue(nobody.note, nobody.note.orEmpty().startsWith("В уведомлениях нет нового сообщения от «Ивану»"))
        val noButton = loop(dev, gate, NoModel(), messenger(dev, gate, shade)).say("Ответь Петру, что перезвоню")
        assertEquals(TaskStatus.FAILED, noButton.status)
        assertTrue(noButton.note, "нет кнопки ответа" in noButton.note.orEmpty())
        assertTrue(gate.confirms.isEmpty())
        assertTrue(shade.sent.isEmpty())
    }

    @Test fun onACloudModelTheReplyByNameIsTheModelsAndSendsNothingByItself() = runTest {
        val dev = FakeDeviceController(listOf(home))
        val shade = Shade(listOf(masha))
        val gate = FakeUserGate()
        val model = NoModel()
        loop(dev, gate, model, messenger(dev, gate, shade, local = false)).say("Ответь Маше, что буду через десять минут")
        assertEquals(1, model.calls)
        assertTrue(shade.sent.isEmpty())
        assertTrue(gate.confirms.isEmpty())
    }

    // ---- 10. «прочитай документ»: the text in parts; no document: said so -----------------------------------------------------

    private val sentence = "Договор поставки зелёного кофе заключён между сторонами на один год и продлевается автоматически."

    private fun document(lines: Int) = screen(
        pdf,
        node(null, 40, 0, desc = "Назад", cls = "android.widget.ImageButton", right = 120),
        node("Договор.pdf", 40, 1, left = 150, right = 800),
        *List(lines) { k -> node("$sentence Пункт ${k + 1}.", 200 + k * 110, k + 2, clickable = false) }.toTypedArray(),
    )

    @Test fun aDocumentOnTheScreenIsReadInPartsAndOnWithReadOn() = runTest {
        val dev = FakeDeviceController(listOf(document(12)))
        val book = SkillBook()
        val model = NoModel()
        val first = loop(dev, FakeUserGate(), model, book = book).say("Прочитай документ")
        assertEquals(first.toString(), TaskStatus.COMPLETED, first.status)
        assertTrue(first.summary, first.summary.startsWith("Договор.pdf\n$sentence Пункт 1."))
        assertTrue(first.summary, first.summary.endsWith("Скажите «читай дальше», чтобы продолжить."))
        assertTrue(first.summary.length < 700)
        assertFalse("Назад" in first.summary)
        val next = loop(dev, FakeUserGate(), model, book = book).say("Читай дальше")
        assertEquals(TaskStatus.COMPLETED, next.status)
        assertTrue(next.summary, next.summary.contains("Пункт ") && !next.summary.contains("Пункт 1."))
        assertEquals(0, model.calls)
    }

    @Test fun noDocumentOnTheScreenIsSaidHonestly() = runTest {
        val dev = FakeDeviceController(listOf(screen("com.android.launcher3", node("Телефон", 400, 0), node("Камера", 400, 1, left = 300))))
        val done = loop(dev, FakeUserGate(), NoModel()).say("Прочитай этот файл")
        assertEquals(TaskStatus.FAILED, done.status)
        assertEquals("На экране не вижу текста документа: сначала откройте документ или файл. В скане или на фото текста для чтения нет.", done.note)
        val more = loop(dev, FakeUserGate(), NoModel()).say("читай дальше")
        assertEquals(TaskStatus.FAILED, more.status)
    }
}
