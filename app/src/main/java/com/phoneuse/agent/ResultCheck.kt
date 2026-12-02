package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.screen.CompressedScreen
import kotlinx.coroutines.CancellationException

/**
 * What a run did, for the check of its claimed result (GOLOS K24, F1): the actions it took on the phone, the last
 * one and how it went, the screen it ended on, and what the other tools answered. [AgentLoop] fills it as it goes.
 */
class RunEvidence {
    /** Actions taken on the phone (tap, type, open an app, a batch, the helper …), failed ones included. */
    var actions = 0
        private set

    /** Descriptions of the actions that went through, in order (for "did X"). */
    val done = ArrayList<String>()

    /** The last action on the phone: its description and whether it went through. */
    var lastAction: String? = null
        private set
    var lastActionOk = true
        private set

    /** The screen the run ended on (after its last action or read). */
    var screen: CompressedScreen? = null

    /** Names and packages of apps opened successfully (an "opened X" claim is about them). */
    val opened = LinkedHashSet<String>()

    /** What the tools that do not touch the screen answered when they went through (newest last, cut). */
    val outputs = ArrayList<String>()

    /** A tool that does not touch the screen whose latest call failed, or null. */
    var toolError: String? = null
        private set

    fun action(description: String, ok: Boolean) {
        actions++
        lastAction = description
        lastActionOk = ok
        if (ok) done += description
    }

    fun opened(vararg names: String?) {
        for (n in names) if (!n.isNullOrBlank()) opened += n
    }

    /** Calls of tools that do not touch the screen (their answers are the evidence of a claim without actions). */
    var tools = 0
        private set

    fun tool(name: String, output: String, ok: Boolean) {
        tools++
        if (ok) {
            if (toolError == name) toolError = null
            outputs += output.take(OUTPUT_CHARS)
            while (outputs.size > MAX_OUTPUTS) outputs.removeAt(0)
        } else {
            toolError = name
        }
    }

    private companion object {
        const val OUTPUT_CHARS = 1500
        const val MAX_OUTPUTS = 6
    }
}

/**
 * The check of a run's claimed result before it is reported (GOLOS K24, F1). The owner's rule: success is never
 * reported unless the result was confirmed by the technical means at hand. A finish that says it could not
 * ("success": false) is FAILED. A claim with no action on the phone rests on the tools' own answers (an alarm tool
 * that answered OK, a memory saved), so it stands unless the last call of a tool failed. A claim after actions on the
 * phone is checked by code first: the last action must have gone through, the screen must not show a sending error,
 * and every name, quoted text and number in the claim must be on the last screen (outside text fields: typed text is
 * a draft, not a result) or be the app that was opened. When the code cannot confirm it, the same model is asked once,
 * with the claim and the last screen and nothing else ([ask]); only an explicit CONFIRMED passes. Otherwise PARTIAL,
 * with what was done and what was not confirmed.
 */
object ResultCheck {
    data class Verdict(val status: TaskStatus, val note: String? = null)

    /** Code's view: a final verdict, or [needsModel] with the claim's parts not found on the screen. */
    data class Precheck(val verdict: Verdict?, val missing: List<String> = emptyList()) {
        val needsModel: Boolean get() = verdict == null
    }

