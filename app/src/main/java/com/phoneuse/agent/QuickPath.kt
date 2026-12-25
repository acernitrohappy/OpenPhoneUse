package com.phoneuse.agent

import com.phoneuse.diagnostics.PhoneInfo
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.phone.AlarmTool
import com.phoneuse.risk.BankAppPolicy
import com.phoneuse.risk.SystemSwitch
import com.phoneuse.screen.CompressedScreen
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * GOLOS K43: runs a [QuickIntent] without the model. Every action goes through the run's own [ToolExecutor], so
 * nothing is skipped: RiskGuard and the confirmation cards (a call always asks on its CALL card, button only),
 * BankAppPolicy, the system switches (K35), LockedHandsFree (K40), the permission cards. The result is checked by the
 * same means as a model's claim: open_app by the screen read after the launch (K35's [GoalGuard.Goal.reachedBy]), an
 * alarm or a timer by the clock tool's own read-back and by the user's words ([ResultCheck.mismatch], K34), a call by
 * the call state the tool waits for. Only a confirmed result is COMPLETED.
 *
 * [perform] returns the run's end, or null when the request is better left to the model after all (an app that is not
 * installed, a bank app, «завтра» for a time still ahead today): null is returned only before any tool ran.
 * Ambiguity is answered by a short question without the model («Нашёл несколько: … Кому позвонить?»).
 */
