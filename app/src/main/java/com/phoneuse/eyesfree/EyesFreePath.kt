package com.phoneuse.eyesfree

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.RunEvidence
import com.phoneuse.agent.ServiceUnavailableException
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.ToolResult
import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.risk.BankAppPolicy
import com.phoneuse.screen.CompressedScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * GOLOS K65: what this run knows for the «Глаза закрыты» commands. [mode]: Settings «Без экрана» (after an action the
 * new screen is described briefly); [vision]: this run's model gets the screen as a picture (the computer, the cloud or
 * a phone model that sees), so «что на фото» is its job and goes to it as before.
 */
data class EyesFreeOptions(val mode: Boolean = false, val vision: Boolean = false)

/**
 * GOLOS K65 «Глаза закрыты: экран голосом»: the screen commands ([EyesFreeCommand]) done by the code, without the model.
 * Every read and every touch goes through the run's own [ToolExecutor], exactly as a model's call would: get_screen
 * (the cloud screen gate and the bank policy apply to it), tap (RiskGuard and its confirmation cards, banking apps
 * refused, a send always asks: user_authorized is never set here), scroll and press_key. Nothing is pressed that was not
 * found by its words on the live screen; when it is not found the user hears what there is instead.
 *
 * [perform] returns the run's end, or null when the message is not such a command (or «что на фото» with a model that
 * sees): then the quick commands and the model go on as before. Null only before any tool ran.
 */