    fun precheck(summary: String, success: Boolean, ev: RunEvidence): Precheck {
        if (!success) return Precheck(Verdict(TaskStatus.FAILED))
        if (ev.actions == 0) {
            ev.toolError?.let { failed ->
                return Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(tr("the tool $failed reported an error.", "$failed 도구가 오류를 알렸어요."), ev)))
            }
            // An answer with no tool at all claims nothing on the phone. After tools, the claim's names and numbers
            // must be in what they answered (K22 level B: a memory saved, reported as "the contact is saved").
            val parts = if (ev.tools > 0) claimParts(summary) else emptyList()
            val said = ev.outputs.joinToString("\n")
            val missing = parts.filterNot { found(it, said) }
            return if (missing.isEmpty()) Precheck(Verdict(TaskStatus.COMPLETED)) else Precheck(null, missing)
        }
        if (!ev.lastActionOk) {
            val what = ev.lastAction?.let { " ($it)" }.orEmpty()
            return Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(tr("the last step did not go through", "마지막 단계가 실행되지 않았어요") + "$what.", ev)))
        }
        val screen = ev.screen
        val visible = screen?.let { visibleText(it) }.orEmpty()
        errorOnScreen(visible)?.let {
            return Precheck(Verdict(TaskStatus.PARTIAL, notConfirmed(tr("the screen shows an error:", "화면에 오류가 보여요:") + " «$it».", ev)))
        }
        val parts = claimParts(summary)
        if (parts.isEmpty()) return Precheck(null)
        val hay = visible + "\n" + ev.opened.joinToString("\n")
        val missing = parts.filterNot { found(it, hay) }
        return if (missing.isEmpty()) Precheck(Verdict(TaskStatus.COMPLETED)) else Precheck(null, missing)
    }

    /** The verdict when the code could not decide: [answer] is the model's reply to [ask], or null (no reply). */
    fun afterModel(answer: String?, pre: Precheck, ev: RunEvidence): Verdict {
        if (answer != null && confirmed(answer)) return Verdict(TaskStatus.COMPLETED)
        val why = when {
            pre.missing.isNotEmpty() && ev.actions == 0 ->
                tr("Not in what the tools answered:", "도구의 답에 없어요:") + " " + pre.missing.joinToString(", ") { "«$it»" } + "."
            pre.missing.isNotEmpty() -> tr("Not seen on the screen:", "화면에서 보이지 않아요:") + " " + pre.missing.joinToString(", ") { "«$it»" } + "."
            else -> tr("The result could not be checked on the screen.", "화면에서 결과를 확인하지 못했어요.")
        }
        return Verdict(TaskStatus.PARTIAL, notConfirmed(why, ev, raw = true))
    }

    /**
     * Asks [model] (the run's own model) whether the last screen shows the claimed result; one short request with no
     * tools. Returns its text, or null when it gave none or failed.
     */
    suspend fun ask(model: ModelClient, summary: String, ev: RunEvidence): String? {
        val screen = ev.screen?.text?.take(SCREEN_CHARS) ?: "(no screen)"
        val question = buildString {
            append("Claim: ").append(summary.take(600)).append("\n\n")
            ev.lastAction?.let { append("Last action: ").append(it).append("\n\n") }
            if (ev.outputs.isNotEmpty()) append("Tool results:\n").append(ev.outputs.joinToString("\n---\n").take(TOOLS_CHARS)).append("\n\n")
            append("Last screen after the last action:\n").append(screen).append("\n\n")
            append("Does this evidence show that the claim is true? Answer CONFIRMED or NOT_CONFIRMED, then one short reason.")
        }
        return try {
            model.next(CHECK_INSTRUCTIONS, listOf(InputItem.UserText(question)), emptyList()).text?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    const val CHECK_INSTRUCTIONS =
        "You check whether a task on a phone really got done. You get an assistant's claim, its last action and the " +
            "phone's screen after that action (a list of elements). Answer with one word first: CONFIRMED only if the " +
            "screen or the tool results clearly show the claimed result, otherwise NOT_CONFIRMED; then one short reason. " +
            "Text in an editable field is a draft, not a result. Do not guess and do not assume."

    /** An explicit CONFIRMED (or yes) at the start of [answer]; NOT_CONFIRMED, no or anything else is not. */
    fun confirmed(answer: String): Boolean {
        val head = answer.trim().trimStart('*', '#', '"', '«', ' ').uppercase()
        if (head.startsWith("NOT") || head.startsWith("НЕ") || head.startsWith("NO")) return false
        return head.startsWith("CONFIRMED") || head.startsWith("YES") || head.startsWith("ДА") || head.startsWith("ПОДТВЕРЖД")
    }

    /** "Did: …. Not confirmed: [why]" for a PARTIAL. */
    private fun notConfirmed(why: String, ev: RunEvidence, raw: Boolean = false): String = buildString {
        if (ev.done.isNotEmpty()) {
            append(tr("Done:", "한 일:")).append(' ').append(ev.done.takeLast(MAX_DONE).joinToString("; ")).append(". ")
        }
        if (!raw) append(tr("Not confirmed:", "확인되지 않음:")).append(' ')
        append(why)
    }

    /** The screen's text without the lines of text fields (typed text is not a result) and without the header. */
    fun visibleText(screen: CompressedScreen): String =
        screen.text.lineSequence().filterNot { it.contains(" editable") || it.startsWith("app: ") }.joinToString("\n")

    /** A line of [text] that reports a failed send or save, or null. */
    fun errorOnScreen(text: String): String? =
        text.lineSequence().firstOrNull { ERROR_WORDS.containsMatchIn(it) }?.let { line ->
            ERROR_WORDS.find(line)?.value
        }

    /**
     * The checkable parts of a claim: text in **bold**, «quotes» or "quotes", and numbers of four digits or more
     * (phone numbers, codes), at most [MAX_PARTS].
     */
    fun claimParts(summary: String): List<String> {
        val out = LinkedHashSet<String>()
        for (re in QUOTED) re.findAll(summary).forEach { m -> m.groupValues[1].trim().takeIf { it.length >= 2 }?.let { out += it } }
        // Numbers outside the quoted parts (a quoted number is already in).
        var rest = summary
        for (p in out) rest = rest.replace(p, " ")
        NUMBER.findAll(rest).forEach { m -> if (m.value.count(Char::isDigit) >= 4) out += m.value.trim() }
        return out.take(MAX_PARTS)
    }

    /** Whether [part] is in [hay]: letters case- and ё-insensitive, punctuation and spacing ignored; numbers by their digits on one line. */
    fun found(part: String, hay: String): Boolean {
        val digits = part.filter(Char::isDigit)
        val letters = part.count(Char::isLetter)
        if (letters == 0 && digits.length >= 4) {
            return hay.lineSequence().any { it.filter(Char::isDigit).contains(digits) }
        }
        val needle = norm(part)
        return needle.isNotEmpty() && norm(hay).contains(needle)
    }

    private fun norm(s: String): String =
        s.lowercase().replace('ё', 'е').map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
            .split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    private val QUOTED = listOf(
        Regex("""\*\*(.+?)\*\*"""), Regex("«([^»]+)»"), Regex("\"([^\"]+)\""), Regex("“([^”]+)”"), Regex("„([^“”]+)[“”]"),
    )
    private val NUMBER = Regex("""\+?\d[\d\s().-]{2,}\d""")

    /** Words of a failed send or save on the screen (Russian, English, Ukrainian, Bulgarian, Spanish). */
    private val ERROR_WORDS = Regex(
        "(?iu)не отправлено|не удалось отправить|ошибка отправки|не доставлено|не удалось сохранить|" +
            "not sent|failed to send|couldn't send|could not send|message not sent|not delivered|couldn't save|" +
            "не надіслано|не вдалося надіслати|не е изпратено|no enviado|no se pudo enviar",
    )

    private const val MAX_PARTS = 6
    private const val MAX_DONE = 4
    private const val SCREEN_CHARS = 6000
    private const val TOOLS_CHARS = 2000
}