internal class QuickPath(
    private val executor: ToolExecutor,
    private val evidence: RunEvidence,
    private val now: () -> ZonedDateTime = ZonedDateTime::now,
    /** K56: the phone's own facts (Build and the skin's system properties, as the self-check reads them), or null. */
    private val phone: () -> PhoneInfo? = { null },
    /** K84: the phone's storage, battery and RAM levels, or null (not read). */
    private val levels: () -> DeviceLevels? = { null },
) {
    private var seq = 0

    suspend fun FlowCollector<AgentEvent>.perform(intent: QuickIntent): AgentEvent.Finished? {
        // A tool this build or run does not have (a build without CALL_PHONE or READ_CONTACTS calls through the dialer's
        // screen, K20): the model's route, as before. Checked before anything runs.
        if (needs(intent).any { !has(it) }) return null
        return act(intent)
    }

    /** K96: [intent], a message or a call, to [person], the user's answer to «Кому?». */
    suspend fun FlowCollector<AgentEvent>.goOnWith(intent: QuickIntent, person: Person): AgentEvent.Finished? {
        if (needs(intent).any { !has(it) }) return null
        return when (intent) {
            is QuickIntent.Message -> message(intent, person)
            is QuickIntent.Call -> call(intent, person)
            else -> null
        }
    }

    /** The tools [intent] needs. */
    private fun needs(intent: QuickIntent): List<String> = when (intent) {
        QuickIntent.Time, QuickIntent.Date -> emptyList()
        is QuickIntent.OpenApp -> listOf("open_app")
        is QuickIntent.Alarm -> listOf("set_alarm")
        is QuickIntent.Timer -> listOf("set_timer")
        is QuickIntent.ReadMessages -> listOf(MessengerModule.READ)
        is QuickIntent.Call -> if (intent.number) listOf("call") else listOf("call", "find_contact")
        is QuickIntent.Flashlight -> listOf("flashlight")
        is QuickIntent.Volume -> if (intent.delta != null) listOf("set_volume", "device_status") else listOf("set_volume")
        // K50: with no text only a question is asked, and no tool runs.
        is QuickIntent.SendSelf -> if (intent.text.isBlank()) emptyList() else listOf("open_app", "tap", "type_text", "get_screen")
        // K56: told from the system; only without its facts the «О телефоне» page is opened instead (see [about]).
        QuickIntent.AboutPhone -> emptyList()
        is QuickIntent.SettingsPage -> listOf("open_uri")
        // K84: told from the system; without its levels the Settings page is opened instead (see [status]).
        is QuickIntent.PhoneStatus -> emptyList()
        is QuickIntent.DateIn, is QuickIntent.Help, QuickIntent.Stop, is QuickIntent.Maybe, QuickIntent.SayAgain -> emptyList()
        is QuickIntent.Media -> listOf("media_control")
        QuickIntent.NextAlarm -> listOf("next_alarm")
        is QuickIntent.Message -> listOf("find_contact", "open_app", "tap", "type_text", "get_screen")
        is QuickIntent.ReplyLast -> listOf(MessengerModule.READ, MessengerModule.REPLY)
        is QuickIntent.PhoneCall -> emptyList()
        is QuickIntent.Route -> listOf("open_uri")
        QuickIntent.ClearNotices -> listOf("notifications_recent", "dismiss_notifications")
        is QuickIntent.Remind -> listOf("remind_at")
        is QuickIntent.RecentCalls -> listOf(PeopleModule.RECENT_CALLS)
        is QuickIntent.Redial -> listOf(PeopleModule.RECENT_CALLS, "call")
        is QuickIntent.PhoneState -> listOf("device_status")
        is QuickIntent.Extra -> emptyList() // K100: QuickExtras
    }

    private fun has(tool: String): Boolean = tool !in executor.unavailable && executor.specs.any { it.name == tool }

    private suspend fun FlowCollector<AgentEvent>.act(intent: QuickIntent): AgentEvent.Finished? = when (intent) {
        QuickIntent.Time -> clockNow()
        QuickIntent.Date -> done(today())
        is QuickIntent.OpenApp -> open(intent)
        is QuickIntent.Alarm -> alarm(intent)
        is QuickIntent.Timer -> timer(intent.seconds)
        is QuickIntent.ReadMessages -> read(intent.app)
        is QuickIntent.Call -> call(intent)
        is QuickIntent.Flashlight -> flashlight(intent.on)
        is QuickIntent.Volume -> volume(intent)
        is QuickIntent.SendSelf -> if (intent.text.isBlank()) done(ASK_SELF_TEXT) else sendSelf(intent.text)
        QuickIntent.AboutPhone -> about()
        is QuickIntent.SettingsPage -> settingsPage(intent.page, intent.toggle)
        is QuickIntent.PhoneStatus -> status(intent)
        is QuickIntent.DateIn -> done(today(intent.days))
        is QuickIntent.Help -> done(QuickHelp.text(intent))
        // K95: a path being shown goes on being recorded: said as it is («стоп» and «готово» end it, SavedPaths).
        QuickIntent.Stop -> done(
            if (com.phoneuse.agent.skills.PathDemo.recording) {
                tr("I am silent, but the path is still being recorded. Say «done» to finish.", "조용히 있을게요. 하지만 경로는 계속 기록하고 있어요. 끝내려면 «완료»라고 말해 주세요.")
            } else {
                tr("OK, stopped.", "네, 멈췄어요.")
            },
        )
        is QuickIntent.Media -> media(intent)
        QuickIntent.NextAlarm -> nextAlarm()
        is QuickIntent.Message -> message(intent)
        is QuickIntent.ReplyLast -> replyLast(intent.text)
        is QuickIntent.PhoneCall -> handset(intent.answer)
        is QuickIntent.Route -> route(intent.to, intent.walk, intent.transit)
        QuickIntent.ClearNotices -> clearNotices()
        is QuickIntent.Remind -> remind(intent)
        is QuickIntent.RecentCalls -> recentCalls(intent.missed)
        is QuickIntent.Redial -> redial(intent.dialled)
        is QuickIntent.PhoneState -> phoneState(intent.network)
        is QuickIntent.Extra -> QuickExtras.run(intent.what)
        is QuickIntent.Maybe -> {
            com.phoneuse.agent.intent.FuzzyAsk.askPhrase(intent.phrase)
            done(tr("Did you mean «${intent.phrase}»? Yes or no.", "«${intent.phrase}»라는 뜻인가요? 예 또는 아니요."))
        }
        QuickIntent.SayAgain -> done(tr("I heard a correction and did nothing. Please say the whole phrase once more.", "고쳐 말한 것 같아서 아무것도 하지 않았어요. 문장 전체를 다시 말해 주세요."))
    }

    // ---- K93: the player, the next alarm, the last calls, the phone's state ----------------------------------------

    private suspend fun FlowCollector<AgentEvent>.media(intent: QuickIntent.Media): AgentEvent.Finished? {
        // A lone «дальше» is the player's only right after a pause made here; else the model's, as before.
        if (intent.bare && !MediaMemory.justPaused) return null
        val shown = when (intent.action) {
            "pause" -> tr("Pause", "일시정지")
            "next" -> tr("Next", "다음")
            "previous" -> tr("Previous", "이전")
            else -> tr("Play", "재생")
        }
        val r = tool("media_control", buildJsonObject { put("action", intent.action) }, shown)
        ending(r.output, shown)?.let { return it }
        evidence.tool("media_control", r.output, true)
        if (!r.output.startsWith("OK")) return failed(tr("$shown did not work.", "$shown 하지 못했어요."))
        MediaMemory.paused(intent.action == "pause")
        // The tool says whether sound is heard after the button (its note is Korean, for the model).
        val still = intent.action == "pause" && "아직 소리가 나고" in r.output
        val silent = intent.action == "play" && "아직 소리가 나지" in r.output
        return when {
            still -> partial("", tr("Pressed pause, but the sound goes on: this player does not listen to the button.", "일시정지를 눌렀지만 소리가 계속 나요. 이 플레이어는 버튼을 받지 않아요."))
            silent -> partial("", tr("Pressed play, but nothing is heard: open the player first.", "재생을 눌렀지만 소리가 나지 않아요. 먼저 플레이어를 열어 주세요."))
            else -> done(tr("Pressed «$shown» for the player.", "플레이어에 «$shown»을(를) 눌렀어요."))
        }
    }

    private suspend fun FlowCollector<AgentEvent>.nextAlarm(): AgentEvent.Finished {
        val out = tool("next_alarm", JsonObject(emptyMap()), null).output.trim()
        val text = readable(out)
        if (out.startsWith("ERROR") || out.contains("LOCKED") || text == null) return failed(tr("Could not read the alarm.", "알람을 읽지 못했어요."))
        return done(if (text.any(Char::isDigit)) tr("The next alarm: $text.", "다음 알람: $text.") else "$text.")
    }

    private suspend fun FlowCollector<AgentEvent>.remind(intent: QuickIntent.Remind): AgentEvent.Finished {
        val from = now()
        // K100: «в четыре» is the nearest sensible four o'clock; the answer below says which.
        val at = NearHour.at(intent, from) ?: return done(NearHour.PASSED)
        val what = tr("The reminder", "알림")
        val r = tool("remind_at", buildJsonObject { put("time", at.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)); put("text", intent.text) }, tr("Reminder: ${intent.text}", "알림: ${intent.text}"))
        if (r.card != null) return failed(tr("$what: Lucirion Voice has no permission for it yet. Allow it on the card below and ask again.", "$what: 아직 권한이 없어요. 아래 카드에서 허용하고 다시 말해 주세요."))
        ending(r.output, what)?.let { return it }
        evidence.tool("remind_at", r.output, true)
        if (!r.output.startsWith("OK")) return failed(tr("$what did not work.", "$what 하지 못했어요."))
        val clock = at.format(DateTimeFormatter.ofPattern("H:mm"))
        val whenText = when (at.toLocalDate()) {
            from.toLocalDate() -> tr("today at $clock", "오늘 $clock")
            from.toLocalDate().plusDays(1) -> tr("tomorrow at $clock", "내일 $clock")
            else -> dayText(at) + when (Lang.current) { AppLanguage.RUSSIAN -> " в $clock"; AppLanguage.KOREAN -> " $clock"; AppLanguage.ENGLISH -> " at $clock" }
        }
        return done(tr("I will remind you $whenText: «${intent.text}».", "$whenText 알려 드릴게요: «${intent.text}»."))
    }

    private class Call(val name: String?, val number: String, val at: String)

    /** The last calls of [type] (recent_calls), or the end of the run when they cannot be read. */
    private suspend fun FlowCollector<AgentEvent>.callLog(type: String, limit: Int): Pair<List<Call>, AgentEvent.Finished?> {
        val r = tool(PeopleModule.RECENT_CALLS, buildJsonObject { put("type", type); put("limit", limit) }, null)
        val out = r.output.trim()
        if (out.startsWith("권한 필요") || r.card != null) {
            return emptyList<Call>() to failed(tr("Lucirion Voice cannot read the call history yet. Allow it on the card below and ask again.", "아직 통화 기록을 읽을 수 없어요. 아래 카드에서 허용하고 다시 말해 주세요."))
        }
        ending(out, tr("Reading the call history", "통화 기록 읽기"))?.let { return emptyList<Call>() to it }
        val list = try {
            (Json.parseToJsonElement(out) as? JsonArray)?.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (o[k] as? JsonPrimitive)?.content.orEmpty()
                Call(s("name").ifBlank { null }, s("number"), s("at"))
            }.orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        return list to null
    }

    private suspend fun FlowCollector<AgentEvent>.recentCalls(missed: Boolean): AgentEvent.Finished {
        val (calls, end) = callLog(if (missed) "missed" else "incoming", CALLS_SAID)
        if (end != null) return end
        if (calls.isEmpty()) return done(if (missed) tr("No missed calls.", "부재중 전화가 없어요.") else tr("Nobody has called lately.", "최근에 걸려 온 전화가 없어요."))
        val today = now().toLocalDate().toString()
        val list = calls.joinToString("; ") { c ->
            val who = c.name ?: c.number.takeIf { it.any(Char::isDigit) && it.none { ch -> ch in '가'..'힣' } } ?: tr("hidden number", "발신번호 표시제한")
            val day = c.at.substringBefore('T')
            val time = c.at.substringAfter('T', "")
            who + " — " + if (day == today) time else "${day.takeLast(2).trimStart('0')}.${day.drop(5).take(2)} $time"
        }
        return done(if (missed) tr("Missed calls: $list.", "부재중 전화: $list.") else tr("The last calls to you: $list.", "최근 걸려 온 전화: $list."))
    }

    /** «Перезвони»: the last call's number through the call tool, whose CALL card names it and asks. */
    private suspend fun FlowCollector<AgentEvent>.redial(dialled: Boolean): AgentEvent.Finished {
        val (calls, end) = callLog(if (dialled) "outgoing" else "incoming", 1)
        if (end != null) return end
        val last = calls.firstOrNull() ?: return done(tr("There is no call to call back.", "다시 걸 전화가 없어요."))
        val number = last.number.filter { it.isDigit() || it == '+' }
        if (number.count(Char::isDigit) < 3) return failed(tr("The last caller hid the number: I cannot call back.", "마지막 발신자가 번호를 숨겨서 다시 걸 수 없어요."))
        return dial(number, last.name ?: number)
    }

    private suspend fun FlowCollector<AgentEvent>.phoneState(network: Boolean): AgentEvent.Finished {
        val root = try {
            Json.parseToJsonElement(tool("device_status", JsonObject(emptyMap()), null).output) as? JsonObject
        } catch (e: Exception) {
            null
        }
        if (!network) {
            val v = ((root?.get("volume") as? JsonObject)?.get("media") as? JsonPrimitive)?.intOrNull
                ?: return failed(tr("The current volume could not be read.", "지금 음량을 읽지 못했어요."))
            return done(tr("The volume is $v%.", "음량은 $v%예요."))
        }
        return when ((root?.get("network") as? JsonPrimitive)?.content) {
            "wifi" -> done(tr("The phone is connected to Wi-Fi.", "Wi-Fi에 연결되어 있어요."))
            "cellular" -> done(tr("The phone is on mobile internet.", "모바일 데이터에 연결되어 있어요."))
            "none" -> done(tr("There is no internet connection.", "인터넷에 연결되어 있지 않아요."))
            "other" -> done(tr("The phone is connected to a network.", "네트워크에 연결되어 있어요."))
            else -> failed(tr("The connection could not be read.", "연결 상태를 읽지 못했어요."))
        }
    }

    // ---- the tools -------------------------------------------------------------------------------------------------

    /** Runs [name] with [args] through the executor, as the model's call would, and logs it like the loop (PU_TRACE). */
    private suspend fun FlowCollector<AgentEvent>.tool(name: String, args: JsonObject, shown: String?, screen: CompressedScreen? = null): ToolResult {
        if (name in ToolExecutor.DEVICE_TOOLS) emit(AgentEvent.DeviceUse)
        shown?.let { emit(AgentEvent.Acting("⚡ $it")) }
        val call = InputItem.FunctionCall("quick${seq++}", name, args.toString())
        val result = executor.execute(call, screen)
        if (TRACE_ON) TRACE.info("step=0 call=$name args=${call.argumentsJson.take(300)} -> ${result.output.take(1500).replace('\n', '|')}")
        result.card?.let { emit(AgentEvent.Card(it)) }
        return result
    }

    private fun done(summary: String, stay: Boolean = false) = AgentEvent.Finished(summary, stay, TaskStatus.COMPLETED)

    private fun partial(summary: String, note: String) = AgentEvent.Finished(summary, false, TaskStatus.PARTIAL, note)

    /**
     * K45 field check: where the «Избранное» route stopped, for the user to send back. Only the stage, the app, counts and
     * the toolbar buttons' own names (top of the screen: search, menu, back), never chat names or message text.
     */
    private fun selfDiag(stage: String, screen: CompressedScreen?): String {
        if (screen == null) return "\n[этап: $stage]"
        val top = screen.displayHeight * 0.15
        val buttons = screen.elements.values
            .filter { !it.editable && it.bounds.bottom < top && (it.clickable || it.contentDescription != null) }
            .mapNotNull { it.contentDescription?.take(20) }
            .distinct().take(8)
        return "\n[этап: $stage · приложение: ${screen.packageName} · элементов: ${screen.elements.size} · " +
            "кнопки вверху: ${buttons.joinToString(", ").ifEmpty { "нет подписей" }}]"
    }

    private fun failed(why: String) = AgentEvent.Finished("", false, TaskStatus.FAILED, why)

    /** A tool's own words for the user only when they are not Korean (the clock and call tools answer the model in Korean). */
    private fun readable(output: String): String? {
        val text = output.removePrefix("ERROR:").trim()
        if (text.isEmpty() || text.any { it in '가'..'힣' } || text.startsWith("LOCKED")) return null
        return text.take(200)
    }

    /** K102: the phone's lock screen came up instead of the app: said so, not «чат не найден». */
    private fun lockScreen(screen: CompressedScreen?): Boolean = screen != null && screen.packageName == SystemSwitch.SYSTEM_UI &&
        screen.elements.any { (i, n) -> SystemSwitch.isLockScreen(screen.packageName, screen.fullLabels[i] ?: n.text, n.viewId) }

    /** The common endings of a tool that changes the phone: refused while locked, declined, missing permission, an error. */
    private fun ending(output: String, what: String): AgentEvent.Finished? {
        val out = output.trim()
        return when {
            out.startsWith("ERROR: LOCKED") || out.startsWith("LOCKED") -> failed(LOCKED)
            out.startsWith("CANCELLED") -> failed(tr("$what: you did not confirm it, nothing was done.", "$what: 확인하지 않아서 아무것도 하지 않았어요."))
            out.startsWith("권한 필요") || out.contains("PERMISSION", ignoreCase = false) ->
                failed(tr("$what: Lucirion Voice has no permission for it yet. Allow it on the card below and ask again.", "$what: 아직 권한이 없어요. 아래 카드에서 허용하고 다시 말해 주세요."))
            out.startsWith("ERROR") || out.startsWith("STOPPED") || out.startsWith("REFUSED") ->
                failed(listOfNotNull(tr("$what did not work.", "$what 하지 못했어요."), readable(out)).joinToString(" "))
            else -> null
        }
    }

    // ---- open an app -------------------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.open(intent: QuickIntent.OpenApp): AgentEvent.Finished? {
        val apps = try {
            executor.installedApps()
        } catch (e: ServiceUnavailableException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        // GOLOS K73: «второй инстаграм», «инстаграм копию»: the copy words are not part of the app's name.
        val named = AppCopy.parse(intent.name)
        val stripped = QuickApps.resolve(intent.copy(name = named.name), apps)
        // A name that is only found with those words («Первый канал») is the app's own name.
        val (found, want) = if (stripped == QuickApps.Found.None && named.want != AppCopy.Want.ANY) {
            QuickApps.resolve(intent, apps) to AppCopy.Want.ANY
        } else {
            stripped to named.want
        }
        val app = when (val r = found) {
            is QuickApps.Found.One -> r.app
            is QuickApps.Found.Many -> {
                val names = r.apps.joinToString(", ") { it.label }
                val several = tr("Found several apps: $names. Which one should I open?", "앱이 여러 개 있어요: $names. 어느 것을 열까요?")
                // K73: asked and answered in this run («Обычный WhatsApp или Business?»), not a new request.
                if (!has("ask_user")) return done(several)
                val answer = ask(AppPick.question(r.apps), AppPick.options(r.apps)) ?: return done(several)
                AppPick.pick(answer, r.apps) ?: return done(several)
            }
            QuickApps.Found.None -> return null
        }
        // K26: a bank or payment app is the model's (and its policy's) to handle, never a quick command; its copy too
        // (the same package in another profile, K73).
        if (BankAppPolicy.isBlocked(app.packageName, app.label)) return null
        val copy = copyOf(app, want)
        val args = buildJsonObject { put("package", app.packageName); put("name", app.label); put("copy", copy) }
        val r = tool("open_app", args, tr("Open app: ${app.label}", "앱 열기: ${app.label}"))
        ending(r.output, tr("Opening «${app.label}»", "«${app.label}» 열기"))?.let { return it }
        if (lockScreen(r.screen)) return failed(LOCKED)
        evidence.action(tr("Open app: ${app.label}", "앱 열기: ${app.label}"), !r.output.startsWith("ERROR"))
        evidence.opened(app.label, app.packageName)
        r.screen?.let { evidence.screen = it }
        // K35: reached only when the screen read after the launch is the app that was launched.
        val goal = GoalGuard.Goal(app.label, settings = intent.settings)
        val launched = executor.lastLaunched
        val reached = goal.reachedBy("open_app", mapOf("name" to app.label, "package" to app.packageName), launched, executor.labelOf(app.packageName) ?: app.label, r.screen)
        return if (reached) {
            done(goal.summary(), stay = true)
        } else {
            partial("", notReached(app.label))
        }
    }

    /** The user's answer to a short question of this run ([UserGate.ask] through ask_user), or null. */
    private suspend fun FlowCollector<AgentEvent>.ask(question: String, options: List<String>): String? {
        val args = buildJsonObject {
            put("question", question)
            put("options", kotlinx.serialization.json.JsonArray(options.map { kotlinx.serialization.json.JsonPrimitive(it) }))
        }
        val out = tool("ask_user", args, null).output
        return out.removePrefix("User answered:").trim().takeIf { !out.startsWith("ERROR") && it.isNotEmpty() }
    }

    /**
     * GOLOS K73: which copy of [app] to open ([AppCopy.choose]): the one asked for, the one chosen earlier in this
     * task, the only one, or the user's answer to «Какой Instagram: основной или копию?». Kept for the rest of the task.
     */
    private suspend fun FlowCollector<AgentEvent>.copyOf(app: AppInfo, want: AppCopy.Want): Int {
        val copies = executor.appCopies(app.packageName)
        val copy = when (val c = AppCopy.choose(copies, want, executor.appCopyChoice[app.packageName])) {
            is AppCopy.Choice.Open -> c.copy
            AppCopy.Choice.Ask -> if (has("ask_user")) {
                ask(AppCopy.question(app.label), AppCopy.options)?.let { AppCopy.answer(it) }
                    ?.let { (AppCopy.choose(copies, it, null) as? AppCopy.Choice.Open)?.copy } ?: AppCopy.MAIN
            } else {
                AppCopy.MAIN
            }
        }
        executor.appCopyChoice[app.packageName] = copy
        return copy
    }

    // ---- K54: open the app, the model does the rest -------------------------------------------------------------------

    /** The first part of a [QuickCompound] done: the app's [label], the open_app [result], whether its screen came up. */
    class Opened(val label: String, val result: ToolResult, val reached: Boolean)

    /**
     * K54 (D8): opens the app of [compound] as the quick «открой …» does (the same resolution, bank check, executor and
     * check of the screen after the launch), so the model starts in that app instead of on GOLOS's own chat. Null when
     * nothing ran: no open_app in this run, no such app or several, a bank app; then the whole request goes to the model
     * as before. Otherwise the model goes on from [Opened], whether or not the app's screen came up.
     */
    suspend fun FlowCollector<AgentEvent>.openFirst(compound: QuickCompound): Opened? {
        if (!has("open_app")) return null
        val apps = try {
            executor.installedApps()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ServiceUnavailableException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        val named = AppCopy.parse(compound.app.name)
        val stripped = (QuickApps.resolve(compound.app.copy(name = named.name), apps) as? QuickApps.Found.One)?.app
        val app = stripped ?: (QuickApps.resolve(compound.app, apps) as? QuickApps.Found.One)?.app ?: return null
        if (BankAppPolicy.isBlocked(app.packageName, app.label)) return null
        val copy = copyOf(app, if (stripped != null) named.want else AppCopy.Want.ANY)
        val args = buildJsonObject { put("package", app.packageName); put("name", app.label); put("copy", copy) }
        val shown = tr("Open app: ${app.label}", "앱 열기: ${app.label}")
        val r = tool("open_app", args, shown)
        val ok = !RepeatGuard.failed("open_app", r.output, null, r.screen)
        evidence.action(shown, ok)
        if (ok) evidence.opened(app.label, app.packageName)
        r.screen?.let { evidence.screen = it }
        val goal = GoalGuard.Goal(app.label, settings = compound.app.settings)
        val reached = ok && goal.reachedBy(
            "open_app", mapOf("name" to app.label, "package" to app.packageName), executor.lastLaunched,
            executor.labelOf(app.packageName) ?: app.label, r.screen,
        )
        return Opened(app.label, r, reached)
    }

    // ---- K90: no model is set up: the real reason --------------------------------------------------------------------

    /**
     * Why [message] stops here when there is no model to go on with it, where the reason is another one than the missing
     * model: the app was [opened] and only the rest needs a model; there is no such app; it is a banking app. Null: only
     * the model is missing, and the caller says so. Nothing is run.
     */
    suspend fun FlowCollector<AgentEvent>.withoutModel(message: String, opened: Opened?): AgentEvent.Finished? {
        if (opened != null) {
            val note = if (opened.reached) {
                tr("I opened «${opened.label}», but I cannot do the rest without the neural network yet.", "«${opened.label}»은(는) 열었지만 나머지는 신경망 없이는 아직 못 해요.")
            } else {
                notReached(opened.label)
            }
            return AgentEvent.Finished("", stayInApp = opened.reached, status = TaskStatus.PARTIAL, note = note)
        }
        QuickExtras.withoutModel(message)?.let { return it } // K100
        if (QuickParser.clockPage(message)) return clockPage()
        val intent = QuickIntent.parse(message) as? QuickIntent.OpenApp ?: QuickIntent.compound(message)?.app ?: return null
        val apps = try {
            executor.installedApps()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ServiceUnavailableException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        if (apps.isEmpty()) return null
        val whole = QuickApps.resolve(intent, apps)
        val found = if (whole == QuickApps.Found.None) QuickApps.resolve(intent.copy(name = AppCopy.parse(intent.name).name), apps) else whole
        return when (found) {
            // K93: «такого приложения нет» only of a name surely heard as an app's; else the words were not understood.
            QuickApps.Found.None -> if (!QuickApps.surelyApp(intent.name)) null else failed(tr("There is no such app on this phone: «${intent.name}».", "이 휴대폰에 그런 앱이 없어요: «${intent.name}»."))
            // K26: with a model a bank is opened on request and never operated; without one it is not opened either.
            is QuickApps.Found.One -> if (BankAppPolicy.isBlocked(found.app.packageName, found.app.label)) {
                failed(tr("I do not open banking apps without the neural network, and I never operate them. Open «${found.app.label}» yourself.", "신경망 없이는 은행 앱을 열지 않고, 조작은 절대 하지 않아요. «${found.app.label}»은(는) 직접 열어 주세요."))
            } else {
                null
            }
            is QuickApps.Found.Many -> null
        }
    }

    // ---- alarm and timer ---------------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.alarm(intent: QuickIntent.Alarm): AgentEvent.Finished? {
        val current = now()
        val (hour, minute) = intent.inSeconds?.let { s ->
            // «через 20 минут»: the minute it reaches, rounded up.
            val at = current.plusSeconds(s.toLong() + if (current.second > 0) 60L - current.second else 0L)
            at.hour to at.minute
        } ?: (intent.hour to intent.minute)
        // An alarm rings at the next such time: «завтра» for a time still ahead today cannot be set that way.
        if (intent.tomorrow && intent.inSeconds == null && (hour * 60 + minute) > current.hour * 60 + current.minute) return null
        val args = buildJsonObject {
            put("hour", hour)
            put("minute", minute)
            // K100: the days it repeats on.
            if (intent.days.isNotEmpty()) put("days", JsonArray(intent.days.map { JsonPrimitive(it.name.take(3).lowercase()) }))
        }
        val time = "%d:%02d".format(hour, minute)
        val r = tool("set_alarm", args, tr("Alarm at $time", "$time 알람"))
        ending(r.output, tr("The alarm", "알람"))?.let { return it }
        evidence.tool("set_alarm", r.output, true, args)
        // K34 D2: an alarm for another time than the user's own words give is never reported as set.
        ResultCheck.mismatch(evidence)?.let { return partial("", it) }
        // K93: «через час двадцать»: the length understood is said too, so a mishearing is heard at once.
        val summary = tr("Alarm set for $time.", "$time 알람을 맞췄어요.") +
            (if (intent.days.isEmpty()) "" else " " + tr("It repeats: ${AlarmTool.daysWords(intent.days)}.", "반복: ${AlarmTool.daysWords(intent.days)}.")) +
            intent.inSeconds?.let { " " + tr("That is in ${lengthWords(it)}.", "${lengthWords(it)} 뒤예요.") }.orEmpty()
        return if (r.output.startsWith("OK")) {
            done(summary)
        } else {
            partial("", tr("Asked the clock app for an alarm at $time, but could not check that it was set. Please look in the clock app.", "시계 앱에 $time 알람을 요청했지만 맞춰졌는지 확인하지 못했어요. 시계 앱에서 확인해 주세요."))
        }
    }

    private suspend fun FlowCollector<AgentEvent>.timer(seconds: Int): AgentEvent.Finished {
        val args = buildJsonObject { put("seconds", seconds) }
        val length = lengthWords(seconds)
        val r = tool("set_timer", args, tr("Timer for $length", "$length 타이머"))
        ending(r.output, tr("The timer", "타이머"))?.let { return it }
        evidence.tool("set_timer", r.output, true, args)
        ResultCheck.mismatch(evidence)?.let { return partial("", it) }
        return if (r.output.startsWith("OK")) {
            done(tr("Timer started for $length.", "$length 타이머를 시작했어요."))
        } else {
            partial("", tr("Asked the clock app for a timer of $length, but could not check that it started. Please look in the clock app.", "시계 앱에 $length 타이머를 요청했지만 시작됐는지 확인하지 못했어요. 시계 앱에서 확인해 주세요."))
        }
    }

    // ---- read the new messages ---------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.read(app: String): AgentEvent.Finished {
        val r = tool(MessengerModule.READ, buildJsonObject { put("app", app) }, tr("Read new messages", "새 메시지 읽기"))
        val out = r.output.trim()
        if (out.startsWith("ERROR: LOCKED") || out.startsWith("LOCKED")) return failed(LOCKED)
        val json = try {
            Json.parseToJsonElement(out) as? JsonObject
        } catch (e: Exception) {
            null
        }
        val speak = (json?.get("speak") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        return when {
            speak != null -> done(speak)
            out.startsWith("권한 필요") || r.card != null ->
                failed(tr("Lucirion Voice cannot read notifications yet. Allow it on the card below and ask again.", "아직 알림을 읽을 수 없어요. 아래 카드에서 허용하고 다시 말해 주세요."))
            out.contains("unknown tool") || out.contains("not available") ->
                failed(tr("Reading messages is not available on this phone.", "이 휴대폰에서는 메시지를 읽을 수 없어요."))
            else -> failed(tr("Could not read the messages now. Try again in a moment.", "지금은 메시지를 읽지 못했어요. 잠시 뒤 다시 해 주세요."))
        }
    }

    // ---- call --------------------------------------------------------------------------------------------------------

    /**
     * Who a name as said is on this phone: the contact ([asked]: the form it was found by), or the end of the run. K96
     * [namesake]: another contact has the very same name, so only the number tells whom the user means.
     */
    internal class Person(val asked: String, val name: String, val phones: List<String>, val namesake: Boolean = false)

    /** K96 [anyPhone]: a contact with several numbers is still one person (a chat), not a question. */
    private suspend fun FlowCollector<AgentEvent>.person(intent: QuickIntent, said: String, question: String, anyPhone: Boolean = false): Pair<Person?, AgentEvent.Finished?> {
        fun end(f: AgentEvent.Finished): Pair<Person?, AgentEvent.Finished?> = null to f
        val hits = ArrayList<Person>()
        // K96: two contacts «Иван» are two people, unless a number of theirs is the same one.
        fun add(form: String, name: String, phones: List<String>) {
            val at = hits.indexOfFirst { h -> key(h.name) == key(name) && (phones.isEmpty() || h.phones.isEmpty() || h.phones.any { a -> phones.any { sameNumber(a, it) } }) }
            if (at < 0) {
                hits += Person(form, name, phones)
            } else {
                val had = hits[at]
                hits[at] = Person(had.asked, had.name, had.phones + phones.filter { p -> had.phones.none { sameNumber(it, p) } })
            }
        }
        // K67: «мамочке» finds «Мама», «маме» finds «Мамочка»: a family word's other names after its own forms. K93: a
        // short name («серёге», «саше») is looked up by all its names, and several people are a question.
        val own = QuickParser.nameForms(said)
        val others = com.phoneuse.agent.skills.KinNames.alternates(said) - own.toSet()
        for ((n, forms) in listOf(own, others).withIndex()) {
            for (form in forms.distinct()) {
                val r = tool("find_contact", buildJsonObject { put("name", form) }, null)
                val out = r.output.trim()
                if (out.startsWith("ERROR: LOCKED") || out.startsWith("LOCKED")) return end(failed(LOCKED))
                if (out.startsWith("권한 필요") || r.card != null) {
                    return end(failed(tr("Lucirion Voice cannot read the contacts yet. Allow it on the card below and ask again.", "아직 연락처를 읽을 수 없어요. 아래 카드에서 허용하고 다시 말해 주세요.")))
                }
                val found = contacts(out)
                // K96: «маме» only began another name («Маме подарок магазин»), «мама» is a contact's own: it is the one meant.
                if (n == 0 && hits.isNotEmpty()) {
                    if (found.any { key(it.first) == key(form) }) hits.clear() else continue
                }
                for ((name, phones) in found) add(form, name, phones)
                // The form as said names somebody: the other forms would only add strangers.
                if (n == 0 && hits.any { key(it.name) == key(form) }) break
            }
            if (hits.isNotEmpty()) break
        }
        if (hits.isEmpty()) return end(failed(tr("No contact «$said» found on the phone.", "휴대폰에서 «$said» 연락처를 찾지 못했어요.")))
        // The same choice as the call's own resolver (RecipientResolver): an exact name wins, except over names that
        // start with it («Мама» and «Мама Оля»); anything but one contact with one number is a question.
        val reachable = hits.filter { it.phones.isNotEmpty() }
        val first = hits.first().name
        if (reachable.isEmpty()) return end(failed(tr("The contact «$first» has no phone number.", "«$first» 연락처에 전화번호가 없어요.")))
        val exact = reachable.filter { key(it.name) == key(it.asked) }
        val sameStart = reachable.filter { it !in exact && startsWithWord(it.name, it.asked) }
        // Found only by the other names of a short one («саше» → «Александр», «Александра»): nobody of them was named.
        val named = own.any { o -> hits.any { key(it.asked) == key(o) } }
        val family = com.phoneuse.agent.skills.KinNames.family(said)
        val pool = if (exact.isEmpty() || !named && !family) reachable else exact + sameStart
        pool.singleOrNull()?.takeIf { it.phones.size == 1 || anyPhone }?.let { return it to null }
        val choices = pool.flatMap { p ->
            val same = pool.any { it !== p && key(it.name) == key(p.name) }
            // K96: what tells namesakes apart: the end of the number.
            if (!same && (p.phones.size == 1 || anyPhone)) listOf(WhomAsk.Choice(p.name, p))
            else p.phones.map { WhomAsk.Choice(byNumber(p.name, it, pool), Person(it, p.name, listOf(it), namesake = true)) }
        }
        val options = choices.map { it.label }
        val shown = options.take(MAX_OPTIONS).joinToString("; ".takeIf { options.any { o -> ',' in o } } ?: ", ") + if (options.size > MAX_OPTIONS) " …" else ""
        val several = tr("I found several: $shown. $question", "여러 명이 있어요: $shown. $question")
        if (has("ask_user")) {
            for (time in 1..2) {
                val answer = ask(several, options.take(MAX_OPTIONS)) ?: break
                when (val a = WhomAsk.pick(answer, choices)) {
                    is WhomAsk.Pick.One -> return a.choice.person to null
                    WhomAsk.Pick.Cancel -> return end(done(WhomAsk.NOT_DONE))
                    else -> Unit
                }
            }
        }
        WhomAsk.ask(intent, choices, several)
        return end(done(several))
    }

    /** «Иван, номер на 45 67»; the whole number when that end is another's too. */
    private fun byNumber(name: String, phone: String, pool: List<Person>): String {
        val digits = phone.filter(Char::isDigit)
        val tail = digits.takeLast(4)
        val others = pool.flatMap { it.phones }.count { it.filter(Char::isDigit).endsWith(tail) }
        if (digits.length < 7 || others > 1) return "$name: $phone"
        val said = tail.chunked(2).joinToString(" ")
        return tr("$name, the number ends in $said", "$name, 끝번호 $said")
    }

    /** +7 900 … and 8 900 … are one number: the last ten digits. */
    private fun sameNumber(a: String, b: String): Boolean = listOf(a, b).map { it.filter(Char::isDigit).takeLast(NATIONAL) }.let { (x, y) -> x.length == NATIONAL && x == y } ||
        com.phoneuse.phone.ContactAdder.sameNumber(com.phoneuse.phone.SmsTool.normalizeNumber(a) ?: a, com.phoneuse.phone.SmsTool.normalizeNumber(b) ?: b)

    private suspend fun FlowCollector<AgentEvent>.call(intent: QuickIntent.Call, chosen: Person? = null): AgentEvent.Finished {
        if (intent.number) return dial(intent.who, intent.who)
        val (who, end) = chosen?.let { it to null } ?: person(intent, intent.who, tr("Whom should I call?", "누구에게 걸까요?"))
        if (who == null) return end!!
        // K96: a name that two contacts have is dialled by the number.
        if (who.namesake) return dial(who.phones.first(), who.name)
        // Found by another name than the contact's own («серёга» → «Сергей»): dialled by the contact's name.
        return dial(if (key(who.name).startsWith(key(who.asked))) who.asked else who.name, who.name)
    }

    // ---- K93: a message to a person ---------------------------------------------------------------------------------------

    /**
     * «напиши дочке, что я дома»: the contact, then its chat in the messenger named, else the one on the phone (WhatsApp,
     * Telegram, SMS). The text is typed in that chat only, and the send button asks on its SEND card, which reads out who and
     * what. The chat not found, or found twice: said so, nothing sent. SMS: the message app opens with the number and the
     * text, and the sending is the user's (the app has no permission to send by itself).
     */
    private suspend fun FlowCollector<AgentEvent>.message(intent: QuickIntent.Message, chosen: Person? = null): AgentEvent.Finished? {
        val apps = try {
            executor.installedApps()
        } catch (e: ServiceUnavailableException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        // K102: the only WhatsApp of the phone may be WhatsApp Business; «в ватсап бизнес …» names it.
        val business = apps.firstOrNull { it.packageName == AppPick.WHATSAPP_BUSINESS }
        val inBusiness = business != null && intent.app == "whatsapp" && BUSINESS.containsMatchIn(intent.text)
        val whatsApp = business?.takeIf { inBusiness } ?: apps.firstOrNull { it.packageName == AppPick.WHATSAPP } ?: business
        val text = if (inBusiness) intent.text.replaceFirst(BUSINESS, "").replaceFirstChar { it.uppercase() } else intent.text
        val telegram = apps.firstOrNull { MessengerGuard.isTelegram(it.packageName) }
        val chat = intent.app != "sms" && (whatsApp != null || telegram != null)
        val (who, end) = chosen?.let { it to null } ?: person(intent, intent.who, tr("Whom should I write to?", "누구에게 쓸까요?"), anyPhone = chat)
        if (who == null) return end!!
        return when {
            intent.app == "sms" -> sms(who, text)
            intent.app == "telegram" && telegram == null -> failed(tr("Telegram is not installed on this phone. Nothing was sent.", "이 휴대폰에 텔레그램이 없어요. 아무것도 보내지 않았어요."))
            intent.app == "whatsapp" && whatsApp == null -> failed(tr("WhatsApp is not installed on this phone. Nothing was sent.", "이 휴대폰에 왓츠앱이 없어요. 아무것도 보내지 않았어요."))
            intent.app != "telegram" && whatsApp != null -> sendTo(MessengerGuard.Task.exact(MessengerGuard.App.WHATSAPP, who.name), text, whatsApp, who)
            telegram != null -> sendTo(MessengerGuard.Task.exact(MessengerGuard.App.TELEGRAM, who.name), text, telegram, who)
            else -> sms(who, text)
        }
    }

    private suspend fun FlowCollector<AgentEvent>.sms(who: Person, text: String): AgentEvent.Finished {
        if (!has("open_uri")) return failed(tr("Could not open the message app. Nothing was sent.", "메시지 앱을 열지 못했어요. 아무것도 보내지 않았어요."))
        val number = who.phones.first().filter { it.isDigit() || it == '+' }
        val body = java.net.URLEncoder.encode(text, "UTF-8").replace("+", "%20")
        val name = who.name
        executor.smsName = number to name // K96: the card names the person, not the link.
        val r = tool("open_uri", buildJsonObject { put("uri", "smsto:$number?body=$body") }, tr("SMS to $name: «$text»", "${name}에게 SMS: «$text»"))
        ending(r.output, tr("The message", "메시지"))?.let { return it }
        // K102: the link was taken, but no message app came up: not «открыто».
        if (lockScreen(r.screen)) return failed(LOCKED)
        r.screen?.let { it.packageName.orEmpty() }?.takeIf { it.isEmpty() || it == SystemSwitch.SYSTEM_UI || com.phoneuse.agent.skills.PathDemo.homeScreen(it) }?.let { return partial("", notReached(tr("text messages", "문자 메시지"))) }
        return partial("", tr("The message app is open: to $name, «$text». Press send yourself: I may not send SMS.", "메시지 앱을 열었어요: $name, «$text». 보내기는 직접 눌러 주세요. 저는 SMS를 보낼 수 없어요."))
    }

    private suspend fun FlowCollector<AgentEvent>.replyLast(text: String): AgentEvent.Finished {
        val read = tool(MessengerModule.READ, JsonObject(emptyMap()), tr("Read the notifications", "알림 읽기"))
        val out = read.output.trim()
        if (out.startsWith("권한 필요") || read.card != null) {
            return failed(tr("Lucirion Voice cannot read notifications yet. Allow it on the card below and ask again.", "아직 알림을 읽을 수 없어요. 아래 카드에서 허용하고 다시 말해 주세요."))
        }
        // The newest chat first (MessengerModule): the one the user has just heard.
        val chat = try {
            ((Json.parseToJsonElement(out) as? JsonObject)?.get("items") as? JsonArray)?.mapNotNull { it as? JsonObject }?.firstOrNull()
        } catch (e: Exception) {
            null
        } ?: return failed(tr("There is no new message to answer. Nothing was sent.", "답장할 새 메시지가 없어요. 아무것도 보내지 않았어요."))
        fun s(k: String) = (chat[k] as? JsonPrimitive)?.content.orEmpty()
        val name = s("from").ifBlank { s("group") }.ifBlank { s("app") }
        if (s("can_reply") != "true") {
            return failed(tr("The notification from $name has no reply button, so I cannot answer without opening the app. Nothing was sent.", "$name 알림에 답장 버튼이 없어서 앱을 열지 않고는 답장할 수 없어요. 아무것도 보내지 않았어요."))
        }
        val r = tool(MessengerModule.REPLY, buildJsonObject { put("id", s("id")); put("text", text) }, tr("Reply to $name", "${name}에게 답장"))
        ending(r.output, tr("Sending", "보내기"))?.let { return it }
        evidence.tool(MessengerModule.REPLY, r.output, true)
        if (!r.output.startsWith("OK")) return failed(tr("Not sent: the notification of $name is gone or did not take the reply.", "보내지 못했어요. $name 알림이 사라졌거나 답장을 받지 않았어요."))
        return done(tr("Handed the reply for $name to the app: «$text».", "${name}에게 보낼 답장을 앱에 넘겼어요: «$text»."))
    }

    // ---- K93: the handset, the way, the notifications, the clock's own page -------------------------------------------------

    /**
     * The headset's button does it: it takes a ringing call and ends the one that goes on. It cannot turn a ringing call
     * down, and with no call it would start the music: so only in the right state, and the state is looked at again after.
     */
    private suspend fun FlowCollector<AgentEvent>.handset(answer: Boolean): AgentEvent.Finished {
        val was = executor.callState()
        if (answer && was == CallState.ACTIVE) return done(tr("A call is already going on.", "이미 통화 중이에요."))
        if (!answer && was == CallState.RINGING) return failed(tr("I cannot turn down a ringing call: press the red button, or say «answer the call».", "울리는 전화는 제가 거절할 수 없어요. 빨간 버튼을 누르거나 «전화 받아»라고 말해 주세요."))
        if (was == CallState.NONE) return failed(tr("There is no call now.", "지금은 전화가 없어요."))
        if (was == CallState.UNKNOWN) return failed(tr("I cannot see whether there is a call now.", "지금 전화가 있는지 알 수 없어요."))
        emit(AgentEvent.Acting("⚡ " + if (answer) tr("Answer the call", "전화 받기") else tr("End the call", "전화 끊기")))
        return when (executor.headsetButton(if (answer) CallState.ACTIVE else CallState.NONE)) {
            ToolExecutor.Handset.LOCKED -> failed(LOCKED)
            ToolExecutor.Handset.NOT_ASKED -> failed(tr("I take a call only when you ask me to yourself.", "직접 부탁하실 때만 전화를 받아요."))
            ToolExecutor.Handset.DONE -> done(if (answer) tr("The call is on.", "전화를 받았어요.") else tr("The call is over.", "통화를 끝냈어요."), stay = true)
            ToolExecutor.Handset.FAILED -> failed(if (answer) tr("Could not answer the call: press the green button.", "전화를 받지 못했어요. 초록색 버튼을 눌러 주세요.") else tr("Could not end the call: press the red button.", "통화를 끝내지 못했어요. 빨간 버튼을 눌러 주세요."))
        }
    }

    private suspend fun FlowCollector<AgentEvent>.route(to: String, walk: Boolean, transit: Boolean): AgentEvent.Finished {
        // «домой»: the address is not known here, and a map asked for «дом» would lead to a stranger's.
        if (Regex("^(?:дом(?:а|у|ой)?|работ[аыу]|дач[аиу])$").matches(to)) {
            return done(tr("I do not know that address. Say the street and the house: «directions to Lenin street 10».", "그 주소를 몰라요. 거리와 번지를 말해 주세요."))
        }
        val shown = tr("Directions: $to", "길 찾기: $to")
        val r = tool("open_uri", buildJsonObject { put("uri", "google.navigation:q=" + java.net.URLEncoder.encode(to, "UTF-8") + if (walk) "&mode=w" else "") }, shown)
        val out = r.output.trim()
        if (out.startsWith("ERROR") && !out.startsWith("ERROR: LOCKED")) return failed(tr("Could not open the directions: no map app took them.", "길 찾기를 열지 못했어요. 지도 앱이 없어요."))
        ending(out, shown)?.let { return it }
        evidence.action(shown, true)
        val front = r.screen?.packageName
        return if (front in CHOOSERS) {
            partial("", tr("The phone asks which app to open the directions with: choose one on the screen.", "어느 앱으로 길을 열지 휴대폰이 묻고 있어요. 화면에서 골라 주세요.")).copy(stayInApp = true)
        } else if (front != null && MAPS.any { it in front }) {
            done(tr("Opened the directions to «$to». Check the address on the screen.", "«$to»까지 가는 길을 열었어요. 화면에서 주소를 확인해 주세요.") +
                // K103: the link knows a car and a walk, not a bus.
                (if (transit) " " + tr("Choose public transport on the map yourself.", "대중교통은 지도에서 직접 골라 주세요.") else ""), stay = true)
        } else {
            partial("", tr("Asked the phone for directions to «$to», but the map did not appear.", "«$to»까지 길을 요청했지만 지도가 보이지 않았어요."))
        }
    }

    private suspend fun FlowCollector<AgentEvent>.clearNotices(): AgentEvent.Finished {
        val r = tool("notifications_recent", JsonObject(emptyMap()), null)
        if (r.card != null) return failed(tr("Lucirion Voice cannot read notifications yet. Allow it on the card below and ask again.", "아직 알림을 읽을 수 없어요. 아래 카드에서 허용하고 다시 말해 주세요."))
        var total = 0
        val keys = try {
            val root = Json.parseToJsonElement(r.output) as? JsonObject
            total = (root?.get("total") as? JsonPrimitive)?.intOrNull ?: 0
            (root?.get("groups") as? JsonArray).orEmpty().flatMap { g ->
                ((g as? JsonObject)?.get("items") as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("key") as? JsonPrimitive)?.content }
            }
        } catch (e: Exception) {
            emptyList()
        }
        if (keys.isEmpty()) return done(tr("There are no notifications.", "알림이 없어요."))
        val what = tr("Clearing the notifications", "알림 지우기")
        val d = tool("dismiss_notifications", buildJsonObject { put("keys", JsonArray(keys.map { JsonPrimitive(it) })) }, what)
        ending(d.output, what)?.let { return it }
        evidence.tool("dismiss_notifications", d.output, true)
        // K102: the list gives thirty of a kind at most: the rest is still there.
        val left = total - keys.size
        if (left > 0) return partial("", tr("Cleared ${keys.size} notifications, $left are left. Say it again to clear them too.", "알림 ${keys.size}개를 지웠고 ${left}개가 남았어요. 다시 말하면 나머지도 지울게요."))
        return done(tr("Cleared the notifications.", "알림을 지웠어요."))
    }

    /** «выключи будильник», «сколько осталось на таймере» with no model: the clock app is opened, and the rest is said to be the user's. */
    private suspend fun FlowCollector<AgentEvent>.clockPage(): AgentEvent.Finished? {
        val end = open(QuickIntent.OpenApp("часы")) ?: return null
        if (end.status != TaskStatus.COMPLETED) return end
        return partial("", tr("Opened the clock app. I cannot change alarms and timers there without the neural network: do it on the screen, or say «press …» with the button's name.", "시계 앱을 열었어요. 신경망 없이는 알람과 타이머를 바꿀 수 없어요. 화면에서 직접 하거나 버튼 이름으로 «… 눌러»라고 말해 주세요.")).copy(stayInApp = true)
    }

    /** The call tool with [to] (as the resolver takes it): the CALL card asks first, whatever was said. */
    private suspend fun FlowCollector<AgentEvent>.dial(to: String, shown: String): AgentEvent.Finished {
        val r = tool("call", buildJsonObject { put("to", to) }, tr("Call: $shown", "전화: $shown"))
        ending(r.output, tr("The call", "전화"))?.let { return it }
        evidence.tool("call", r.output, true)
        val out = r.output.trim()
        if (to == QuickParser.RESCUE_NUMBER && !out.startsWith("OK")) {
            // Android lets no app call an emergency number by itself: only the dialler opens with it.
            return partial("", tr("The dialer is open with $to. Press the green call button yourself: Android does not let an app call an emergency number.", "다이얼에 $to 번호가 열려 있어요. 초록색 통화 버튼을 직접 눌러 주세요. 안드로이드는 앱이 긴급 번호로 전화하지 못하게 해요."))
        }
        return if (out.startsWith("OK")) {
            done(tr("Calling $shown.", "${shown}에게 전화를 걸고 있어요."), stay = true)
        } else {
            partial("", tr("Asked the phone to call $shown, but could not see the call start. Please look at the screen.", "${shown}에게 전화를 요청했지만 통화가 시작됐는지 보지 못했어요. 화면을 확인해 주세요."))
        }
    }

    /** find_contact's answer as (name, phones), or empty (none found, or not a list). */
    private fun contacts(out: String): List<Pair<String, List<String>>> = try {
        (Json.parseToJsonElement(out) as? JsonArray)?.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val name = (o["name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            name to ((o["phones"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty())
        }.orEmpty()
    } catch (e: Exception) {
        emptyList()
    }

    private fun key(name: String) = name.filterNot(Char::isWhitespace).lowercase().replace('ё', 'е')

    private fun startsWithWord(name: String, asked: String): Boolean {
        val n = name.replace(Regex("\\s+"), " ").trim().lowercase().replace('ё', 'е')
        val a = asked.lowercase().replace('ё', 'е')
        return n.length > a.length && n.startsWith(a) && !n[a.length].isLetterOrDigit()
    }

    // ---- flashlight and volume -----------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.flashlight(on: Boolean): AgentEvent.Finished {
        val what = if (on) tr("Turning the flashlight on", "손전등 켜기") else tr("Turning the flashlight off", "손전등 끄기")
        val r = tool("flashlight", buildJsonObject { put("on", on) }, what)
        ending(r.output, what)?.let { return it }
        evidence.tool("flashlight", r.output, true)
        return if (r.output.startsWith("OK")) {
            done(if (on) tr("The flashlight is on.", "손전등을 켰어요.") else tr("The flashlight is off.", "손전등을 껐어요."))
        } else {
            failed(tr("$what did not work.", "$what 하지 못했어요."))
        }
    }

    private suspend fun FlowCollector<AgentEvent>.volume(intent: QuickIntent.Volume): AgentEvent.Finished {
        val what = tr("Changing the volume", "음량 바꾸기")
        var percent = intent.percent
        if (intent.delta != null) {
            val status = tool("device_status", JsonObject(emptyMap()), null)
            val read = try {
                ((Json.parseToJsonElement(status.output) as? JsonObject)?.get("volume") as? JsonObject)?.get("media")?.let { (it as? JsonPrimitive)?.intOrNull }
            } catch (e: Exception) {
                null
            }
            val media = read ?: return failed(tr("$what did not work: the current volume could not be read.", "$what 하지 못했어요: 지금 음량을 읽지 못했어요."))
            percent = (media + intent.delta).coerceIn(0, 100)
        }
        val args = buildJsonObject {
            percent?.let { put("percent", it) }
            intent.ringer?.let { put("ringer", it) }
        }
        val r = tool("set_volume", args, what)
        ending(r.output, what)?.let { return it }
        evidence.tool("set_volume", r.output, true, args)
        if (!r.output.startsWith("OK")) return failed(tr("$what did not work.", "$what 하지 못했어요."))
        return done(
            when (intent.ringer) {
                "silent" -> tr("Sound off.", "무음으로 바꿨어요.")
                "vibrate" -> tr("Vibrate mode is on.", "진동으로 바꿨어요.")
                "sound" -> tr("Sound on.", "소리를 켰어요.")
                else -> tr("Volume set to $percent%.", "음량을 $percent%로 맞췄어요.")
            },
        )
    }

    // ---- K45: a note to oneself in Telegram -------------------------------------------------------------------------

    /**
     * [text] to the user's own «Избранное» / «Saved Messages»: Telegram is opened, the chat is found by Telegram's own
     * search by its title (never by tapping through the chat list or the folder tabs), the text is typed in the message
     * field and the send button is tapped, which asks on its SEND card (RiskGuard: a messenger's send button is always a
     * strong SEND). Every step is checked by [MessengerGuard.Watch] as a model's would be. Not found: an honest «не
     * нашёл», nothing sent. Done only when the chat shows the text after the send.
     */
    private suspend fun FlowCollector<AgentEvent>.sendSelf(text: String): AgentEvent.Finished? {
        val apps = try {
            executor.installedApps()
        } catch (e: ServiceUnavailableException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        val app = apps.firstOrNull { MessengerGuard.isTelegram(it.packageName) }
            ?: return failed(tr("Telegram is not installed on this phone. Nothing was sent.", "이 휴대폰에 텔레그램이 없어요. 아무것도 보내지 않았어요."))
        return sendTo(MessengerGuard.Task.self(), text, app)
    }

    /**
     * The chat of [task] in [app] by its search ([sendSelf]'s way), then the text and its send card. K96: WhatsApp goes the
     * same way; the search starts from the list of chats, never from a chat that was left open; of two contacts of one name
     * ([who]) the chat is found by the number.
     */
    private suspend fun FlowCollector<AgentEvent>.sendTo(task: MessengerGuard.Task, text: String, app: AppInfo, who: Person? = null): AgentEvent.Finished {
        val watch = MessengerGuard.Watch(task)
        val shown = watch.task.shown
        val messenger = task.app.label
        fun diag(stage: String, screen: CompressedScreen?) = if (task.app == MessengerGuard.App.TELEGRAM) selfDiag(stage, screen) else ""
        val opened = tool("open_app", buildJsonObject { put("package", app.packageName); put("name", app.label) }, tr("Open app: ${app.label}", "앱 열기: ${app.label}"))
        ending(opened.output, tr("Opening «${app.label}»", "«${app.label}» 열기"))?.let { return it }
        if (lockScreen(opened.screen)) return failed(LOCKED)
        evidence.action(tr("Open app: ${app.label}", "앱 열기: ${app.label}"), !opened.output.startsWith("ERROR"))
        evidence.opened(app.label, app.packageName)
        var screen = opened.screen ?: return failed(watch.notFoundNote() + diag("открыт $messenger, экран не прочитан", null))
        watch.seen("open_app", opened.output, screen)

        /** One touch or field step on [screen], judged by the guard first; null when it did not go through. */
        suspend fun FlowCollector<AgentEvent>.step(name: String, args: JsonObject, label: String?, on: CompressedScreen): ToolResult? {
            if (watch.check(name, args, on) != MessengerGuard.Verdict.Allow) return null
            val r = tool(name, args, label, on)
            watch.seen(name, r.output, r.screen)
            return r
        }

        suspend fun FlowCollector<AgentEvent>.look(): Boolean {
            tool("wait", buildJsonObject { put("ms", RESULT_WAIT_MS) }, null)
            screen = tool("get_screen", JsonObject(emptyMap()), null).screen ?: return false
            watch.seen("get_screen", "", screen)
            return true
        }

        // A namesake's open chat has the right title too: only the number says whose it is.
        fun there(s: CompressedScreen) = who?.namesake != true && MessengerGuard.chatOpen(watch.task, s)

        // The messenger draws its chat list a moment after it opens: look again before giving up.
        var opens = 0
        while (opens < OPEN_LOOKS && !there(screen) &&
            (!task.app.owns(screen.packageName) || MessengerGuard.searchButton(screen) == null && !MessengerGuard.insideChat(screen))
        ) {
            opens++
            if (!look()) break
        }
        // It reopens where it was left (a chat, a group's topics): the chat list first.
        screen = ChatList.reach(app, screen, RESULT_WAIT_MS, ::there) { n, a, s, on -> tool(n, a, s, on) }
            ?: return failed(watch.notFoundNote() + diag("список чатов не открылся", screen))
        watch.seen("get_screen", "", screen)
        if (!there(screen)) {
            val search = MessengerGuard.searchButton(screen) ?: return failed(watch.notFoundNote() + diag("кнопка поиска не найдена", screen))
            val searching = tr("Searching in $messenger", "$messenger 검색")
            val tapped = step("tap", buildJsonObject { put("index", search) }, tr("Search in $messenger", "$messenger 검색하기"), screen)
                ?: return failed(watch.notFoundNote() + diag("нажатие на поиск не прошло", screen))
            ending(tapped.output, searching)?.let { return it }
            screen = tapped.screen ?: return failed(watch.notFoundNote() + diag("после поиска экран не прочитан", screen))
            val numbers = who?.phones.orEmpty().map { p -> p.filter(Char::isDigit) }.filter { it.length >= MIN_NUMBER }.flatMap { listOf(it, it.takeLast(NATIONAL)) }.distinct()
            val titles = when {
                who?.namesake == true -> numbers
                // K102: a messenger's search may stumble over the marks inside a name («Сергей, сантехник»): then its first part.
                !task.self -> listOf(task.said, task.said.split(NAME_MARKS).first().trim()).filter { it.isNotEmpty() }.distinct()
                else -> (if (Lang.current == AppLanguage.RUSSIAN) MessengerGuard.SELF_TITLES else MessengerGuard.SELF_TITLES.sortedBy { it != "Saved Messages" }).take(2)
            }
            // By the number only when the name fits several chats.
            val queries = ArrayDeque(titles)
            var several = false
            var found = false
            while (queries.isNotEmpty()) {
                val query = queries.removeFirst()
                val field = MessengerGuard.searchField(screen) ?: break
                val typed = step("type_text", buildJsonObject { put("index", field); put("text", query) }, tr("Search: $query", "검색: $query"), screen) ?: break
                ending(typed.output, searching)?.let { return it }
                screen = typed.screen ?: break
                // The results come a moment after the typing.
                var row = MessengerGuard.row(watch.task, screen)
                var looks = 0
                while (row == null && looks < RESULT_LOOKS) {
                    looks++
                    if (!look()) break
                    row = MessengerGuard.row(watch.task, screen)
                }
                // K96: the results of the query before may still stand there, or a second chat may come later.
                if (task.exact && row != null && look()) row = MessengerGuard.row(watch.task, screen)
                // K93: two chats of that very name: which of them is not a guess to make. K96: the number may tell.
                if (task.exact && row != null && MessengerGuard.rows(task, screen) > 1) {
                    if (!several && who?.namesake != true) queries.addAll(numbers)
                    several = true
                    continue
                }
                if (row == null) continue
                val opening = step("tap", buildJsonObject { put("index", row) }, tr("Open chat: $shown", "채팅 열기: $shown"), screen) ?: break
                ending(opening.output, tr("Opening the chat", "채팅 열기"))?.let { return it }
                screen = opening.screen ?: break
                if (MessengerGuard.chatOpen(watch.task, screen)) found = true
                if (found || task.exact) break
            }
            if (!found) {
                // K96: what was there instead: a group of that name, another chat.
                if (task.exact) (MessengerGuard.otherChat(task, screen) ?: MessengerGuard.otherRow(task, screen))?.let { return failed(it) }
                if (several || who?.namesake == true) {
                    return failed(tr("There are several chats «$shown». Nothing was sent.", "«$shown» 채팅이 여러 개 있어요. 아무것도 보내지 않았어요."))
                }
                // K84: a bot or a global result of the same name is never taken; the report says how many there were.
                val others = MessengerGuard.lookalikes(watch.task, screen)
                val global = if (MessengerGuard.foreignFrom(screen) != null) "да" else "нет"
                return failed(watch.notFoundNote() + diag("чат не найден в результатах (глобальный поиск: $global, чужих с тем же именем: $others)", screen))
            }
        }
        // K96: the line under the title («Оля, Папа, Вы») comes a moment later: without it a group looks like a person.
        if (task.exact && ChatHead.of(screen).about.isEmpty()) {
            look()
            if (!MessengerGuard.chatOpen(task, screen)) return failed(MessengerGuard.otherChat(task, screen) ?: watch.notFoundNote())
        }
        evidence.action(tr("Open chat: $shown", "채팅 열기: $shown"), true)
        return typeAndSend(watch, screen, text, messenger)
    }

    /** In the open chat of [watch]'s task: [text] in the message field, then the send button (its SEND card asks first). */
    private suspend fun FlowCollector<AgentEvent>.typeAndSend(watch: MessengerGuard.Watch, chat: CompressedScreen, text: String, messenger: String): AgentEvent.Finished {
        val task = watch.task
        // K96: the chat by its own whole title.
        val title = ChatHead.of(chat).title
        val shown = title?.takeIf { task.exact } ?: task.shown
        var screen = chat
        // K96: a draft is never typed over, however short; only what this app left there itself is.
        MessengerGuard.draft(screen)?.takeIf { !OwnText.isOurs(chat.packageName, title, it) }?.let {
            return failed(tr("There is an unsent draft in the chat «$shown». Nothing was sent: finish or erase it first.", "«$shown» 채팅에 보내지 않은 글이 있어요. 아무것도 보내지 않았어요. 먼저 정리해 주세요."))
        }
        val field = MessengerGuard.composer(screen) ?: return failed(watch.notFoundNote() + selfDiag("поле сообщения не найдено", screen))
        OwnText.typed(chat.packageName, title, text)
        val typed = tool("type_text", buildJsonObject { put("index", field); put("text", text) }, tr("Type: $text", "입력: $text"), screen)
        ending(typed.output, tr("Typing the message", "메시지 입력"))?.let { return it }
        screen = typed.screen ?: run {
            takeBack(task, title, text)
            return failed(tr("Typed the text, but could not read the chat after it. Nothing was sent.", "입력했지만 채팅을 읽지 못했어요. 아무것도 보내지 않았어요."))
        }
        // K102: a call, a notification or another chat came up meanwhile: its send button is not this message's.
        if (!MessengerGuard.chatOpen(task, screen) || ScreenSend.titleKey(ChatHead.of(screen).title) != ScreenSend.titleKey(title)) {
            takeBack(task, title, text)
            return failed(MessengerGuard.otherChat(task, screen) ?: tr("Something else came up on the screen before the message was sent. Nothing was sent.", "메시지를 보내기 전에 다른 화면이 나타났어요. 아무것도 보내지 않았어요."))
        }
        if (MessengerGuard.draft(screen)?.let { MessengerGuard.norm(it) == MessengerGuard.norm(text) } != true) {
            takeBack(task, title, text)
            return failed(tr("The message field in «$shown» does not hold your text. Nothing was sent.", "«$shown» 입력창에 말씀하신 글이 들어가지 않았어요. 아무것도 보내지 않았어요."))
        }
        val send = MessengerGuard.sendButton(screen)
        if (send == null) {
            takeBack(task, title, text)
            return failed(tr("Typed «$text» in «$shown», but found no send button. Nothing was sent.", "«$shown»에 «$text»을(를) 입력했지만 보내기 버튼을 찾지 못했어요. 아무것도 보내지 않았어요."))
        }
        val before = screen
        // The send button asks on its SEND card: a "no" there sends nothing.
        val sent = tool("tap", buildJsonObject { put("index", send) }, tr("Send to «$shown»: «$text»", "«$shown»에 보내기: «$text»"), screen)
        ending(sent.output, tr("Sending", "보내기"))?.let {
            takeBack(task, title, text)
            // K96: said in the user's language, not the tool's words for the model.
            if (sent.output.startsWith("STOPPED")) {
                return failed(tr("The chat on the screen changed while you were answering. Nothing was sent.", "답하시는 동안 화면의 채팅이 바뀌었어요. 아무것도 보내지 않았어요."))
            }
            return it
        }
        evidence.tool("tap", sent.output, !sent.output.startsWith("ERROR"))
        var after = sent.screen
        var looks = 0
        while (!went(task, text, before, after) && looks < SENT_LOOKS) {
            looks++
            tool("wait", buildJsonObject { put("ms", RESULT_WAIT_MS) }, null)
            after = tool("get_screen", JsonObject(emptyMap()), null).screen
        }
        return if (went(task, text, before, after)) {
            OwnText.clear()
            // K102: it stands in the chat, but the messenger itself says that it did not go, or there is no internet.
            notGone(text, before, after!!)?.let { return partial("", it) }
            done(tr("Sent «$text» to «$shown» in $messenger.", "$messenger «$shown»에 «$text»을(를) 보냈어요."), stay = true)
        } else {
            partial("", tr("Pressed send in «$shown», but could not see the message in the chat. Please look in $messenger.", "«$shown»에서 보내기를 눌렀지만 채팅에서 메시지를 보지 못했어요. ${messenger}에서 확인해 주세요."))
        }
    }

    /**
     * K96: whether [text] went out: the field no longer holds it, and the chat shows it once more than [before], or as its
     * last message when it was not the last (an older one may have scrolled away). The same words said earlier are no proof.
     */
    private fun went(task: MessengerGuard.Task, text: String, before: CompressedScreen, after: CompressedScreen?): Boolean {
        if (after == null || !MessengerGuard.chatOpen(task, after)) return false
        if (MessengerGuard.draft(after)?.let { MessengerGuard.norm(it) == MessengerGuard.norm(text) } == true) return false
        return ScreenSend.shown(text, after) > ScreenSend.shown(text, before) || ScreenSend.last(text, after) && !ScreenSend.last(text, before)
    }

    /** K102: why the message in the chat has not left the phone, or null. An older message's own mark is not this one's. */
    private suspend fun FlowCollector<AgentEvent>.notGone(text: String, before: CompressedScreen, after: CompressedScreen): String? {
        // The user's own words may tell of something «не отправлено» too.
        fun errors(s: CompressedScreen) = s.elements.entries.count { (i, n) ->
            !n.editable && listOfNotNull(s.fullLabels[i], n.contentDescription).any { ResultCheck.errorOnScreen(it.replace(text, " ", ignoreCase = true)) != null }
        }
        if (errors(after) > errors(before)) return tr("The messenger shows that the message was not sent. Look in the chat.", "메신저에 메시지를 보내지 못했다고 나와요. 채팅을 확인해 주세요.")
        if (!has("device_status")) return null
        val network = try {
            ((Json.parseToJsonElement(tool("device_status", JsonObject(emptyMap()), null).output) as? JsonObject)?.get("network") as? JsonPrimitive)?.content
        } catch (e: kotlinx.serialization.SerializationException) {
            null
        }
        return if (network == "none") tr("There is no internet: the message waits in the chat and will go when the internet is back.", "인터넷이 없어요. 메시지는 채팅에서 기다리다가 인터넷이 연결되면 보내져요.") else null
    }

    /** K96: not sent: the text typed here is taken out of the field, if it is still that very text in that very chat. */
    private suspend fun FlowCollector<AgentEvent>.takeBack(task: MessengerGuard.Task, title: String?, text: String) {
        val screen = tool("get_screen", JsonObject(emptyMap()), null).screen ?: return
        if (!MessengerGuard.chatOpen(task, screen) || ScreenSend.titleKey(ChatHead.of(screen).title) != ScreenSend.titleKey(title)) return
        val field = MessengerGuard.composer(screen) ?: return
        if (screen.elements[field]?.text?.trim() != text.trim()) return
        val r = tool("type_text", buildJsonObject { put("index", field); put("text", "") }, null, screen)
        if (r.output.startsWith("OK")) OwnText.clear()
    }

    // ---- K56: the phone's facts and the Settings pages ---------------------------------------------------------------

    /**
     * «Какая версия андроида», «сведения о телефоне»: Android and its SDK, the maker and the model, the maker's skin
     * (ColorOS, One UI, MIUI) when the system says it. Without the facts (a build that cannot read them) the «О телефоне»
     * page is opened instead, or (no open_uri in this run) the model's route.
     */
    private suspend fun FlowCollector<AgentEvent>.about(): AgentEvent.Finished? {
        val p = try {
            phone()
        } catch (e: Exception) {
            null
        }
        if (p == null || p.android.isBlank()) return if (has("open_uri")) settingsPage(QuickSettings.DEVICE_INFO) else null
        return done(QuickFacts.aboutText(p))
    }

    /**
     * K84 (D1): «сколько свободной памяти», «сколько заряда», «сколько оперативки»: the level from the system, at once.
     * Without it (a build that cannot read it) the storage or battery page of Settings is opened instead, or (RAM, or no
     * open_uri in this run) the model's route.
     */
    private suspend fun FlowCollector<AgentEvent>.status(intent: QuickIntent.PhoneStatus): AgentEvent.Finished? {
        val l = try {
            levels()
        } catch (e: Exception) {
            null
        }
        l?.let { QuickFacts.statusText(intent.fact, it, intent.viaSettings) }?.let { return done(it) }
        val page = when (intent.fact) {
            StatusFact.STORAGE -> QuickSettings.STORAGE
            StatusFact.BATTERY -> QuickSettings.BATTERY
            StatusFact.RAM -> null
        }
        return if (page != null && has("open_uri")) settingsPage(page) else null
    }

    /**
     * A page of Settings by its actions (the next one when the phone has no such page): open_uri through the executor, as
     * the model's call would be (a bare android.settings action asks nothing). Done only when the screen read after it is
     * a settings app; nothing is switched.
     */
    private suspend fun FlowCollector<AgentEvent>.settingsPage(page: QuickSettings, toggle: Boolean = false): AgentEvent.Finished? {
        val shown = page.title
        for ((i, uri) in page.actions.withIndex()) {
            val r = tool("open_uri", buildJsonObject { put("uri", uri) }, tr("Open settings: $shown", "설정 열기: $shown"))
            val out = r.output.trim()
            // This phone has no such page: the next action of it.
            if (out.startsWith("ERROR") && !out.startsWith("ERROR: LOCKED") && i < page.actions.lastIndex) continue
            ending(out, tr("Opening the settings page «$shown»", "설정 «$shown» 열기"))?.let { return it }
            evidence.action(tr("Open settings: $shown", "설정 열기: $shown"), true)
            r.screen?.let { evidence.screen = it }
            val after = r.screen
            return if (after != null && !after.captureBlocked && SystemSwitch.isSettingsPackage(after.packageName)) {
                // K93: «включи вайфай»: the page only, and said so.
                val rest = if (toggle) " " + tr("I do not switch it myself: change it on this page.", "직접 바꾸지는 않아요. 이 화면에서 바꿔 주세요.") else ""
                done(tr("Opened settings: $shown.", "설정을 열었어요: $shown.") + rest, stay = true)
            } else {
                partial("", tr("Asked the phone to open the settings page «$shown», but it did not appear.", "설정 «$shown»을(를) 열라고 했지만 화면이 보이지 않았어요."))
            }
        }
        return null
    }

    private fun clockNow(): AgentEvent.Finished {
        val time = now().format(DateTimeFormatter.ofPattern("H:mm"))
        return done(tr("It is $time.", "지금 ${time}이에요."))
    }

    // ---- the date --------------------------------------------------------------------------------------------------------

    /** «в пятницу, 25 декабря». */
    private fun dayText(d: ZonedDateTime): String = when (Lang.current) {
        AppLanguage.RUSSIAN -> listOf("в понедельник", "во вторник", "в среду", "в четверг", "в пятницу", "в субботу", "в воскресенье")[d.dayOfWeek.value - 1] +
            d.format(DateTimeFormatter.ofPattern(", d MMMM,", Locale.forLanguageTag("ru")))
        AppLanguage.KOREAN -> d.format(DateTimeFormatter.ofPattern("M월 d일 EEEE", Locale.KOREAN))
        AppLanguage.ENGLISH -> d.format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.ENGLISH))
    }

    private fun today(days: Int = 0): String {
        val d = now().plusDays(days.toLong())
        val locale = when (Lang.current) {
            AppLanguage.RUSSIAN -> Locale.forLanguageTag("ru")
            AppLanguage.KOREAN -> Locale.KOREAN
            AppLanguage.ENGLISH -> Locale.ENGLISH
        }
        val pattern = if (Lang.current == AppLanguage.ENGLISH) "EEEE, MMMM d, yyyy" else if (Lang.current == AppLanguage.KOREAN) "yyyy년 M월 d일 EEEE" else "EEEE, d MMMM yyyy"
        val text = d.format(DateTimeFormatter.ofPattern(pattern, locale))
        return when (days) {
            0 -> tr("Today is $text.", "오늘은 ${text}이에요.")
            1 -> tr("Tomorrow is $text.", "내일은 ${text}이에요.")
            -1 -> tr("Yesterday was $text.", "어제는 ${text}이었어요.")
            else -> text.replaceFirstChar { it.uppercase() } + "."
        }
    }

    /**
     * K93: a length said in full («1 час 20 минут»), so the user hears at once what was understood. Russian numbers take
     * their own endings; the other languages keep the clock tool's words.
     */
    private fun lengthWords(seconds: Int): String {
        if (Lang.current != AppLanguage.RUSSIAN) return AlarmTool.durationWords(seconds)
        fun form(n: Int, one: String, few: String, many: String) = when {
            n % 100 in 11..14 -> many
            n % 10 == 1 -> one
            n % 10 in 2..4 -> few
            else -> many
        }
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return listOfNotNull(
            if (h > 0) "$h " + form(h, "час", "часа", "часов") else null,
            if (m > 0) "$m " + form(m, "минуту", "минуты", "минут") else null,
            if (s > 0) "$s " + form(s, "секунду", "секунды", "секунд") else null,
        ).joinToString(" ")
    }

    companion object {
        /**
         * K54: what the model is told before the screen of the app [openFirst] opened ([label]; [reached]: its screen came
         * up) and the [rest] of the user's request it is to do (the tool protocol is English, like every other result).
         */
        fun handoff(label: String, reached: Boolean, rest: String): String =
            if (reached) {
                "Lucirion Voice has already opened «$label» for the first part of the user's request (open_app is done: do not " +
                    "open it again). Now do the rest of the request: «$rest». The screen of «$label» is below."
            } else {
                "Lucirion Voice asked the phone to open «$label» for the first part of the user's request, but its screen did not " +
                    "come up. Look at the screen below; if «$label» is not on it, call open_app for it. Then do the rest " +
                    "of the request: «$rest»."
            }

        /** The line on a reply the code gave without the model (next to K42's 📱 / 💻 / ☁️). */
        val BADGE: String get() = "⚡ " + tr("Without the neural network · on the phone", "신경망 없이 · 휴대폰에서")

        /** K102: an app asked to open whose screen never came up. */
        internal fun notReached(label: String): String = tr("Asked the phone to open «$label», but its screen did not appear.", "«$label»을(를) 열라고 했지만 화면이 보이지 않았어요.")

        private val LOCKED: String get() = tr("The phone is locked: unlock it for this.", "휴대폰이 잠겨 있어요: 이 일은 잠금을 풀고 해 주세요.")

        /** K50: «отправь себе в телеграм» with no text: the question, and nothing is opened or sent. */
        internal val ASK_SELF_TEXT: String get() = tr("What should I send to your «Saved Messages»?", "«저장된 메시지»에 무엇을 보낼까요?")

        private const val MAX_OPTIONS = 4
        private val NAME_MARKS = Regex("[^\\p{L}\\p{N} '-]")

        /** K102: apps that take the directions, by their package; and the phone's own «open with». */
        private val MAPS = listOf("map", "navi", "dublgis", "waze", "sygic", "osmand")
        private val CHOOSERS = setOf("android", "com.android.intentresolver")

        /** K102: «в ватсап бизнес …»: the parser leaves the word at the head of the text. */
        private val BUSINESS = Regex("^(?:бизнес|business)\\s+(?=\\S)", RegexOption.IGNORE_CASE)

        /** K93: how many last calls are said. */
        private const val CALLS_SAID = 5

        /** K45: how often, and how long apart, Telegram's search results are looked for after the typing. */
        private const val RESULT_LOOKS = 3
        private const val OPEN_LOOKS = 4

        /** K96: looks for the sent message after the first; a number of fewer digits finds nobody in a search. */
        private const val SENT_LOOKS = 2
        private const val MIN_NUMBER = 7
        private const val NATIONAL = 10
        private const val RESULT_WAIT_MS = 700

        private val TRACE: java.util.logging.Logger = java.util.logging.Logger.getLogger("PU_TRACE")
    }
}