internal class EyesFreePath(
    private val executor: ToolExecutor,
    private val evidence: RunEvidence,
    private val options: EyesFreeOptions = EyesFreeOptions(),
) {
    private var seq = 0

    /** The last get_screen's output, for an honest word when it gave no screen (a locked phone). */
    private var lastLook = ""

    suspend fun FlowCollector<AgentEvent>.perform(message: String): AgentEvent.Finished? {
        val command = EyesFreeCommand.parse(message) ?: return null
        if (command is EyesFreeCommand.Photo && options.vision) return null
        if (command is EyesFreeCommand.ReadMore && command.bare && !EyesFreeMemory.reading()) return null
        if (needs(command).any { !has(it) }) return null
        return when (command) {
            EyesFreeCommand.Describe -> look { s, r -> remember(s, r); done(ScreenDescriber.describe(r)) }
            // K93: «где я нахожусь», «какой это адрес»: the app is told, and that the place itself is not known here (an address
            // needs the internet and the map's server).
            EyesFreeCommand.Where -> look { _, r ->
                val place = PLACE.containsMatchIn(message.lowercase())
                val app = if ("адрес" in message.lowercase()) "" else ScreenDescriber.whereText(r)
                done(app + if (place) " " + tr("I cannot tell your address without the neural network: open the maps for that.", "신경망 없이는 주소를 알 수 없어요. 지도를 열어 보세요.") else "")
            }
            EyesFreeCommand.ReadAll -> read(restart = true)
            is EyesFreeCommand.ReadMore -> read(restart = false)
            is EyesFreeCommand.Scroll -> scroll(command.down)
            is EyesFreeCommand.Press -> press(command.label)
            is EyesFreeCommand.OpenNth -> openNth(command.number)
            EyesFreeCommand.Back -> key("back", tr("Back", "뒤로"))
            EyesFreeCommand.Home -> key("home", tr("Home screen", "홈 화면"))
            EyesFreeCommand.Photo -> look { _, r -> done(photoText(r)) }
        }
    }

    private fun needs(command: EyesFreeCommand): List<String> = when (command) {
        is EyesFreeCommand.Scroll -> listOf("get_screen", "scroll")
        is EyesFreeCommand.Press, is EyesFreeCommand.OpenNth -> listOf("get_screen", "tap")
        EyesFreeCommand.Back, EyesFreeCommand.Home -> listOf("get_screen", "press_key")
        else -> listOf("get_screen")
    }

    private fun has(tool: String): Boolean = tool !in executor.unavailable && executor.specs.any { it.name == tool }

    // ---- the executor --------------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.tool(name: String, args: JsonObject, shown: String?, screen: CompressedScreen? = null): ToolResult {
        if (name in ToolExecutor.DEVICE_TOOLS) emit(AgentEvent.DeviceUse)
        shown?.let { emit(AgentEvent.Acting("⚡ $it")) }
        val result = executor.execute(InputItem.FunctionCall("eyes${seq++}", name, args.toString()), screen)
        result.card?.let { emit(AgentEvent.Card(it)) }
        result.screen?.let { evidence.screen = it }
        return result
    }

    /** The screen now and its reading; the end of the run when it could not be read at all. */
    private suspend fun FlowCollector<AgentEvent>.observe(): Pair<CompressedScreen, ScreenDescriber.Reading>? {
        val r = tool("get_screen", JsonObject(emptyMap()), null)
        lastLook = r.output
        val screen = r.screen ?: return null
        return screen to reading(screen)
    }

    private suspend fun reading(screen: CompressedScreen): ScreenDescriber.Reading {
        val pkg = screen.packageName
        val label = pkg?.let { p ->
            try {
                executor.labelOf(p)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceUnavailableException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        val bank = pkg != null && BankAppPolicy.isBlocked(pkg, label)
        return ScreenDescriber.read(screen, label, bank)
    }

    private suspend fun FlowCollector<AgentEvent>.look(then: suspend (CompressedScreen, ScreenDescriber.Reading) -> AgentEvent.Finished): AgentEvent.Finished {
        val (screen, r) = observe() ?: return failed(unreadable())
        return then(screen, r)
    }

    private fun remember(screen: CompressedScreen, r: ScreenDescriber.Reading) {
        EyesFreeMemory.said(screen.packageName, r.list)
    }

    private fun unreadable(): String =
        if (lastLook.contains("LOCKED")) {
            tr("The phone is locked: unlock it for this.", "휴대폰이 잠겨 있어요: 이 일은 잠금을 풀고 해 주세요.")
        } else {
            tr("I could not read the screen. Try again in a moment.", "화면을 읽지 못했어요. 잠시 후 다시 해 보세요.")
        }

    private fun done(text: String) = AgentEvent.Finished(text, false, TaskStatus.COMPLETED)

    private fun failed(why: String) = AgentEvent.Finished("", false, TaskStatus.FAILED, why)

    // ---- «прочитай всё», «читай дальше» -------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.read(restart: Boolean): AgentEvent.Finished = look { screen, r ->
        if (r.closed != null && r.closed != ScreenDescriber.Closed.MEDIA || r.all.isEmpty()) return@look done(ScreenDescriber.describe(r))
        val p = EyesFreeMemory.portion(screen.packageName, r.all, PORTION, restart)
        val parts = ArrayList<String>()
        if (p.screenChanged) parts += tr("The screen changed, reading from the top.", "화면이 바뀌어서 처음부터 읽어요.")
        if (p.firstNumber == 1) parts += ScreenDescriber.whereText(r)
        p.entries.forEachIndexed { k, e -> parts += "${p.firstNumber + k}. ${e.spoken}." }
        parts += when {
            p.more -> tr("Say «further» for more.", "더 들으려면 «다음»이라고 말하세요.")
            r.continues -> tr("That is all in view. There is more below: say «scroll down».", "보이는 건 여기까지예요. 아래에 더 있어요: «아래로 넘겨»라고 말하세요.")
            else -> tr("That is all.", "여기까지예요.")
        }
        done(parts.joinToString(" "))
    }

    // ---- «листай вниз / вверх» ----------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.scroll(down: Boolean): AgentEvent.Finished {
        val (before, was) = observe() ?: return failed(unreadable())
        if (was.closed != null && was.closed != ScreenDescriber.Closed.MEDIA && was.closed != ScreenDescriber.Closed.EMPTY) {
            return failed(ScreenDescriber.whereText(was))
        }
        val direction = if (down) "down" else "up"
        val container = before.elements.entries
            .filter { it.value.scrollable && !it.value.horizontal }
            .maxByOrNull { (it.value.bounds.right - it.value.bounds.left).toLong() * (it.value.bounds.bottom - it.value.bounds.top) }
            ?.key
        val args = buildJsonObject {
            put("direction", direction)
            container?.let { put("index", it) }
        }
        val r = tool("scroll", args, if (down) tr("Scroll down", "아래로 넘기기") else tr("Scroll up", "위로 넘기기"), before)
        ending(r, tr("Scrolling", "넘기기"))?.let { return it }
        evidence.action(if (down) tr("Scroll down", "아래로 넘기기") else tr("Scroll up", "위로 넘기기"), true)
        val after = r.screen ?: return failed(unreadable())
        val now = reading(after)
        val numbered = now.list.ifEmpty { now.all }
        EyesFreeMemory.said(after.packageName, numbered)
        val seen = was.all.map { it.match }.toSet()
        val fresh = numbered.withIndex().filter { it.value.match !in seen }.take(NEW_SAID)
        if (fresh.isEmpty()) {
            return done(if (down) tr("Nothing new below: this looks like the end.", "아래에 새것이 없어요: 끝인 것 같아요.") else tr("Nothing new above: this looks like the top.", "위에 새것이 없어요: 맨 위인 것 같아요."))
        }
        val list = fresh.joinToString("; ") { "${it.index + 1}. ${it.value.spoken}" }
        return done(tr("New on screen: $list.", "새로 보이는 것: $list."))
    }

    // ---- «нажми …», «открой третий» -----------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.press(label: String): AgentEvent.Finished {
        val (screen, r) = observe() ?: return failed(unreadable())
        if (r.closed != null && r.closed != ScreenDescriber.Closed.MEDIA) return failed(ScreenDescriber.whereText(r))
        val index = ElementFinder.find(screen, label)
        if (index == null) {
            val options = (r.buttons + r.list).map { it.spoken }.distinct().take(OPTIONS_SAID)
            val there = if (options.isEmpty()) "" else " " + tr("There is: ${options.joinToString(", ")}.", "있는 것: ${options.joinToString(", ")}.")
            return failed(tr("I did not find «$label».", "«$label»을(를) 찾지 못했어요.") + there)
        }
        return tap(screen, index, screen.fullLabels[index].orEmpty().ifBlank { label })
    }

    private suspend fun FlowCollector<AgentEvent>.openNth(said: Int): AgentEvent.Finished {
        val number = if (said == EyesFreeParser.LAST_ITEM) EyesFreeMemory.count().coerceAtLeast(1) else said
        val item = EyesFreeMemory.item(number)
        if (item == null) {
            return failed(
                if (EyesFreeMemory.hasList()) {
                    tr("The last list has no item $number.", "마지막 목록에 ${number}번이 없어요.")
                } else {
                    tr("First say «what is on the screen» or «read all»: then I number the items.", "먼저 «화면에 뭐가 있어» 또는 «전부 읽어»라고 말하세요: 그러면 번호를 붙일게요.")
                },
            )
        }
        val (entry, _) = item
        val (screen, r) = observe() ?: return failed(unreadable())
        if (r.closed != null && r.closed != ScreenDescriber.Closed.MEDIA) return failed(ScreenDescriber.whereText(r))
        val index = ElementFinder.exact(screen, entry.match)
            ?: return failed(tr("Item $number («${entry.spoken}») is no longer on the screen. Say «what is on the screen».", "${number}번(«${entry.spoken}»)이 더 이상 화면에 없어요. «화면에 뭐가 있어»라고 말하세요."))
        return tap(screen, index, entry.spoken)
    }

    /** Taps element [index] of [screen] through the executor; the end says what happened and where the user is now. */
    private suspend fun FlowCollector<AgentEvent>.tap(screen: CompressedScreen, index: Int, label: String): AgentEvent.Finished {
        val name = ScreenDescriber.short(label)
        val r = tool("tap", buildJsonObject { put("index", index) }, tr("Tap «$name»", "«$name» 누르기"), screen)
        ending(r, tr("Tapping «$name»", "«$name» 누르기"))?.let { return it }
        evidence.action(tr("Tap «$name»", "«$name» 누르기"), true)
        val after = r.screen ?: return done(tr("Tapped «$name».", "«$name»을(를) 눌렀어요."))
        return done(tr("Tapped «$name».", "«$name»을(를) 눌렀어요.") + " " + afterAction(after))
    }

    // ---- «назад», «домой» ----------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.key(key: String, shown: String): AgentEvent.Finished {
        val r = tool("press_key", buildJsonObject { put("key", key) }, shown)
        ending(r, shown)?.let { return it }
        evidence.action(shown, true)
        val after = r.screen ?: return done(tr("Done.", "했어요."))
        return done(afterAction(after))
    }

    /** After an action: «Сейчас на экране: …», or with «Без экрана» on a brief look at the new screen. */
    private suspend fun afterAction(after: CompressedScreen): String {
        val now = reading(after)
        if (options.mode) {
            EyesFreeMemory.said(after.packageName, now.list)
            return ScreenDescriber.brief(now)
        }
        return if (now.closed != null && now.closed != ScreenDescriber.Closed.MEDIA && now.closed != ScreenDescriber.Closed.EMPTY) {
            ScreenDescriber.whereText(now)
        } else {
            ScreenDescriber.nowLine(now)
        }
    }

    /** The common endings of a touch: declined, refused (locked, a banking app, a protected screen), an error. */
    private suspend fun ending(r: ToolResult, what: String): AgentEvent.Finished? {
        val out = r.output.trim()
        return when {
            out.startsWith("CANCELLED") -> failed(tr("$what: you did not confirm it, nothing was done.", "$what: 확인하지 않아서 아무것도 하지 않았어요."))
            out.startsWith("ERROR: LOCKED") || out.startsWith("LOCKED") -> failed(tr("The phone is locked: unlock it for this.", "휴대폰이 잠겨 있어요: 이 일은 잠금을 풀고 해 주세요."))
            out.startsWith("ERROR") || out.startsWith("STOPPED") || out.startsWith("REFUSED") -> {
                val closed = r.screen?.takeIf { it.captureBlocked }?.let { ScreenDescriber.whereText(reading(it)) }
                failed(listOfNotNull(tr("$what did not work.", "$what 하지 못했어요."), closed).joinToString(" "))
            }
            else -> null
        }
    }

    // ---- «что на фото» without a model that sees ---------------------------------------------------------------

    private fun photoText(r: ScreenDescriber.Reading): String {
        val caption = r.pictureText?.let { tr("The picture's caption: «${ScreenDescriber.short(it, 120)}».", "사진 설명: «${ScreenDescriber.short(it, 120)}».") }
            ?: tr("The picture has no caption.", "사진에 설명이 없어요.")
        return "$caption " + tr(
            "Without the neural network I cannot describe a photo in detail; My computer or the cloud can, if you allow it in Settings.",
            "신경망 없이는 사진을 자세히 설명할 수 없어요. 설정에서 허락하면 내 컴퓨터나 클라우드가 할 수 있어요.",
        )
    }

    companion object {
        private val PLACE = Regex("нахожусь|улиц|адрес")

        /** Entries per portion of «прочитай всё». */
        const val PORTION = 5

        /** New entries said after a scroll. */
        private const val NEW_SAID = 3

        /** What is offered when «нажми X» finds nothing. */
        private const val OPTIONS_SAID = 5

    }
}
