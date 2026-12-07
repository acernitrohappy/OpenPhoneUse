package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.model.TokenEstimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** GOLOS K48: folding older steps for the phone's small window. */
class ContextFoldTest {
    private val steering = "User instruction: "

    private fun step(n: Int, output: String) = listOf(
        InputItem.AssistantText("step $n"),
        InputItem.FunctionCall("c$n", "tap", """{"index":$n}"""),
        InputItem.FunctionOutput("c$n", output),
    )

    @Test fun theTaskThePlanTheScreenAndTheUsersWordsStayTheRestBecomesOneSummary() {
        val input = ArrayList<InputItem>()
        input += InputItem.UserText("earlier chat")
        input += InputItem.AssistantText("earlier answer")
        input += InputItem.UserText("Открой настройки и найди сведения о телефоне")
        val taskAt = 2
        val starts = ArrayList<Int>()
        starts += input.size
        input += InputItem.FunctionCall("p", PlanModule.NAME, "{}")
        input += InputItem.FunctionOutput("p", "1. Settings [in_progress]")
        starts += input.size
        input += step(1, "OK: tapped\n[earlier screen: com.android.settings · Wi-Fi]")
        starts += input.size
        val screenAt = input.size + 2
        input += step(2, "OK: tapped\napp: com.android.settings | screen 1080x2400\n[0] TextView \"Об устройстве\" clickable (540,1823)")
        input += InputItem.UserText(steering + "быстрее")
        starts += input.size
        input += step(3, "OK: scrolled")
        starts += input.size
        input += step(4, "OK: tapped")
        val planAt = 4

        val keepFrom = starts[starts.size - 2]
        val r = ContextFold.fold(input, taskAt, keepFrom, screenAt, planAt, steering)!!
        val out = r.input
        // The earlier conversation and the task are untouched.
        assertEquals(input.subList(0, 3), out.subList(0, 3))
        val summary = (out[3] as InputItem.UserText).text
        assertTrue(summary, summary.startsWith(ContextFold.SUMMARY))
        assertTrue(summary, summary.contains("- tap {\"index\":1} → OK: tapped"))
        assertTrue(summary, summary.contains("- ${PlanModule.NAME}").not())
        assertTrue(summary, summary.contains("- said: step 1"))
        val texts = out.filterIsInstance<InputItem.UserText>().map { it.text }
        assertTrue(texts.contains(ContextFold.PLAN + "1. Settings [in_progress]"))
        assertTrue(texts.any { it.endsWith("[0] TextView \"Об устройстве\" clickable (540,1823)") })
        assertTrue(texts.contains(steering + "быстрее"))
        // The last two steps are whole, and no call is left without its result.
        assertEquals(input.subList(keepFrom, input.size), out.subList(out.size - (input.size - keepFrom), out.size))
        val calls = out.filterIsInstance<InputItem.FunctionCall>().map { it.callId }.toSet()
        assertEquals(calls, out.filterIsInstance<InputItem.FunctionOutput>().map { it.callId }.toSet())
        assertEquals(setOf("c3", "c4"), calls)
        // Indexes follow: the screen moved to its text, the task did not move.
        assertTrue((out[r.moved[screenAt]] as InputItem.UserText).text.contains("Об устройстве"))
        assertEquals(taskAt, r.moved[taskAt])
        assertEquals(out.size, r.moved[input.size])
        assertEquals(input[keepFrom], out[r.moved[keepFrom]])
    }

    @Test fun aSecondFoldCarriesTheFirstSummaryOnAndHistoryCanGo() {
        val input = ArrayList<InputItem>()
        input += InputItem.UserText("old question")
        input += InputItem.DeveloperText("memories")
        input += InputItem.UserText("task")
        input += InputItem.UserText(ContextFold.SUMMARY + "\n- tap {} → OK: first")
        input += step(5, "OK: fifth")
        val keepFrom = input.size
        input += step(6, "OK: sixth")
        val r = ContextFold.fold(input, 2, keepFrom, -1, -1, steering, dropHistory = true)!!
        val out = r.input
        assertEquals(InputItem.UserText(ContextFold.HISTORY_DROPPED), out[0])
        assertEquals(InputItem.DeveloperText("memories"), out[1])
        assertEquals(InputItem.UserText("task"), out[2])
        assertEquals(2, r.moved[2])
        val summary = (out[3] as InputItem.UserText).text
        assertEquals(1, out.count { it is InputItem.UserText && it.text.startsWith(ContextFold.SUMMARY) })
        assertTrue(summary, summary.contains("OK: first") && summary.contains("OK: fifth"))
        assertTrue(summary.indexOf("OK: first") < summary.indexOf("OK: fifth"))
    }

    @Test fun nothingToFoldIsNull() {
        val input = listOf(InputItem.UserText("task"), InputItem.FunctionCall("a", "tap", "{}"), InputItem.FunctionOutput("a", "OK"))
        assertNull(ContextFold.fold(input, 0, 1, -1, -1, steering))
        assertNull(ContextFold.fold(input, 0, 1, -1, -1, steering, dropHistory = true))
    }

    @Test fun digitsCountOneTokenEach() {
        // A screen line: the coordinates are most of its tokens.
        val line = "[12] TextView \"Об устройстве\" clickable (540,1823)"
        val digits = line.count { it.isDigit() }
        assertEquals(digits + (line.length - digits) / 3 + 1, TokenEstimate.tokens(line))
        assertTrue(TokenEstimate.tokens(line) > line.length / 3 + 1)
        assertEquals(ContextBudget.limit(16_384), ((16_384 - 1_024) * 0.75).toInt())
    }
}