/** GOLOS K93: «что ты умеешь», «кто ты», «ты меня слышишь»: short, with examples that work without the model. */
internal object QuickHelp {
    fun text(ask: QuickIntent.Help): String = when {
        ask.hear -> tr("Yes, I hear you.", "네, 듣고 있어요.") + " " + EXAMPLES
        ask.who -> tr("I am Lucirion Voice, your phone's voice helper.", "저는 Lucirion Voice, 휴대폰 음성 도우미예요.") + " " + EXAMPLES
        else -> tr("I do what you say on the phone.", "말씀하신 일을 휴대폰에서 해요.") + " " + EXAMPLES
    }

    private val EXAMPLES: String
        get() = tr(
            "For example: «open Telegram», «call mom», «wake me at seven», «read my messages», «what is on the screen», «find the nearest pharmacy». To stop, say «stop».",
            "예를 들면: «텔레그램 열어 줘», «엄마에게 전화해», «7시에 깨워 줘», «메시지 읽어 줘», «화면에 뭐가 있어», «가까운 약국 찾아 줘». 멈추려면 «그만»이라고 말하세요.",
        )
}

/** K43: the installed app the user named, for a quick «открой …». */
internal object QuickApps {
    sealed interface Found {
        data class One(val app: AppInfo) : Found
        data class Many(val apps: List<AppInfo>) : Found
        data object None : Found
    }

