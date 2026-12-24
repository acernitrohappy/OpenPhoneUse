package com.phoneuse.agent.skills

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.RunEvidence
import com.phoneuse.agent.ServiceUnavailableException
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.eyesfree.ScreenDescriber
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
        // K90: a path that was shown waits for its answer as long as it takes; a deletion's question grows old.
        val pending = book.pending?.takeIf { it is PathPending.Keep || PathDemo.clock() - it.at <= PathPending.TTL_MS }
        if (pending == null) book.pending = null
        val ask = PathPhrases.parse(message, recording = PathDemo.open, answering = pending != null, keep = pending as? PathPending.Keep)
        if (pending != null && ask != PathPhrases.Ask.Yes && ask != PathPhrases.Ask.No) {
            book.pending = (pending as? PathPending.Keep)?.copy(direct = false)
        }
        when (ask) {
            is PathPhrases.Ask.Teach -> return teach(ask)
            PathPhrases.Ask.Finish -> return finish()
            is PathPhrases.Ask.Save -> save(ask)?.let { return it }
            PathPhrases.Ask.List -> return done(list())
            PathPhrases.Ask.Again -> {
                val last = book.saved().lastOrNull() ?: return done(list())
                FuzzyAsk.askPhrase(RUN_WORD + last.title)
                return done(tr("Repeat the path «${last.title}»? Yes or no.", "«${last.title}» 경로를 다시 할까요? 예 또는 아니요."))
            }
            is PathPhrases.Ask.Forget -> return forget(ask.title)
            PathPhrases.Ask.Yes -> return answer(pending!!, yes = true)
            PathPhrases.Ask.No -> return answer(pending!!, yes = false)
            // K95: a plain «стоп» is not about a path: the quick commands answer it.
            null -> if (!modelReady && !PathDemo.open && QuickIntent.parse(message) != QuickIntent.Stop && PathPhrases.parse(message, recording = true) == PathPhrases.Ask.Finish) {
                return failed(tr("No path is being recorded now. Say «watch and learn» to begin.", "지금은 경로를 기록하고 있지 않아요. 시작하려면 «보고 배워»라고 말해 주세요."))
            }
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

    private suspend fun teach(ask: PathPhrases.Ask.Teach): AgentEvent.Finished {
        // K90: with the accessibility service off nothing of the demonstration would be seen: said now, not at «готово».
        val apps = try {
            executor.installedApps().map { it.packageName }.toSet().takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServiceUnavailableException) {
            return failed(tr(
                "I cannot watch: the Lucirion Voice accessibility service is off. Switch it on in the phone's Settings, Accessibility, then say «watch and learn» again.",
                "볼 수 없어요: Lucirion Voice 접근성 서비스가 꺼져 있어요. 휴대폰 설정의 접근성에서 켠 뒤 다시 «보고 배워»라고 말해 주세요.",
            ))
        } catch (e: Exception) {
            null
        }
        PathDemo.start(ask.title, ask.withText, apps)
        book.pending = null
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
        val notes = cutNotes(r) + notes(banks, r.secret, r.typed && !r.withText, r.title) +
            listOfNotNull(if (r.digits) tr("Touches on digits were not recorded: press them yourself.", "숫자를 누른 것은 기록하지 않았어요: 직접 눌러 주세요.") else null)
        if (skill == null) {
            return failed(
                nothing(r) +
                    notes.joinToString("") { " $it" },
            )
        }
        val shown = tr("Recorded ${skill.steps.size} steps: ${PathBuild.say(skill, { labels[it] })}.", "${skill.steps.size}단계를 기록했어요: ${PathBuild.say(skill, { labels[it] })}.")
        // K90: held for «запомни как …» whatever the answer to the question is.
        book.lastPlan = skill
        book.lastFromPath = true
        val question = if (r.title != null) {
            book.pending = PathPending.Keep(skill.copy(title = r.title), r.withText, PathDemo.clock())
            tr("Save it as «${r.title}»? Say yes or no.", "«${r.title}»(으)로 저장할까요? 예 또는 아니요로 말해 주세요.")
        } else {
            tr("What should I call it? Say: remember as <phrase>.", "이름을 뭐라고 할까요? «<문구>로 기억해»라고 말해 주세요.")
        }
        return done((listOf(shown) + notes + question).joinToString(" "))
    }

    /** K90: the recording ended by itself: what came after is not in it. */
    private fun cutNotes(r: PathDemo.Result): List<String> = listOfNotNull(when (r.cut) {
        PathDemo.Cut.ACTIONS -> tr("The recording broke off: there were too many actions, and the end is not in it.", "동작이 너무 많아 기록이 중간에 끊겼고 끝부분은 없어요.")
        PathDemo.Cut.TIME -> tr("The recording broke off after 15 minutes, and what came later is not in it.", "15분 뒤 기록이 끊겼고 그 뒤는 없어요.")
        null -> null
    })

    /** Why a demonstration made no path. */
    private fun nothing(r: PathDemo.Result): String = if (r.tooLong) {
        tr(
            "The path is too long: more than ${SkillJson.MAX_PATH_STEPS} steps. Show me a shorter one, or two paths instead of one.",
            "경로가 너무 길어요: ${SkillJson.MAX_PATH_STEPS}단계가 넘어요. 더 짧게 보여 주거나 둘로 나눠 주세요.",
        )
    } else {
        tr("I did not record any steps. Say «watch and learn» and show me again.", "기록한 단계가 없어요. «보고 배워»라고 말하고 다시 보여 주세요.")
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
        val held = PathDemo.open || PathDemo.held
        val recorded = held || book.lastFromPath
        var withText = ask.withText
        val skill = if (held) {
            val r = PathDemo.finish()
            val labels = labels(r.skill)
            withText = withText || r.withText
            r.skill?.let { withoutBanks(it, labels, r.banks.toMutableList()) } ?: return failed(nothing(r))
        } else {
            val asked = book.pending as? PathPending.Keep
            val last = book.lastPlan ?: asked?.skill
            if (last == null) {
                // K93: «запомни, как открывать домофон» with nothing shown yet: the owner means to show it now.
                if (INFINITIVE.containsMatchIn(ask.title)) return teach(PathPhrases.Ask.Teach(ask.title, ask.withText))
                // K90: without a model the words can mean nothing else: the real reason, not «модель не настроена».
                return if (modelReady) null else failed(tr("There is nothing to remember: show me the path first. Say «watch and learn».", "기억할 것이 없어요: 먼저 경로를 보여 주세요. «보고 배워»라고 말해 주세요."))
            }
            if (asked != null && asked.skill.steps == last.steps) withText = withText || asked.withText
            last
        }
        // K59: the model's whole plan is kept as it is, as «запомни как навык …» keeps it.
        return keep(skill, ask.title, withText || !recorded)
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
            is PathPending.Keep -> if (yes) {
                keep(p.skill, p.skill.title, p.withText)
            } else {
                if (book.lastPlan?.steps == p.skill.steps) book.lastPlan = null
                done(tr("OK, I did not keep it.", "알겠어요, 저장하지 않았어요."))
            }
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
        val out = with(SkillEngine(executor, evidence, null, lookWaitMs, recorded = true)) { run(skill, params) }
        if (out.ok) {
            // K90: the steps went through, and that is all the code knows: a last touch that did nothing, or an error on
            // the screen after it, is never «готово»; else the owner hears where the path stopped.
            val doubt = doubt(skill, out)
            if (doubt != null) return AgentEvent.Finished("", stayInApp = true, status = TaskStatus.PARTIAL, note = doubt)
            return AgentEvent.Finished(
                tr("Done: the path «${skill.title}», ${skill.steps.size} steps.", "완료: «${skill.title}» 경로, ${skill.steps.size}단계."),
                stayInApp = true, status = TaskStatus.COMPLETED, note = stoppedAt(out),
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

    /** K90: why the end of a path that went through all its steps is not to be taken for the result; null: nothing against it. */
    private fun doubt(skill: Skill, out: SkillEngine.Outcome): String? {
        val trouble = out.trouble
        val steps = skill.steps.size
        return when {
            trouble != null -> tr(
                "I went through all the steps of the path «${skill.title}» ($steps), but the screen says: «$trouble».",
                "«${skill.title}» 경로의 단계를 모두 거쳤지만($steps) 화면에 이렇게 나와요: «$trouble».",
            )
            out.unchanged -> {
                val last = (skill.steps.last() as SkillStep.Tap).let { if (it.byPoint) null else it.find.shown }
                if (last == null) {
                    tr(
                        "I went through all the steps of the path «${skill.title}» ($steps), but the last touch changed nothing on the screen.",
                        "«${skill.title}» 경로의 단계를 모두 거쳤지만($steps) 마지막 누르기 뒤 화면이 그대로예요.",
                    )
                } else {
                    tr(
                        "I went through all the steps of the path «${skill.title}» ($steps), but after the last button «$last» the screen did not change.",
                        "«${skill.title}» 경로의 단계를 모두 거쳤지만($steps) 마지막 버튼 «$last»을(를) 누른 뒤 화면이 그대로예요.",
                    )
                }
            }
            else -> null
        }
    }

    /** «Все шаги пройдены. Сейчас на экране: Дневник, Посещаемость отмечена.» */
    private suspend fun stoppedAt(out: SkillEngine.Outcome): String? {
        val screen = out.screen ?: return null
        val label = try {
            screen.packageName?.let { executor.labelOf(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val now = ScreenDescriber.nowLine(ScreenDescriber.read(screen, label, BankAppPolicy.isBlocked(screen.packageName, label)))
        return tr("All the steps are passed; I did not check the result itself.", "단계는 모두 거쳤고 결과 자체는 확인하지 않았어요.") + " " + now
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
