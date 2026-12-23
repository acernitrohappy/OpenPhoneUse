package com.phoneuse.diagnostics

import com.phoneuse.agent.AgentPrompt
import com.phoneuse.agent.ControlsModule
import com.phoneuse.agent.FileModule
import com.phoneuse.agent.MemoryModule
import com.phoneuse.agent.MessagingModule
import com.phoneuse.agent.PeopleModule
import com.phoneuse.agent.Personalization
import com.phoneuse.agent.PhoneToolSpecs
import com.phoneuse.agent.PlanModule
import com.phoneuse.agent.ReplyModule
import com.phoneuse.agent.RoutineModule
import com.phoneuse.agent.ScreenToolSpecs
import com.phoneuse.agent.UserGate
import com.phoneuse.agent.UserModule
import com.phoneuse.digest.DigestModule
import com.phoneuse.digest.DigestSource
import com.phoneuse.digest.JournalMessage
import com.phoneuse.model.ToolSpec
import com.phoneuse.risk.RiskCategory

/**
 * The fixed inputs of the check (GOLOS K23): the same on every phone, so reports compare. Nothing here comes from
 * the user's data.
 */
object DiagnosticInputs {
    /** One test command and the tools that count as the right choice (the first is the one meant). */
    data class ToolCase(val id: String, val command: String, val expected: List<String>)

    val TOOL_CASES = listOf(
        ToolCase("alarm", "Поставь будильник на семь", listOf("set_alarm")),
        ToolCase("call", "Позвони Анне", listOf("call", "find_contact")),
        ToolCase("today", "Что сегодня было?", listOf("daily_digest")),
        ToolCase("telegram", "Открой Telegram", listOf("open_app", "list_apps")),
        // The local model has no hosted web search: the browser (open_uri) is right, and for weather without a place
        // the instructions say get_location first.
        ToolCase("web", "Найди в интернете погоду", listOf("open_uri", "get_location", "open_app")),
    )

    /** The sizes of the reading test, in tokens. */
    val PROMPT_SIZES = listOf(1_000, 4_000)

    /** The instructions of the reading test (short: the text itself is what is measured). */
    const val PROMPT_SYSTEM = "Ты помощник на телефоне. Отвечай по-русски, коротко."

    /** Asked after the text: a short answer, so decoding is measured on some tens of tokens. */
    const val PROMPT_QUESTION = "\n\nПерескажи этот текст тремя короткими предложениями."

    /** The phrase of the built-in recording (res/raw/diag_ru_phrase.wav) and of "Say: …". */
    const val SPOKEN_PHRASE = "Голос, поставь будильник на семь утра"

    /** What the owner is asked to say into the microphone (GOLOS K92: the new name; the recording above keeps its words). */
    const val ASKED_PHRASE = "Люцирион, поставь будильник на семь утра"

    /** What the local voice reads aloud. */
    const val VOICE_PHRASE = "Проверка голоса. Будильник поставлен на семь утра."

    /**
     * A Russian text of about [tokens] tokens (by the local provider's estimate of 3 characters a token; the engine
     * reports the real count). Original text written for this check, numbered so no two parts are the same.
     */
    fun promptText(tokens: Int): String {
        val chars = tokens * 3
        val out = StringBuilder()
        var part = 1
        while (out.length < chars) {
            val p = PARAGRAPHS[(part - 1) % PARAGRAPHS.size]
            out.append("Часть ").append(part).append(". ").append(p).append("\n\n")
            part++
        }
        return out.toString().take(chars).trimEnd()
    }

    private val PARAGRAPHS = listOf(
        "В небольшом городе у реки каждое утро открывается рынок. Продавцы раскладывают яблоки, мёд и свежий хлеб, " +
            "а покупатели неторопливо обходят ряды и здороваются со знакомыми. К полудню становится шумно: привозят " +
            "рыбу, на углу играет музыкант, дети выпрашивают у родителей леденцы. Вечером площадь пустеет, и только " +
            "дворник собирает листья у старого фонтана.",
        "Чтобы вырастить хороший урожай, садовник начинает работу задолго до весны. Он проверяет семена, готовит " +
            "ящики для рассады и составляет план грядок. Когда земля прогревается, он рыхлит её, вносит удобрения и " +
            "сажает растения на расстоянии, которое позволит им расти свободно. Летом главное — полив и защита от " +
            "сорняков, осенью — сбор плодов и подготовка участка к зиме.",
        "Поезд вышел со станции ровно по расписанию. За окном потянулись поля, редкие деревни и перелески. " +
            "Пассажиры устроились поудобнее: кто-то читал книгу, кто-то смотрел в окно, а проводница разносила чай в " +
            "стеклянных стаканах с подстаканниками. Через три часа показалась широкая река, а за ней — огни большого " +
            "города, где путешествие заканчивалось.",
        "Хорошая привычка появляется не за один день. Сначала нужно выбрать одно небольшое действие и выполнять его " +
            "в одно и то же время, например, утром после завтрака. Важно отмечать каждый успешный день и не ругать " +
            "себя за пропуски. Через несколько недель действие становится обычным, и тогда можно добавить следующее.",
        "Мастерская по ремонту часов находилась в подвале старого дома. Мастер работал при яркой настольной лампе, " +
            "раскладывая крошечные шестерёнки на бархатной ткани. Он никогда не спешил: сначала слушал, как идут часы, " +
            "потом аккуратно разбирал механизм, чистил детали и смазывал оси. Клиенты возвращались к нему годами.",
    )

    /** The agent's instructions as a local run gets them (no personal settings, no memory, no hosted web search). */
    fun agentInstructions(): String = AgentPrompt.build(Personalization(), memoryOn = false, autoRemember = false, webSearch = false)

    /**
     * The tools a full run offers the model, in the agent's order (ToolRegistry), taken from the modules' own
     * declarations. Connector tools differ per user and are left out. Only declared: nothing here can run a tool.
     */
    fun agentTools(): List<ToolSpec> {
        val specs = ScreenToolSpecs.all +
            FileModule.SPECS +
            UserModule(NeverAsked).specs +
            MemoryModule.SPECS +
            PhoneToolSpecs.all +
            RoutineModule.SPECS +
            ReplyModule().specs +
            MessagingModule.SPECS +
            PlanModule().specs +
            ControlsModule.SPECS +
            PeopleModule.SPECS +
            DigestModule(NoJournal, isLocal = { true }).specs
        return specs.distinctBy { it.name }
    }

    /** Never called: the modules above are made only to read their declarations. */
    private object NeverAsked : UserGate {
        override suspend fun confirm(category: RiskCategory, summary: String): Boolean = false
        override suspend fun ask(question: String, options: List<String>): String = ""
        override suspend fun handToUser(reason: String) {}
    }

    private object NoJournal : DigestSource {
        override fun accessEnabled(): Boolean = false
        override suspend fun messages(from: Long, to: Long): List<JournalMessage> = emptyList()
        override suspend fun ownerTimes(): Map<String, List<Long>> = emptyMap()
    }
}
