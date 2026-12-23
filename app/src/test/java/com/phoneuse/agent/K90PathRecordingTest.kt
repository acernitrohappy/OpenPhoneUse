package com.phoneuse.agent

import com.phoneuse.agent.skills.DemoEvent
import com.phoneuse.agent.skills.PathDemo
import com.phoneuse.agent.skills.PathLabel
import com.phoneuse.agent.skills.PathPending
import com.phoneuse.agent.skills.PathPhrases
import com.phoneuse.agent.skills.Selector
import com.phoneuse.agent.skills.Skill
import com.phoneuse.agent.skills.SkillJson
import com.phoneuse.agent.skills.SkillStep
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.voice.conversation.ConversationAction
import com.phoneuse.voice.conversation.ConversationMachine
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** GOLOS K90: the recording itself: its notification, its end, the home screens, the labels it keeps. */
class K90PathRecordingTest {
    private val now = longArrayOf(1_000_000L)
    private val app = "ru.school.diary"
    private val known = setOf(app, "com.whatsapp", "com.android.settings", "com.google.android.documentsui")

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        PathDemo.clear()
        PathDemo.clock = { now[0] }
    }

    @After fun restore() {
        Lang.choose(null)
        PathDemo.onState = null
        PathDemo.onNote = null
        PathDemo.homes = { emptySet() }
        PathDemo.clear()
        PathDemo.clock = { System.currentTimeMillis() }
    }

    private fun window(pkg: String) = PathDemo.feed(DemoEvent(DemoEvent.Kind.WINDOW, pkg, at = now[0]))
    private fun click(pkg: String, text: String?, id: String? = null) =
        PathDemo.feed(DemoEvent(DemoEvent.Kind.CLICK, pkg, listOfNotNull(text), viewId = id, at = now[0]))
    private fun tap(t: String) = SkillStep.Tap(Selector(text = listOf(t)))

    @Test fun theNotificationFollowsTheRecording() {
        val states = ArrayList<Boolean>()
        val notes = ArrayList<String>()
        PathDemo.onState = { states += it }
        PathDemo.onNote = { notes += it }
        PathDemo.start(null, false)
        PathDemo.halt(PathDemo.STOPPED_NOTE)
        PathDemo.halt(PathDemo.STOPPED_NOTE)
        assertEquals(listOf(true, false), states)
        assertEquals(listOf("Запись пути остановлена. Скажите «готово» или «запомни как <фраза>»."), notes)
        PathDemo.start(null, false)
        PathDemo.finish()
        PathDemo.start(null, false)
        now[0] += PathDemo.TTL_MS + 1
        PathDemo.expire()
        assertEquals(listOf(true, false, true, false, true, false), states)
        assertEquals(PathDemo.TIME_NOTE, notes.last())
        assertEquals(PathDemo.Cut.TIME, PathDemo.finish().cut)
    }

    @Test fun tooManyActionsEndTheRecordingAloud() {
        val notes = ArrayList<String>()
        PathDemo.onNote = { notes += it }
        PathDemo.start(null, false)
        window(app)
        repeat(500) { click(app, "Кнопка а$it") }
        assertFalse(PathDemo.recording)
        assertEquals(listOf(PathDemo.ACTIONS_NOTE), notes)
        assertEquals(PathDemo.Cut.ACTIONS, PathDemo.finish().cut)
    }

    @Test fun theHomeScreenIsTheOneTheSystemNames() {
        PathDemo.homes = { setOf("app.lawnchair") }
        PathDemo.start(null, false, known + "app.lawnchair")
        window("app.lawnchair"); click("app.lawnchair", "Дневник"); window(app); click(app, "Журнал")
        assertEquals(listOf(SkillStep.OpenApp(app), tap("Журнал")), PathDemo.finish().skill!!.steps)
    }

    @Test fun aFilePickerWithAnIconIsAWindowOverTheAppButAnAppFromTheHomeScreen() {
        val picker = "com.google.android.documentsui"
        PathDemo.start(null, false, known)
        window(app); click(app, "Прикрепить"); window(picker); click(picker, "справка.pdf"); window(app); click(app, "Сохранить")
        assertEquals(listOf(SkillStep.OpenApp(app), tap("Прикрепить"), tap("справка.pdf"), tap("Сохранить")), PathDemo.finish().skill!!.steps)
        PathDemo.start(null, false, known)
        window(app); click(app, "Журнал"); window("com.android.launcher3"); window(picker); click(picker, "Загрузки")
        assertEquals(listOf(SkillStep.OpenApp(app), tap("Журнал"), SkillStep.OpenApp(picker), tap("Загрузки")), PathDemo.finish().skill!!.steps)
        // A side bar's icon that led to another app is that app's opening.
        PathDemo.start(null, false, known)
        window(app); click(app, "Журнал"); click("com.coloros.smartsidebar", "WhatsApp"); window("com.whatsapp"); click("com.whatsapp", "Мама")
        assertEquals(listOf(SkillStep.OpenApp(app), tap("Журнал"), SkillStep.OpenApp("com.whatsapp"), tap("Мама")), PathDemo.finish().skill!!.steps)
    }

    @Test fun theSystemsBackButtonIsAStep() {
        PathDemo.start(null, false, known)
        window(app); click(app, "Оценки"); click("com.android.systemui", null, "com.android.systemui:id/back"); click(app, "Журнал")
        // A look into something and out is not part of the way (K86).
        assertEquals(listOf(SkillStep.OpenApp(app), tap("Журнал")), PathDemo.finish().skill!!.steps)
    }

    @Test fun endingWordsEndTheRecordingBeforeTheConversation() {
        fun heard(words: String, recording: Boolean): List<ConversationAction> {
            val m = ConversationMachine(8_000L) { recording }
            m.follow(0L)
            m.runEnded(1L)
            m.speechEnded(2L)
            return m.heard(words, 3L)
        }
        for (w in listOf("готово", "стоп", "хватит", "всё", "спасибо, всё")) {
            assertEquals(w, listOf(ConversationAction.Send(w)), heard(w, recording = true))
            assertEquals(w, PathPhrases.Ask.Finish, PathPhrases.parse(w, recording = true))
        }
        assertTrue(heard("хватит", recording = false).any { it is ConversationAction.End })
        assertEquals(PathPhrases.Ask.List, PathPhrases.parse("все пути", recording = true))
    }

    @Test fun deletingWordsDoNotSaveAPath() {
        val keep = PathPending.Keep(Skill("журнал", listOf(SkillStep.OpenApp(app), tap("Журнал"))), false, 0L)
        assertEquals(null, PathPhrases.parse("удали", answering = true, keep = keep))
        assertEquals(PathPhrases.Ask.No, PathPhrases.parse("не сохраняй", answering = true, keep = keep.copy(direct = false)))
        assertEquals(PathPhrases.Ask.Save("утро", false), PathPhrases.parse("да, запомни как утро", answering = true, keep = keep))
    }

    @Test fun onlyWhatChangesByItselfLeavesTheLabel() {
        assertEquals("Корзина", PathLabel.stable("Корзина (2)"))
        assertEquals("Чаты", PathLabel.stable("Чаты, 99+ непрочитанных"))
        assertEquals("Мама", PathLabel.stable("Мама, привет, 12:30"))
        for (whole in listOf("Иван, директор", "Математика, 7 класс", "Группа 7Б", "Урок 3", "12:30")) assertEquals(whole, PathLabel.stable(whole))
    }

    @Test fun theSpareIdIsStoredAndOldPathsAreRead() {
        val find = Selector(text = listOf("Журнал")).withSpare("$app:id/tab")
        val skill = Skill("журнал", listOf(SkillStep.OpenApp(app), SkillStep.Tap(find)))
        val back = SkillJson.parse(SkillJson.encode(skill), points = true)
        assertEquals("$app:id/tab", (back.steps[1] as SkillStep.Tap).find.spareId)
        val old = Json.parseToJsonElement("""{"title":"журнал","steps":[{"do":"open_app","app":"$app"},{"do":"tap","find":{"text":["Журнал"]}}]}""")
        assertEquals(skill.steps, SkillJson.parse(old, points = true).steps)
    }

    @Test fun theServiceShowsTheRecordingAndEndsItWithTheSetting() {
        val dir = listOf(File("src/main/java/com/phoneuse"), File("app/src/main/java/com/phoneuse")).first { it.isDirectory }
        val service = File(dir, "service/PhoneUseAccessibilityService.kt").readText()
        assertTrue("Notifier.pathRecording(this" in service && "Notifier.cancelPathRecording(this)" in service)
        assertTrue("if (!on) demo.halt(demo.QUICK_OFF_NOTE)" in service)
        assertTrue("ACTION_STOP_PATH -> if (signed(\"path\"))" in File(dir, "notify/NotifyActionReceiver.kt").readText())
    }
}
