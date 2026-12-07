package com.phoneuse.diagnostics

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelTurn
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K51, S5: on the realme GT 6 the sandbox run took one model step and «finished without the right answer». The
 * kind of each reply is now kept (never its words): a model that answers at once and presses nothing is reported as
 * «модель не стала действовать» with the kind of its answer, and the engine actually used is shown.
 */
class K51SandboxTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private fun call(name: String) = InputItem.FunctionCall("c", name, "{}")

    @Test fun repliesAreClassifiedByTheirToolsOnly() {
        assertEquals(ModelSandbox.Reply.EMPTY, ModelSandbox.reply(ModelTurn(" ", emptyList(), null)))
        assertEquals(ModelSandbox.Reply.TEXT, ModelSandbox.reply(ModelTurn("Android 16", emptyList(), null)))
        assertEquals(ModelSandbox.Reply.FINISH, ModelSandbox.reply(ModelTurn(null, listOf(call("update_plan"), call("finish")), null)))
        assertEquals(ModelSandbox.Reply.ACTION, ModelSandbox.reply(ModelTurn(null, listOf(call("tap"), call("finish")), null)))
        assertEquals(ModelSandbox.Reply.QUESTION, ModelSandbox.reply(ModelTurn(null, listOf(call("ask_user")), null)))
        assertEquals(ModelSandbox.Reply.PLAN, ModelSandbox.reply(ModelTurn("план", listOf(call("update_plan")), null)))
    }

    @Test fun anAnswerAtOnceIsReportedAsNotActing() {
        val step = ModelSandbox.Step(26_000, 1940, empty = false, reply = ModelSandbox.Reply.TEXT)
        val o = ModelSandbox.Outcome(listOf(step), "Android 16", null, false, 0, 16384, 1645, 1722, backend = "GPU + vision", setting = "Авто")
        assertTrue(ModelSandbox.didNotAct(o))
        val r = ModelSandbox.result(o, 27_000)
        val text = r.lines.joinToString("\n") { it.text }
        assertEquals(CheckMark.WARN, r.mark)
        assertTrue(text, text.contains("Движок (фактически): GPU + vision · настройка: Авто"))
        assertTrue(text, text.contains("Ответы по шагам: text"))
        assertTrue(text, text.contains("Модель не стала действовать: ответила сразу (текст без вызова инструмента) и ничего не нажала"))
        assertFalse(text, text.contains("Android 16"))
        // A right number without a single tap is a guess, and still not acting.
        val guess = ModelSandbox.result(o.copy(answer = "Android 14", steps = listOf(step.copy(reply = ModelSandbox.Reply.FINISH))), 1)
        assertEquals(CheckMark.WARN, guess.mark)
        assertTrue(guess.lines.any { it.text.contains("finish без действий") && it.text.contains("наугад") })
    }

    @Test fun aRunThatActedIsJudgedByItsAnswer() {
        val steps = listOf(
            ModelSandbox.Step(9_000, 900, false, reply = ModelSandbox.Reply.ACTION),
            ModelSandbox.Step(9_000, 1200, false, reply = ModelSandbox.Reply.ACTION),
            ModelSandbox.Step(9_000, 1500, false, reply = ModelSandbox.Reply.FINISH),
        )
        val ok = ModelSandbox.Outcome(steps, "Версия Android: 14", null, false, 2, 16384, 1600, 1700, backend = "CPU", cpuRun = true)
        assertFalse(ModelSandbox.didNotAct(ok))
        val r = ModelSandbox.result(ok, 30_000)
        assertEquals(CheckMark.OK, r.mark)
        val text = r.lines.joinToString("\n") { it.text }
        assertTrue(text, text.contains("Движок (фактически): CPU"))
        assertTrue(text, text.contains("Прогон на процессоре для сравнения"))
        assertTrue(text, text.contains("action → action → finish"))
        val wrong = ModelSandbox.result(ok.copy(answer = "Android 2014"), 1)
        assertEquals(CheckMark.WARN, wrong.mark)
        assertTrue(wrong.lines.any { it.text.contains("без верного ответа") })
        assertTrue(ModelSandbox.rightAnswer("Android 14"))
        assertTrue(ModelSandbox.rightAnswer("14.0"))
        assertFalse(ModelSandbox.rightAnswer("2014"))
        assertFalse(ModelSandbox.rightAnswer("Android 145"))
        assertFalse(ModelSandbox.rightAnswer(null))
        // K52: the task is worded as the owner says one (S5 starts like a typed or spoken task), and is longer than a
        // one-goal request (GoalGuard reads only up to 80 characters), so the code never ends it after opening Settings.
        assertTrue(ModelSandbox.GOAL.length > 80)
        assertTrue(ModelSandbox.GOAL.contains("«О телефоне»") && ModelSandbox.GOAL.contains("«Версия Android»"))
    }

    @Test fun s6ShowsTheLibraryAndTheTask() {
        val stack = "Причина — CRASH_NATIVE (5), статус 11 (SIGSEGV)\nЗадача — во время задачи · мозг: на телефоне (GPU)\n" +
            "Трасса (начало)\nsignal SIGSEGV\n#00 libLiteRtClGlAccelerator.so (Run+4)\n#01 liblitertlm_jni.so"
        val (_, lines) = SelfCheck.journalLines(
            listOf(
                JournalEntry(1_700_000_000_000, "exit", "exit.CRASH_NATIVE", "Нативный сбой (библиотека C/C++) · во время задачи · мозг: на телефоне (GPU)", stack),
                JournalEntry(1_700_000_100_000, "exit", "exit.CRASH_NATIVE", "Нативный сбой (библиотека C/C++)", "Причина — CRASH_NATIVE (5), статус 6 (SIGABRT)"),
            ),
        )
        val crashed = lines.first { it.text.contains("во время задачи") }.text
        assertTrue(crashed, crashed.contains("во время задачи · мозг: на телефоне (GPU) · библиотека: libLiteRtClGlAccelerator.so · SIGSEGV"))
        val bare = lines.first { !it.text.contains("во время задачи") }.text
        assertTrue(bare, bare.contains("трасса недоступна · SIGABRT"))
    }
}
