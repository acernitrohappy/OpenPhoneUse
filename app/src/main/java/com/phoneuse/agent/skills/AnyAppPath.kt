package com.phoneuse.agent.skills

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.QuickParser
import com.phoneuse.agent.RunEvidence
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.ToolResult
import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.risk.BankAppPolicy
import com.phoneuse.screen.CompressedScreen
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * GOLOS K67 «Любое приложение голосом»: the phone's own free ways first, no paid API, no model: a web search and a map
 * of places around by a link the system opens (open_uri: https:, geo:), a reply through the notification's own reply
 * action (reply_message), a document read off the screen (get_screen). Every call goes through the run's
 * [ToolExecutor], as a model's would: UriRisk's card for a link that carries a query, the SEND card of a reply (it names
 * the sender, the app and the whole text; the voice reads it out), BankAppPolicy, the screen-privacy checks.
 *
 * Each answer is honest: what was opened or read, or why not («нет уведомления от Маши», «на экране нет текста
 * документа»), and nothing is called «готово» that was not checked. [perform] returns null only when the run lacks the
 * tools (the request goes its usual way, to the model).
 */
internal class AnyAppPath(
    private val executor: ToolExecutor,
    private val evidence: RunEvidence,
    private val book: SkillBook,
    private val lookWaitMs: Int = SkillEngine.LOOK_WAIT_MS,
) {
    private var seq = 0

    suspend fun FlowCollector<AgentEvent>.perform(ask: SkillPhrases.Ask): AgentEvent.Finished? = when (ask) {
        is SkillPhrases.Ask.WebSearch -> if (has("open_uri")) web(ask.query) else null
        is SkillPhrases.Ask.Nearby -> if (has("open_uri")) nearby(ask) else null
        is SkillPhrases.Ask.Reply -> if (has(READ) && has(REPLY)) reply(ask) else null
        SkillPhrases.Ask.ReadDocument -> if (has("get_screen")) document() else null
        SkillPhrases.Ask.ReadMore -> more()
        else -> null
    }

    private fun has(tool: String): Boolean = tool !in executor.unavailable && executor.specs.any { it.name == tool }

    // ---- «найди в гугле …» -------------------------------------------------------------------------------------------

    /**
     * The search page in the browser by its link. The link carries the query out of the phone, so UriRisk asks on its
     * card first (the whole address, read out); a «no» opens nothing.
     */
    private suspend fun FlowCollector<AgentEvent>.web(query: String): AgentEvent.Finished {
        val r = tool("open_uri", buildJsonObject { put("uri", webLink(query)) }, tr("Search the web: $query", "웹 검색: $query"))
        val out = r.output.trimStart()
        return when {
            out.startsWith("CANCELLED") -> failed(tr("Did not open the search: you did not confirm it.", "검색을 열지 않았어요. 확인하지 않았어요."))
            // K90: the link was taken, but nothing came to the front: not «результаты на экране».
            out.startsWith("OK") && nothingOpened(r.screen) ->
                AgentEvent.Finished("", false, TaskStatus.PARTIAL, tr("Asked the phone to open the web search «$query», but no browser appeared.", "웹 검색 «$query»을(를) 열라고 했지만 브라우저가 보이지 않았어요."))
            out.startsWith("OK") -> {
                evidence.action(tr("Search the web: $query", "웹 검색: $query"), true)
                AgentEvent.Finished(tr("Opened the web search «$query»: the results are on the screen.", "웹 검색 «$query»을(를) 열었어요. 결과가 화면에 있어요."), true, TaskStatus.COMPLETED)
            }
            else -> failed(tr("Could not open the web search: no browser opened the link.", "웹 검색을 열지 못했어요. 링크를 여는 브라우저가 없어요."))
        }
    }

    // ---- «найди ближайшую аптеку» ------------------------------------------------------------------------------------

    /**
     * The map app with [ask]'s places around the phone (geo:0,0?q=…: the map searches near the phone's own location),
     * then, if the screen can be read, its first three places with their distances, read off the tree.
     */
    private suspend fun FlowCollector<AgentEvent>.nearby(ask: SkillPhrases.Ask.Nearby): AgentEvent.Finished {
        val what = ask.what
        val r = tool("open_uri", buildJsonObject { put("uri", geoLink(what)) }, tr("Map: $what nearby", "지도: 근처 $what"))
        val out = r.output.trimStart()
        if (out.startsWith("CANCELLED")) return failed(tr("Did not open the map: you did not confirm it.", "지도를 열지 않았어요. 확인하지 않았어요."))
        if (!out.startsWith("OK")) return failed(tr("Could not open a map: no map app took the link. Install Google Maps or another map.", "지도를 열지 못했어요. 링크를 여는 지도 앱이 없어요."))
        evidence.action(tr("Map: $what nearby", "지도: 근처 $what"), true)
        var screen = r.screen
        var places = screen?.let { ScreenText.places(it, what) }.orEmpty()
        var looks = 0
        while (places.isEmpty() && looks < NEAR_LOOKS && !chooser(screen)) {
            looks++
            screen = look() ?: screen
            places = screen?.let { ScreenText.places(it, what) }.orEmpty()
        }
        val opened = tr("Opened the map with «${what}» nearby.", "근처 «${what}» 지도를 열었어요.")
        if (chooser(screen)) {
            return AgentEvent.Finished(tr("The phone asks which map to open «${what}» with: choose one on the screen.", "어느 지도로 «${what}»을(를) 열지 휴대폰이 묻고 있어요. 화면에서 골라 주세요."), true, TaskStatus.PARTIAL)
        }
        if (places.isEmpty()) {
            // K90: the link was taken, but was a map opened, and did it find anything?
            if (nothingOpened(screen)) {
                return AgentEvent.Finished("", false, TaskStatus.PARTIAL, tr("Asked the phone to open the map with «${what}» nearby, but the map did not appear.", "근처 «${what}» 지도를 열라고 했지만 지도가 보이지 않았어요."))
            }
            if (screen?.fullLabels?.values?.any(SkillMatch::nothingFound) == true) {
                return failed(tr("The map found no «${what}» nearby.", "지도에서 근처 «${what}»을(를) 찾지 못했어요."))
            }
        }
        if (places.isEmpty()) return AgentEvent.Finished("$opened " + tr("I could not read the list: look at the screen.", "목록은 읽지 못했어요. 화면을 봐 주세요."), true, TaskStatus.COMPLETED)
        val list = places.joinToString("; ") { "${it.name} — ${it.distance}" }
        return AgentEvent.Finished("$opened " + tr("The first: $list.", "처음 몇 곳: $list."), true, TaskStatus.COMPLETED)
    }

    /** K90: the screen after a link is still the home screen or the system's: no app took it. A screen that was not given is not judged. */
    private fun nothingOpened(screen: CompressedScreen?): Boolean {
        val front = (screen ?: return false).packageName
        return front == null || front == "com.android.systemui" || PathDemo.homeScreen(front)
    }

    /** The system's «open with» sheet (several map apps, none chosen): the user's choice, not the code's. */
    private fun chooser(screen: CompressedScreen?): Boolean = screen?.packageName in CHOOSERS

    // ---- «ответь Маше, что буду через десять минут» --------------------------------------------------------------------

    /**
     * The reply through the notification of [ask]'s sender: read_messages lists the senders now in the shade (by id),
     * the one whose name is [SkillPhrases.Ask.Reply.who] is answered by reply_message, which asks on its SEND card with
     * the name, the app and the whole text (read out by the voice). Nothing is sent without a «yes»; a sender not in the
     * notifications, two of that name, or a notification without a reply button: said so, nothing sent.
     */
    private suspend fun FlowCollector<AgentEvent>.reply(ask: SkillPhrases.Ask.Reply): AgentEvent.Finished? {
        val read = tool(READ, JsonObject(emptyMap()), tr("Read the notifications", "알림 읽기"))
        val out = read.output.trim()
        if (out.startsWith("권한 필요") || read.card != null) {
            return failed(tr("Lucirion Voice cannot read notifications yet. Allow it on the card below and ask again.", "아직 알림을 읽을 수 없어요. 아래 카드에서 허용하고 다시 말해 주세요."))
        }
        val root = try {
            Json.parseToJsonElement(out) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return failed(tr("Could not read the notifications now. Nothing was sent.", "지금은 알림을 읽지 못했어요. 아무것도 보내지 않았어요."))
        val items = (root["items"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        // A cloud model's run gets no names (K38): the reply by a name is the model's way, which asks the user.
        if (items.isNotEmpty() && items.none { name(it) != null }) return null
        val forms = (QuickParser.nameForms(ask.who) + KinNames.alternates(ask.who)).distinct()
        // K102: «ответь маме в вайбере ок»: her message of another messenger is not the one to answer.
        val there = com.phoneuse.agent.OtherMessenger.replyIn(ask.text)
        val text = there?.second ?: ask.text
        val hits = items.filter { there == null || str(it, "app").orEmpty().contains(there.first, ignoreCase = true) }.filter { item -> name(item)?.let { n -> forms.any { f -> SkillMatch.words(f, listOf(n)) >= NAME_FIT } } == true }
        val who = ask.who + there?.let { " (${it.first})" }.orEmpty()
        if (hits.isEmpty()) {
            return failed(tr(
                "There is no new message from «${who}» in the notifications: a reply goes only to someone whose message is there. Nothing was sent.",
                "알림에 «${who}»의 새 메시지가 없어요. 답장은 알림에 메시지가 있는 사람에게만 보낼 수 있어요. 아무것도 보내지 않았어요.",
            ))
        }
        if (hits.size > 1) {
            val names = hits.joinToString(", ") { "${name(it)} (${str(it, "app")})" }
            return AgentEvent.Finished(tr("I found several: $names. Whom should I answer?", "여러 명이 있어요: $names. 누구에게 답장할까요?"), false, TaskStatus.COMPLETED)
        }
        val chat = hits.single()
        val shown = "${name(chat)} (${str(chat, "app")})"
        if (str(chat, "can_reply") != "true") {
            return failed(tr(
                "The notification from $shown has no reply button, so I cannot answer without opening the app. Nothing was sent.",
                "$shown 알림에 답장 버튼이 없어서 앱을 열지 않고는 답장할 수 없어요. 아무것도 보내지 않았어요.",
            ))
        }
        val r = tool(REPLY, buildJsonObject { put("id", str(chat, "id").orEmpty()); put("text", text) }, tr("Reply to $shown", "${shown}에게 답장"))
        val res = r.output.trimStart()
        return when {
            res.startsWith("OK") -> {
                evidence.action(tr("Reply to $shown", "${shown}에게 답장"), true)
                AgentEvent.Finished(tr("Handed the reply for $shown to the app: «$text».", "${shown}에게 보낼 답장을 앱에 넘겼어요: «$text»."), false, TaskStatus.COMPLETED)
            }
            res.startsWith("CANCELLED") -> failed(tr("Did not send: you did not confirm it.", "보내지 않았어요. 확인하지 않았어요."))
            res.startsWith("NO_REPLY_ACTION") -> failed(tr(
                "The notification from $shown has no reply button, so I cannot answer without opening the app. Nothing was sent.",
                "$shown 알림에 답장 버튼이 없어서 앱을 열지 않고는 답장할 수 없어요. 아무것도 보내지 않았어요.",
            ))
            else -> failed(tr("Not sent: the notification of $shown is gone or did not take the reply.", "보내지 못했어요. $shown 알림이 사라졌거나 답장을 받지 않았어요."))
        }
    }

    private fun name(item: JsonObject): String? = str(item, "from") ?: str(item, "group")

    private fun str(o: JsonObject, key: String): String? = (o[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }

    // ---- «прочитай документ» -------------------------------------------------------------------------------------------

    /**
     * The text of the document on the screen (a PDF, a text file, a page in the viewer), read off the accessibility tree
     * in parts for the voice; «читай дальше» says the next part. No text there (a scan, a picture, an app that hides its
     * screen, or no document open): said so.
     */
    private suspend fun FlowCollector<AgentEvent>.document(): AgentEvent.Finished {
        book.reading = emptyList()
        val r = tool("get_screen", JsonObject(emptyMap()), tr("Read the screen", "화면 읽기"))
        val screen = r.screen ?: return failed(tr(
            "I cannot read this screen (the app hides it or it was not allowed). Nothing to read.",
            "이 화면은 읽을 수 없어요 (앱이 숨기거나 허용되지 않았어요).",
        ))
        val pkg = screen.packageName
        if (BankAppPolicy.isBlocked(pkg, pkg?.let { executor.labelOf(it) })) return failed(BankAppPolicy.userMessage())
        val text = ScreenText.document(screen)
        if (text.isEmpty()) {
            return failed(tr(
                "I see no document text on the screen: open the document or the file first. A scan or a picture has no text to read.",
                "화면에 문서 글자가 보이지 않아요. 먼저 문서나 파일을 열어 주세요. 스캔이나 사진에는 읽을 글자가 없어요.",
            ))
        }
        evidence.action(tr("Read the document", "문서 읽기"), true)
        return say(ScreenText.parts(text))
    }

    private fun more(): AgentEvent.Finished {
        val left = book.reading
        if (left.isEmpty()) return failed(tr("There is nothing more to read: say «read the document» on a document's screen.", "더 읽을 것이 없어요. 문서 화면에서 «문서 읽어 줘»라고 말해 주세요."))
        return say(left)
    }

    /** The first of [parts] as the answer; the rest kept for «читай дальше». */
    private fun say(parts: List<String>): AgentEvent.Finished {
        book.reading = parts.drop(1)
        val tail = if (parts.size > 1) "\n\n" + tr("Say «read on» for more.", "더 들으려면 «계속 읽어»라고 말해 주세요.") else ""
        return AgentEvent.Finished(parts.first() + tail, true, TaskStatus.COMPLETED)
    }

    // ---- running -------------------------------------------------------------------------------------------------------

    /** A short wait, then the screen read again; null when it could not be read. */
    private suspend fun FlowCollector<AgentEvent>.look(): CompressedScreen? {
        if (lookWaitMs > 0) tool("wait", buildJsonObject { put("ms", lookWaitMs) }, null)
        return tool("get_screen", JsonObject(emptyMap()), null).screen
    }

    private suspend fun FlowCollector<AgentEvent>.tool(name: String, args: JsonObject, shown: String?): ToolResult {
        if (name in ToolExecutor.DEVICE_TOOLS) emit(AgentEvent.DeviceUse)
        shown?.let { emit(AgentEvent.Acting("⚡ $it")) }
        val call = InputItem.FunctionCall("k67_${seq++}", name, args.toString())
        val r = executor.execute(call, null)
        r.card?.let { emit(AgentEvent.Card(it)) }
        evidence.tool(name, r.output, !r.output.trimStart().startsWith("ERROR"))
        return r
    }

    private fun failed(why: String) = AgentEvent.Finished("", false, TaskStatus.FAILED, why)

    companion object {
        const val READ = "read_messages"
        const val REPLY = "reply_message"

        /** Extra looks for a map's list to draw. */
        const val NEAR_LOOKS = 4

        /** How well a name said must fit a sender's («Маша» → «Маша Иванова»: a name that starts with it). */
        private const val NAME_FIT = 40

        private val CHOOSERS = setOf("android", "com.android.intentresolver")

        /** Only the characters that would break a query's link are escaped; the words stay readable on the card. */
        private fun q(s: String): String = s.trim().replace("%", "%25").replace("&", "%26").replace("#", "%23").replace("+", "%2B")
            .replace("?", "%3F").replace("=", "%3D").replace(Regex("\\s+"), "+")

        /** Google's results page for [query] (any browser opens it). */
        fun webLink(query: String): String = "https://www.google.com/search?q=${q(query)}"

        /** [what] around the phone in the map app (geo:0,0: the map's own location). */
        fun geoLink(what: String): String = "geo:0,0?q=${q(what)}"
    }
}