    /** Spoken and Russian names of apps, against words of their labels and packages. */
    private val ALIASES: Map<String, List<String>> = mapOf(
        "телеграм" to listOf("telegram"), "телеграмм" to listOf("telegram"), "телега" to listOf("telegram"), "телегу" to listOf("telegram"),
        "ватсап" to listOf("whatsapp"), "вотсап" to listOf("whatsapp"), "вацап" to listOf("whatsapp"), "ватсапп" to listOf("whatsapp"), "вотсапп" to listOf("whatsapp"),
        "вайбер" to listOf("viber"), "вк" to listOf("vkontakte", "vk"), "вконтакте" to listOf("vkontakte"),
        "ютуб" to listOf("youtube"), "ютьюб" to listOf("youtube"), "инстаграм" to listOf("instagram"), "инсту" to listOf("instagram"),
        "хром" to listOf("chrome"), "гугл хром" to listOf("chrome"), "браузер" to listOf("browser", "chrome"),
        "гмейл" to listOf("gmail"), "джимейл" to listOf("gmail"), "почта" to listOf("mail", "gmail"), "почту" to listOf("mail", "gmail"),
        "камера" to listOf("camera"), "камеру" to listOf("camera"), "часы" to listOf("clock"), "будильник" to listOf("clock"),
        "калькулятор" to listOf("calculator"), "календарь" to listOf("calendar"), "контакты" to listOf("contacts"),
        "телефон" to listOf("dialer"), "звонилку" to listOf("dialer"), "сообщения" to listOf("messaging", "mms"), "смс" to listOf("messaging", "mms"),
        "галерея" to listOf("gallery", "photos"), "галерею" to listOf("gallery", "photos"), "фото" to listOf("photos", "gallery"),
        "карты" to listOf("maps"), "гугл карты" to listOf("maps"), "музыка" to listOf("music"), "музыку" to listOf("music"),
        "плей маркет" to listOf("vending"), "плеймаркет" to listOf("vending"), "гугл плей" to listOf("vending"),
        "файлы" to listOf("files", "documentsui"), "проводник" to listOf("files", "documentsui"),
        "диктофон" to listOf("recorder"), "заметки" to listOf("notes", "keep"), "погода" to listOf("weather"), "погоду" to listOf("weather"),
        // GOLOS K93: more spoken names.
        "телеграмму" to listOf("telegram"), "телеграмма" to listOf("telegram"),
        "фотоаппарат" to listOf("camera"), "фотки" to listOf("gallery", "photos"), "фотографии" to listOf("gallery", "photos"),
        "фоточки" to listOf("gallery", "photos"), "снимки" to listOf("gallery", "photos"),
        "телефонную книгу" to listOf("contacts"), "телефонная книга" to listOf("contacts"), "записную книжку" to listOf("contacts"),
        "магазин приложений" to listOf("vending"), "плэй маркет" to listOf("vending"),
        "почту гугл" to listOf("gmail"), "гугл почту" to listOf("gmail"), "яндекс карты" to listOf("yandexmaps"), "яндекс навигатор" to listOf("yandexnavi"),
        "госуслуги" to listOf("rostel", "gosuslugi"),
        "тикток" to listOf("tiktok", "musically"), "спотифай" to listOf("spotify"), "яндекс" to listOf("yandex"), "макс" to listOf("oneme"),
        // GOLOS K73: WhatsApp Business (com.whatsapp.w4b) by its spoken names; plain «вотсап» matches both WhatsApps.
        "бизнес" to listOf("w4b"), "ватсап бизнес" to listOf("w4b"), "вотсап бизнес" to listOf("w4b"), "вацап бизнес" to listOf("w4b"),
        "ватсапп бизнес" to listOf("w4b"), "вотсапп бизнес" to listOf("w4b"), "whatsapp бизнес" to listOf("w4b"),
        "бизнес ватсап" to listOf("w4b"), "бизнес вотсап" to listOf("w4b"), "ватсап business" to listOf("w4b"), "вотсап business" to listOf("w4b"),
    )

