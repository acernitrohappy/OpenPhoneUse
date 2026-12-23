package com.phoneuse.agent.skills

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.RunEvidence
import com.phoneuse.agent.ServiceUnavailableException
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.i18n.tr
import com.phoneuse.risk.BankAppPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.FlowCollector

/**
 * GOLOS K86: the owner's paths by their words, before any model call: «смотри и запомни» … «готово» (a demonstration),
 * «запомни как <фраза>» (the last path: a run's or a demonstration's), «какие пути ты знаешь», «забудь путь …» (with a
 * «да»), and a saved path by its phrase or a close one. Nothing is kept without the owner's explicit words (K59).
 *
 * A saved path runs through [SkillEngine]: every step through the run's [ToolExecutor], so a send, a call, a payment
 * or a deletion asks on its card as ever, and a recorded path never answers a card for the owner. A step whose element
 * is not on the screen stops it: with a model the task goes on with the model ([handoff]), without one the owner hears
 * where it broke.
 */
internal class SavedPaths(
    private val executor: ToolExecutor,
    private val evidence: RunEvidence,
    private val book: SkillBook,
    private val lookWaitMs: Int = SkillEngine.LOOK_WAIT_MS,
    /** A model can take the task when a path breaks (false: none is set up, K85/K86). */
    private val modelReady: Boolean = true,
) {
    /** «открывать домофон»: an action's name. */
    private val INFINITIVE = Regex("^[а-яё]+(?:ть|ти|чь|ться|тись)(?![а-яё])", RegexOption.IGNORE_CASE)

    /** For the model when a saved path broke on the way (null: none did): what was done and where it stopped. */
    var handoff: String? = null
        private set

    private fun has(tool: String): Boolean = tool !in executor.unavailable && executor.specs.any { it.name == tool }

    /** The owner's words about paths, then a saved path by its own phrase (or the phrase with its text). */
    suspend fun FlowCollector<AgentEvent>.perform(message: String): AgentEvent.Finished? {
        val pending = book.pending?.takeIf { PathDemo.clock() - it.at <= PathPending.TTL_MS }
        if (pending == null) book.pending = null
        val ask = PathPhrases.parse(message, recording = PathDemo.open, answering = pending != null)
        if (pending != null && ask != PathPhrases.Ask.Yes && ask != PathPhrases.Ask.No) book.pending = null
        when (ask) {
            is PathPhrases.Ask.Teach -> return teach(ask)
            PathPhrases.Ask.Finish -> return finish()
            is PathPhrases.Ask.Save -> save(ask)?.let { return it }
            PathPhrases.Ask.List -> return done(list())
            is PathPhrases.Ask.Forget -> return forget(ask.title)
            PathPhrases.Ask.Yes -> return answer(pending!!, yes = true)
            PathPhrases.Ask.No -> return answer(pending!!, yes = false)
            null -> Unit
        }
        val m = PathMatch.best(message, book.saved()) ?: return null
        if (m.score < 1.0) return null
        return runSaved(m.skill, m.text)
    }

    /**
     * A close wording of a saved path («отметить посещаемость» for «отметь посещаемость»): run when sure, else asked
     * «да / нет» (K71's question). Only where no quick command reads [message].
     */
    suspend fun FlowCollector<AgentEvent>.close(message: String): AgentEvent.Finished? {
        if (QuickIntent.parse(message) != null || QuickIntent.compound(message) != null) return null
        val m = PathMatch.best(message, book.saved()) ?: return null
        if (m.sure) return runSaved(m.skill, m.text)
        FuzzyAsk.askPhrase(RUN_WORD + m.skill.title)
        return AgentEvent.Finished(tr("Repeat the path «${m.skill.title}»? Yes or no.", "«${m.skill.title}» 경로를 다시 할까요? 예 또는 아니요."), false, TaskStatus.COMPLETED)
    }

    // ---- the demonstration ---------------------------------------------------------------------------------------------

    private fun teach(ask: PathPhrases.Ask.Teach): AgentEvent.Finished {
        PathDemo.start(ask.title, ask.withText)
        book.lastPlan = null
        book.lastFromPath = false
        return done(tr("Show me. Say «done» when you finish.", "보여 주세요. 끝나면 «완료»라고 말해 주세요."))
    }

    private suspend fun finish(): AgentEvent.Finished {
        val r = PathDemo.finish()
        val labels = labels(r.skill)
        // A banking app by its name only (the recording knew its package): its part is not kept either.
        val banks = r.banks.toMutableList()
        val skill = r.skill?.let { withoutBanks(it, labels, banks) }
        val notes = notes(banks, r.secret, r.typed && !r.withText, r.title)
        if (skill == null) {
            return failed(
                tr("I did not record any steps. Say «watch and learn» and show me again.", "기록한 단계가 없어요. «보고 배워»라고 말하고 다시 보여 주세요.") +
                    notes.joinToString("") { " $it" },
            )
        }
        val shown = tr("Recorded ${skill.steps.size} steps: ${PathBuild.say(skill, { labels[it] })}.", "${skill.steps.size}단계를 기록했어요: ${PathBuild.say(skill, { labels[it] })}.")
        val question = if (r.title != null) {
            book.pending = PathPending.Keep(skill.copy(title = r.title), r.withText, PathDemo.clock())
            tr("Save it as «${r.title}»? Say yes or no.", "«${r.title}»(으)로 저장할까요? 예 또는 아니요로 말해 주세요.")
        } else {
            book.lastPlan = skill
            book.lastFromPath = true
            tr("What should I call it? Say: remember as <phrase>.", "이름을 뭐라고 할까요? «<문구>로 기억해»라고 말해 주세요.")
        }
        return done((listOf(shown) + notes + question).joinToString(" "))
    }

    private fun notes(banks: List<String>, secret: Boolean, typedNotKept: Boolean, title: String?): List<String> = listOfNotNull(
        if (banks.isNotEmpty()) tr("I did not record in the banking app: Lucirion Voice does not operate banking apps.", "은행 앱에서는 기록하지 않았어요: Lucirion Voice는 은행 앱을 조작하지 않아요.") else null,
        if (secret) tr("Passwords and codes were not recorded.", "비밀번호와 코드는 기록하지 않았어요.") else null,
        if (typedNotKept) {
            val name = title ?: tr("<phrase>", "<문구>")
            tr(
                "The typed text is not kept: the path stops before it. To keep typing as a blank to fill in, say «remember as $name with text».",
                "입력한 텍스트는 저장하지 않아요: 경로는 그 앞에서 끝나요. 입력을 빈칸으로 남기려면 «$name 텍스트와 함께 기억해»라고 말해 주세요.",
            )
        } else {
            null
        },
    )

    /** Launcher names of the apps [skill] opens (package → name). */
    private suspend fun labels(skill: Skill?): Map<String, String> {
        val out = HashMap<String, String>()
        for (s in skill?.steps.orEmpty()) {
            if (s !is SkillStep.OpenApp || s.app in out) continue
            val label = try {
                executor.labelOf(s.app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceUnavailableException) {
                null
            } catch (e: Exception) {
                null
            }
            if (label != null) out[s.app] = label
        }
        return out
    }

    /** [skill] without the part in an app that is a bank by its launcher name ([banks] gets it); null: nothing left. */
    private fun withoutBanks(skill: Skill, labels: Map<String, String>, banks: MutableList<String>): Skill? {
        val kept = ArrayList<SkillStep>()
        var inBank = false
        for (s in skill.steps) {
            if (s is SkillStep.OpenApp) {
                inBank = BankAppPolicy.isBlocked(s.app, labels[s.app])
                if (inBank) banks += s.app
            }
            if (!inBank) kept += s
        }
        if (kept.size == skill.steps.size) return skill
        if (kept.firstOrNull() !is SkillStep.OpenApp || kept.none { it !is SkillStep.OpenApp }) return null
        return skill.copy(steps = kept)
    }

    // ---- keeping and forgetting ----------------------------------------------------------------------------------------

    /** «Запомни как X»: the demonstration still open, else the last path; null when there is none (not a path's words). */
    private suspend fun save(ask: PathPhrases.Ask.Save): AgentEvent.Finished? {
        val recorded = PathDemo.open || book.lastFromPath
        val skill = if (PathDemo.open) {
            val r = PathDemo.finish()
            val labels = labels(r.skill)
            r.skill?.let { withoutBanks(it, labels, r.banks.toMutableList()) }
                ?: return failed(tr("I did not record any steps. Say «watch and learn» and show me again.", "기록한 단계가 없어요. «보고 배워»라고 말하고 다시 보여 주세요."))
        } else {
            // K93: «запомни, как открывать домофон» with nothing shown yet: the owner means to show it now.
            book.lastPlan ?: return if (INFINITIVE.containsMatchIn(ask.title)) teach(PathPhrases.Ask.Teach(ask.title, ask.withText)) else null
        }
        // K59: the model's whole plan is kept as it is, as «запомни как навык …» keeps it.
        return keep(skill, ask.title, ask.withText || !recorded)
    }

    private fun keep(skill: Skill, title: String, withText: Boolean): AgentEvent.Finished {
        val kept = PathBuild.forSave(skill, withText) ?: return failed(tr(
            "There is nothing to keep before the typed text. Say «remember as $title with text» to keep typing as a blank to fill in.",
            "입력 전까지는 저장할 단계가 없어요. 입력을 빈칸으로 남기려면 «$title 텍스트와 함께 기억해»라고 말해 주세요.",
        ))
        val named = kept.copy(title = title.trim(), id = SkillJson.slug(title))
        if (!book.keep(named)) return failed(tr("Could not save the path.", "경로를 저장하지 못했어요."))
        book.lastPlan = null
        book.lastFromPath = false
        book.pending = null
        val cut = !withText && kept.steps.size < skill.steps.size
        val base = tr(
            "Remembered the path «${named.title}» (${named.steps.size} steps). Say «${named.title}» to repeat it.",
            "경로 «${named.title}»을(를) 기억했어요 (${named.steps.size}단계). 다시 하려면 «${named.title}»이라고 말해 주세요.",
        )
        val typed = if (PathBuild.TEXT in named.params) {
            " " + tr("Say the text after the phrase: «${named.title} <text>».", "문구 뒤에 텍스트를 말해 주세요: «${named.title} <텍스트>».")
        } else {
            ""
        }
        val note = if (cut) " " + tr("It stops before the typed text.", "입력 전에서 끝나요.") else ""
        return done(base + typed + note)
    }

    private fun list(): String {
        val own = book.saved()
        if (own.isEmpty()) return tr("I don't know any paths yet. Say «watch and learn» and show me.", "아직 아는 경로가 없어요. «보고 배워»라고 말하고 보여 주세요.")
        val names = own.joinToString(", ") { "«${it.title}»" }
        return tr(
            "Paths I know: $names. Say a path's phrase to repeat it, or «forget path <phrase>».",
            "제가 아는 경로: $names. 다시 하려면 경로의 문구를, 지우려면 «경로 잊어 <문구>»라고 말해 주세요.",
        )
    }

    private fun forget(title: String): AgentEvent.Finished {
        val skill = book.saved().firstOrNull { it.id == SkillJson.slug(title) }
            ?: PathMatch.best(title, book.saved())?.takeIf { it.sure }?.skill
            ?: return failed(tr("I don't know the path «$title».", "«$title» 경로를 몰라요.") + " " + list())
        book.pending = PathPending.Forget(skill.title, PathDemo.clock())
        return done(tr("Delete the path «${skill.title}»? Say yes or no.", "«${skill.title}» 경로를 지울까요? 예 또는 아니요로 말해 주세요."))
    }

    private fun answer(p: PathPending, yes: Boolean): AgentEvent.Finished {
        book.pending = null
        return when (p) {
            is PathPending.Keep -> if (yes) keep(p.skill, p.skill.title, p.withText) else done(tr("OK, I did not keep it.", "알겠어요, 저장하지 않았어요."))
            is PathPending.Forget -> when {
                !yes -> done(tr("OK, I kept the path «${p.title}».", "알겠어요, «${p.title}» 경로를 남겨 뒀어요."))
                book.delete(p.title) -> done(tr("Deleted the path «${p.title}».", "«${p.title}» 경로를 지웠어요."))
                else -> failed(tr("Could not delete the path «${p.title}».", "«${p.title}» 경로를 지우지 못했어요."))
            }
        }
    }

    // ---- running -------------------------------------------------------------------------------------------------------

    /** Runs the saved [skill] ([text]: the owner's text for its typed step). Null: handed to the model ([handoff]). */
    suspend fun FlowCollector<AgentEvent>.runSaved(skill: Skill, text: String?): AgentEvent.Finished? {
        if (!has("open_app")) return null
        val params = if (PathBuild.TEXT in skill.params) {
            val t = text ?: return failed(tr(
                "The path «${skill.title}» types text: say «${skill.title}» and the text after it.",
                "«${skill.title}» 경로는 텍스트를 입력해요: «${skill.title}» 뒤에 텍스트를 말해 주세요.",
            ))
            mapOf(PathBuild.TEXT to t)
        } else {
            emptyMap()
        }
        val out = with(SkillEngine(executor, evidence, null, lookWaitMs)) { run(skill, params) }
        if (out.ok) {
            return AgentEvent.Finished(
                tr("Done: the path «${skill.title}», ${skill.steps.size} steps.", "완료: «${skill.title}» 경로, ${skill.steps.size}단계."),
                stayInApp = true, status = TaskStatus.COMPLETED,
            )
        }
        val at = out.failedAt ?: 1
        when (out.why) {
            // The owner's own «нет» on a card, or a bank: never handed on.
            SkillEngine.Why.CANCELLED, SkillEngine.Why.BANK -> return failed(SkillPath.stopNote(skill.title, out))
            else -> Unit
        }
        if (modelReady) {
            handoff = handoffNote(skill, out, params)
            return null
        }
        return failed(broken(skill.title, at, skill.steps.getOrNull(at - 1), out))
    }

    private fun handoffNote(skill: Skill, out: SkillEngine.Outcome, params: Map<String, String>): String {
        val all = skill.steps.mapIndexed { i, s -> "${i + 1}. ${SkillEngine.describe(s, params)}" }.joinToString("\n")
        return "The owner's saved path «${skill.title}» stopped at step ${out.failedAt} of ${out.total}: ${out.detail}. " +
            "Steps done: ${out.done.size}. The whole path was:\n$all\nGo on with the task from the current screen with single steps."
    }

    companion object {
        /** The words a saved path runs by in K71's question («навык <фраза>», read by [SkillPhrases]). */
        const val RUN_WORD = "навык "

        /** «Путь «X» сломался на шаге N: нет кнопки «Y». Покажите заново: смотри и запомни». */
        fun broken(title: String, at: Int, step: SkillStep?, out: SkillEngine.Outcome): String {
            val find = when (step) {
                is SkillStep.Tap -> step.find.takeIf { !step.byPoint }
                is SkillStep.ScrollUntil -> step.find
                is SkillStep.Type -> step.find
                else -> null
            }
            return if (out.why == SkillEngine.Why.NOT_FOUND && find != null) {
                if (step is SkillStep.Type) {
                    tr(
                        "The path «$title» broke at step $at: there is no field «${find.shown}». Show me again: watch and learn.",
                        "«$title» 경로가 $at 단계에서 멈췄어요: «${find.shown}» 입력란이 없어요. 다시 보여 주세요: 보고 배워.",
                    )
                } else {
                    tr(
                        "The path «$title» broke at step $at: there is no button «${find.shown}». Show me again: watch and learn.",
                        "«$title» 경로가 $at 단계에서 멈췄어요: «${find.shown}» 버튼이 없어요. 다시 보여 주세요: 보고 배워.",
                    )
                }
            } else {
                tr(
                    "The path «$title» broke at step $at: ${out.detail}. Show me again: watch and learn.",
                    "«$title» 경로가 $at 단계에서 멈췄어요: ${out.detail}. 다시 보여 주세요: 보고 배워.",
                )
            }
        }
    }

    private fun done(summary: String) = AgentEvent.Finished(summary, false, TaskStatus.COMPLETED)

    private fun failed(why: String) = AgentEvent.Finished("", false, TaskStatus.FAILED, why)
}
