package com.phoneuse.agent.skills

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.MessengerGuard
import com.phoneuse.agent.QuickApps
import com.phoneuse.agent.QuickIntent
import com.phoneuse.agent.RunEvidence
import com.phoneuse.agent.ServiceUnavailableException
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.i18n.tr
import com.phoneuse.risk.BankAppPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.FlowCollector

/**
 * GOLOS K59: the user's message done by a skill, before any model call (as the K43 quick commands): «запомни как навык
 * …», «мои навыки», «удали навык …», «навык …», and the built-in paths («найди в ютубе котиков», «найди в настройках
 * Bluetooth», «открой чат с Иваном в ватсапе»). Every step goes through the run's [ToolExecutor] ([SkillEngine]).
 *
 * [perform] returns the run's end, or null when the message is not a skill's or is better left to its usual way (the
 * app is not installed or not clear, a bank app): null only before any step ran. A skill that stops on the way ends with
 * the honest «навык не прошёл на шаге N: …», never «готово».
 */
internal class SkillPath(
    private val executor: ToolExecutor,
    private val evidence: RunEvidence,
    private val book: SkillBook,
    private val lookWaitMs: Int = SkillEngine.LOOK_WAIT_MS,
    /** K70: the pause between two likes or reactions (tests pass a recorder). */
    private val pause: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    /** K86: a model can take a task whose saved path broke (false: none is set up). */
    private val modelReady: Boolean = true,
) {
    /** K86: the owner's paths («смотри и запомни», «запомни как …», a saved path by its phrase). */
    private val paths = SavedPaths(executor, evidence, book, lookWaitMs, modelReady)

    /** K86: a saved path broke on the way and a model is there: the note for it (null: none did). */
    val handoff: String? get() = paths.handoff ?: unopened

    /** K90 (E1): a settings page the skill did not find or open, for the model. */
    private var unopened: String? = null

    /** K102 [ownOnly]: only the owner's saved paths (the request is another messenger's, see OtherMessenger). */
    suspend fun FlowCollector<AgentEvent>.perform(message: String, ownOnly: Boolean = false): AgentEvent.Finished? {
        // K86: the owner's own paths first: their words, and a path by its own phrase.
        with(paths) { perform(message) }?.let { return it }
        if (paths.handoff != null || ownOnly) return null
        // K70: likes in Instagram's feed, 🔥 on stories or on named Direct chats: one card for the series, then the code.
        ReactPhrases.parse(message)?.let { ask -> with(FeedReactPath(executor, evidence, lookWaitMs, pause)) { perform(ask) }?.let { return it } }
        // K86: a close wording of a saved path, where nothing else reads the message.
        val ask = SkillPhrases.parse(message) ?: return with(paths) { close(message) }
        // The quick commands keep their own phrases (K43–K56): a built-in path only where none of them applies.
        if (ask.isBuiltin() && (QuickIntent.parse(message).let { it != null && it !is QuickIntent.OpenApp } || ask !is SkillPhrases.Ask.AppSearch && QuickIntent.compound(message) != null)) return null
        // K67: a web search, the map around, a reply from a notification, a document read: the system's own ways.
        if (ask.isSystem()) return with(AnyAppPath(executor, evidence, book, lookWaitMs)) { perform(ask) }
        if (!has("open_app") && ask.isBuiltin()) return null
        return when (ask) {
            is SkillPhrases.Ask.Save -> save(ask.title)
            SkillPhrases.Ask.List -> done(list())
            is SkillPhrases.Ask.Delete -> delete(ask.title)
            is SkillPhrases.Ask.Run -> runNamed(ask.title)
            is SkillPhrases.Ask.Settings -> run(SkillBook.Builtin.settings, mapOf("section" to ask.section), tr("Opened in settings: «${ask.section}».", "설정에서 열었어요: «${ask.section}»."), toModel = true)
            is SkillPhrases.Ask.WhatsAppChat -> whatsApp(ask)
            is SkillPhrases.Ask.AppSearch -> search(ask)
            else -> null
        }
    }

    private fun SkillPhrases.Ask.isBuiltin() =
        this is SkillPhrases.Ask.Settings || this is SkillPhrases.Ask.WhatsAppChat || this is SkillPhrases.Ask.AppSearch || isSystem()

    private fun SkillPhrases.Ask.isSystem() =
        this is SkillPhrases.Ask.WebSearch || this is SkillPhrases.Ask.Nearby || this is SkillPhrases.Ask.Reply ||
            this == SkillPhrases.Ask.ReadDocument || this == SkillPhrases.Ask.ReadMore

    private fun has(tool: String): Boolean = tool !in executor.unavailable && executor.specs.any { it.name == tool }

    // ---- the user's own skills ---------------------------------------------------------------------------------------

    private fun save(title: String): AgentEvent.Finished {
        if (book.lastPlan == null) {
            return failed(tr(
                "There is no finished plan to remember yet: ask me to do the task first, then say «remember as skill <name>».",
                "기억할 완료된 계획이 아직 없어요. 먼저 작업을 시킨 뒤 «스킬로 기억해 <이름>»이라고 말해 주세요.",
            ))
        }
        val saved = book.saveLast(title) ?: return failed(tr("Could not save the skill.", "스킬을 저장하지 못했어요."))
        return done(tr(
            "Remembered the skill «${saved.title}» (${saved.steps.size} steps). Say «skill ${saved.title}» to run it again.",
            "스킬 «${saved.title}»을(를) 기억했어요 (${saved.steps.size}단계). 다시 하려면 «스킬 ${saved.title}»이라고 말해 주세요.",
        ))
    }

    private fun list(): String {
        val builtin = book.builtins().joinToString(", ") { SkillBook.Builtin.shown(it.id) }
        val own = book.saved().joinToString(", ") { "«${it.title}»" }
        return if (own.isEmpty()) {
            tr("Skills: built in — $builtin. You have not saved any of your own yet.", "스킬: 기본 — $builtin. 직접 저장한 스킬은 아직 없어요.")
        } else {
            tr("Skills: built in — $builtin; yours — $own. Say «skill <name>» to run one or «delete skill <name>».", "스킬: 기본 — $builtin; 내 스킬 — $own. 실행하려면 «스킬 <이름>», 지우려면 «스킬 삭제 <이름>».")
        }
    }

    private fun delete(title: String): AgentEvent.Finished {
        val skill = book.find(title)
        return when {
            skill == null -> failed(tr("There is no skill «$title».", "«$title» 스킬이 없어요.") + " " + list())
            skill.builtin -> failed(tr("«$title» is built in and cannot be deleted.", "«$title»은(는) 기본 스킬이라 지울 수 없어요."))
            book.delete(skill.title) -> done(tr("Deleted the skill «${skill.title}».", "스킬 «${skill.title}»을(를) 지웠어요."))
            else -> failed(tr("Could not delete the skill «$title».", "«$title» 스킬을 지우지 못했어요."))
        }
    }

    private suspend fun FlowCollector<AgentEvent>.runNamed(title: String): AgentEvent.Finished? {
        val skill = book.find(title) ?: return failed(tr("There is no skill «$title».", "«$title» 스킬이 없어요.") + " " + list())
        // A built-in path needs its words («найди в настройках …»); by its name alone it has nothing to work with.
        if (skill.builtin) return failed(tr("«$title» is built in: say what to do, for example «find Bluetooth in settings».", "«$title»은(는) 기본 스킬이에요. 무엇을 할지 말해 주세요."))
        if (!has("open_app")) return null
        // K86: the owner's saved path (a demonstration or a run's) checks every step and says where it broke.
        return with(paths) { runSaved(skill, null) }
    }

    // ---- the built-in paths ------------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.whatsApp(ask: SkillPhrases.Ask.WhatsAppChat): AgentEvent.Finished? {
        val forms = ask.forms + List(3) { "" }
        return run(
            SkillBook.Builtin.whatsAppChat, mapOf("name" to forms[0], "name2" to forms[1], "name3" to forms[2]),
            tr("Opened the chat «${ask.name}» in WhatsApp. Nothing was sent.", "왓츠앱에서 «${ask.name}» 채팅을 열었어요. 아무것도 보내지 않았어요."),
        )
    }

    private suspend fun FlowCollector<AgentEvent>.search(ask: SkillPhrases.Ask.AppSearch): AgentEvent.Finished? {
        val apps = try {
            executor.installedApps()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServiceUnavailableException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        // «найди в ютубе котиков»: the app is the first word, or the first two («в гугл картах кафе»).
        for (n in 1..2) {
            val (app, query) = SkillPhrases.split(ask.words, n) ?: continue
            val name = SkillPhrases.spokenApp(app)
            val one = (QuickApps.resolve(QuickIntent.OpenApp(name, settings = SkillEngine.isSettings(name)), apps) as? QuickApps.Found.One)?.app ?: continue
            if (BankAppPolicy.isBlocked(one.packageName, one.label)) return null
            // A messenger's search is a chat search: its own path (and its guard) is the model's.
            if (MessengerGuard.App.entries.any { it.owns(one.packageName) }) return null
            // K67 «… и включи»: in YouTube the first video is played and the playback checked.
            if (ask.play && one.packageName in VIDEO_APPS) {
                return run(
                    SkillBook.Builtin.videoPlay, mapOf("app" to one.packageName, "query" to query),
                    tr("Playing the first video for «$query» in «${one.label}».", "«${one.label}»에서 «$query» 첫 동영상을 재생하고 있어요."),
                )
            }
            val found = run(
                SkillBook.Builtin.appSearch, mapOf("app" to one.packageName, "query" to query),
                tr("Searched «$query» in «${one.label}»: the results are on the screen.", "«${one.label}»에서 «$query»을(를) 검색했어요. 결과가 화면에 있어요."),
            )
            // «… и включи» elsewhere: found, and said plainly that nothing was played.
            if (ask.play && found?.status == TaskStatus.COMPLETED) {
                return found.copy(summary = found.summary + " " + tr("I play the first video only in YouTube for now: choose one on the screen.", "첫 동영상 재생은 아직 YouTube에서만 해요. 화면에서 골라 주세요."))
            }
            return found
        }
        return null
    }

    // ---- running -------------------------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.run(skill: Skill, params: Map<String, String>, success: String, toModel: Boolean = false): AgentEvent.Finished? {
        val watch = if (skill.id == SkillBook.Builtin.TELEGRAM_SELF) MessengerGuard.Watch(MessengerGuard.Task.self()) else null
        val engine = SkillEngine(executor, evidence, watch, lookWaitMs)
        val out = with(engine) { run(skill, params) }
        if (out.ok) return AgentEvent.Finished(success, stayInApp = true, status = TaskStatus.COMPLETED)
        // Nothing ran (the app is not here, or several fit): the request goes its usual way.
        if (out.nothingRan) return null
        // K90 (E1): the page may be under another name or in another place: the model looks on from here, if there is one.
        if (toModel && modelReady && (out.why == SkillEngine.Why.NOT_FOUND || out.why == SkillEngine.Why.EXPECT)) {
            unopened = "The app searched the phone's Settings for «${params["section"].orEmpty()}» and did not open it (step ${out.failedAt} of ${out.total}: ${out.detail}). " +
                "Nothing was changed. Go on with the task from the current screen with single steps; if there is no such item, finish with success=false and say so."
            return null
        }
        return failed(stopNote(if (skill.builtin) SkillBook.Builtin.shown(skill.id) else skill.title, out))
    }

    private fun done(summary: String) = AgentEvent.Finished(summary, false, TaskStatus.COMPLETED)

    private fun failed(why: String) = AgentEvent.Finished("", false, TaskStatus.FAILED, why)

    companion object {
        /** K67: the apps whose first search result is a video the skill plays («найди в ютубе … и включи»). */
        val VIDEO_APPS = setOf("com.google.android.youtube", "app.revanced.android.youtube")

        /** «Навык «…» не прошёл на шаге 3 из 4: «Поиск» не найден. Дальше ничего не делал.» */
        fun stopNote(title: String, out: SkillEngine.Outcome): String = tr(
            "The skill «$title» stopped at step ${out.failedAt} of ${out.total}: ${out.detail}. Nothing more was done.",
            "스킬 «$title»이(가) ${out.total}단계 중 ${out.failedAt}단계에서 멈췄어요: ${out.detail}. 그 뒤로는 아무것도 하지 않았어요.",
        )
    }
}