    /** GOLOS K71: the spoken names above and what they point at, for the fuzzy layer's app names (read only). */
    val spokenNames: Map<String, List<String>> get() = ALIASES

    /** The settings apps' labels when there is more than one candidate. */
    private val SETTINGS_LABELS = setOf("настройки", "settings", "параметры")

    fun resolve(intent: QuickIntent.OpenApp, apps: List<AppInfo>): Found {
        if (intent.settings) {
            val all = apps.filter { SystemSwitch.isSettingsPackage(it.packageName) }
            val pick = all.firstOrNull { it.packageName == "com.android.settings" }
                ?: all.firstOrNull { norm(it.label) in SETTINGS_LABELS }
                ?: all.singleOrNull()
            return pick?.let { Found.One(it) } ?: Found.None
        }
        val forms = forms(intent.name)
        val aliases = forms.flatMap { ALIASES[it].orEmpty() }.distinct()
        // K73: an alias of the whole phrase («вотсап бизнес», «WhatsApp бизнес») outranks a label it only starts with.
        val phrase = forms.filter { ' ' in it }.flatMap { ALIASES[it].orEmpty() }.distinct()
        val said = forms.first().split(' ')
        val scored = apps.map { app ->
            val label = norm(app.label)
            val pkg = app.packageName.lowercase()
            val score = when {
                forms.any { it == label } -> 4
                phrase.any { a -> label.split(' ', '.', '-').any { it == a } || pkg.split('.').any { it == a } } -> 4
                // «инстаграмм»: one letter more. A longer name than the label is another app («яндекс навигатор» is not «Яндекс»).
                forms.any { it.length >= 4 && (label.startsWith(it) || it.startsWith(label) && label.length >= 4 && it.length - label.length <= 3 && ' ' !in it.drop(label.length)) } -> 3
                // «яндекс навигатор» for «Навигатор» of Yandex: every word is in the label or, the maker's, in the package.
                said.size > 1 && said.any { w -> label.split(' ', '.', '-').any { it == w } } && said.all { w -> label.split(' ', '.', '-').any { it == w } || MAKERS[w]?.let { it in pkg } == true } -> 3
                aliases.any { a -> label.split(' ', '.', '-').any { it == a } || pkg.split('.').any { it == a } } -> 3
                aliases.any { a -> a.length >= 4 && (a in label || a in pkg) } -> 2
                forms.any { it.length >= 3 && it in label } -> 1
                else -> 0
            }
            app to score
        }.filter { it.second > 0 }
        val best = scored.maxOfOrNull { it.second } ?: return Found.None
        val top = scored.filter { it.second == best }.map { it.first }.distinctBy { it.packageName }
        return when {
            top.size == 1 -> Found.One(top[0])
            // The same label twice (a work profile, a clone): the first one, as the launcher lists them.
            top.map { norm(it.label) }.distinct().size == 1 -> Found.One(top[0])
            else -> Found.Many(top.take(4))
        }
    }

    /**
     * [name] and its nominative when it is an accusative («камеру» → «камера», «галерею» → «галерея»), or (K54, «в
     * телеграме найди …») a prepositional of a name that ends in a consonant («телеграме» → «телеграм», «ютубе» → «ютуб»).
     */
    private fun forms(name: String): List<String> {
        val n = norm(name)
        val out = linkedSetOf(n)
        if (n.length >= 4) {
            when {
                n.endsWith("у") -> out += n.dropLast(1) + "а"
                n.endsWith("ю") -> out += n.dropLast(1) + "я"
                n.endsWith("мм") -> out += n.dropLast(1)
                n.length >= 5 && n.endsWith("е") -> out += n.dropLast(1)
            }
        }
        return out.toList()
    }

    private fun norm(s: String) = s.lowercase().replace('ё', 'е').replace(Regex("\\s+"), " ").trim()

    /** Makers whose name people say before the app's own. */
    private val MAKERS = mapOf("яндекс" to "yandex", "гугл" to "google", "google" to "google", "самсунг" to "samsung", "майкрософт" to "microsoft", "сбер" to "sber")

    /** Apps people ask for by these names, on the phone or not. */
    private val WELL_KNOWN = listOf(
        "госуслуг", "сбер", "тинькофф", "т-банк", "втб", "альфа", "авито", "озон", "ozon", "вайлдберриз", "вайлдберис", "алиэкспресс", "навигатор", "такси", "еда", "маркет", "музык", "самокат", "лавка",
        "фейсбук", "твиттер", "скайп", "зум", "zoom", "netflix", "нетфликс", "кинопоиск", "иви", "окко", "одноклассник", "дзен", "пинтерест", "дискорд", "роблокс", "майнкрафт", "тиндер", "убер",
        "2гис", "дубльгис", "мтс", "билайн", "мегафон", "теле2", "аптека", "термометр", "компас", "лупа", "переводчик",
    )

    /** Whether [name] was surely heard as an app's name: a known one, or a Latin one («такого приложения нет» may be said of it). */
    fun surelyApp(name: String): Boolean {
        val n = norm(name)
        if (n.split(' ').size > 3) return false
        return forms(n).any { it in ALIASES } || n.all { it in 'a'..'z' || it == ' ' || it.isDigit() } || n.split(' ').any { w -> WELL_KNOWN.any { w.startsWith(it) } || w in MAKERS }
    }
}
