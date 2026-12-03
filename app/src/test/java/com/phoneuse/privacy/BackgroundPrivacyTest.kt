package com.phoneuse.privacy

import com.phoneuse.app.AuthMode
import com.phoneuse.app.LocalModelSource
import com.phoneuse.app.ModelBackend
import com.phoneuse.assist.AssistSuggester
import com.phoneuse.assist.AssistSuggestions
import com.phoneuse.auth.ApiKeyAuth
import com.phoneuse.model.ChatCompletionsClient
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.model.Usage
import com.phoneuse.phone.StoredNotification
import com.phoneuse.routine.Routine
import com.phoneuse.routine.RoutineAction
import com.phoneuse.routine.RoutineEvent
import com.phoneuse.routine.RoutineRun
import com.phoneuse.routine.Trigger
import com.phoneuse.understand.JdbcSqlPort
import com.phoneuse.understand.RunResult
import com.phoneuse.understand.UnderstandDeps
import com.phoneuse.understand.UnderstandRun
import com.phoneuse.understand.UnderstandingStore
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/**
 * K08-2: every background task of the data-flow map makes no model call on a cloud provider, even with the cloud
 * allowed: notification analysis, the widget brief, side-button suggestions, the briefing's weather, and routines
 * started by a notification or a calendar event. The on-phone model still gets them.
 */
class BackgroundPrivacyTest {
    private val http = OkHttpClient()

    /** The on-phone model; [model] counts the calls that reach it. */
    private class CountingModel : ModelClient {
        var calls = 0
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            calls++
            return ModelTurn("""{"items":[]}""", emptyList(), Usage(1, 1))
        }
    }

    private val onPhone = CountingModel()
    private val local = ModelBackend.Local(
        object : LocalModelSource {
            override fun installed() = true
            override fun client(screenshots: Boolean): ModelClient = onPhone
        },
        screenshots = false,
        // GOLOS K31: the agent prompt's style is not under test here; FULL hands out the model's own client unwrapped.
        promptStyle = com.phoneuse.model.PromptStyle.FULL,
    )

    /** One backend of each cloud kind: OpenAI (key and plan share the class), Claude, the chat-completions ones. */
    private val clouds: List<ModelBackend> = listOf(
        ModelBackend.OpenAi(AuthMode.API_KEY, ApiKeyAuth("sk-test"), lightModel = "gpt-light"),
        ModelBackend.OpenAi(AuthMode.CHATGPT, ApiKeyAuth("sk-test"), lightModel = "gpt-light"),
        ModelBackend.Claude("sk-ant-test", lightModel = "claude-light"),
        ModelBackend.Chat(AuthMode.GEMINI, ChatCompletionsClient.Endpoint("https://example.invalid/v1/", "key"), "key"),
        ModelBackend.Chat(AuthMode.GROK, ChatCompletionsClient.Endpoint("https://example.invalid/v1/", "key"), "key"),
        ModelBackend.Chat(AuthMode.COMPATIBLE, ChatCompletionsClient.Endpoint("http://localhost:11434/v1/", "key"), ""),
    )

    @Test fun theBackgroundRuleKeepsOnlyTheOnPhoneModel() {
        for (b in clouds) assertNull("${b.mode}", PrivacyPolicy.background(b))
        assertSame(local, PrivacyPolicy.background(local))
        assertNull(PrivacyPolicy.background(null))
    }

    @Test fun notificationAnalysisSendsNothingToACloudModel() = runBlocking {
        for (b in clouds) {
            val deps = Deps { BackgroundModels.understand(b, "chosen", http) }
            assertEquals("${b.mode}", RunResult.NoBackend, UnderstandRun(deps).once())
            assertEquals(0, deps.notificationsRead)
        }
        // The on-phone model gets the batch.
        val deps = Deps { BackgroundModels.understand(local, "chosen", http) }
        deps.post("k1", "Иван", "Где документы?")
        UnderstandRun(deps).once()
        assertEquals(1, onPhone.calls)
    }

    @Test fun theWidgetBriefTheWeatherAndTheSuggestionsGetNoCloudModel() = runBlocking {
        val options = ModelOptions("m", false, "low", webSearch = true)
        for (b in clouds) {
            assertNull("brief ${b.mode}", BackgroundModels.brief(b, "chosen", http))
            assertNull("weather ${b.mode}", BackgroundModels.weather(b, options, http))
            assertNull("suggestions ${b.mode}", BackgroundModels.suggestions(b, "chosen", http))
            // The side-button sheet: no model, no suggestions, the screen text never leaves.
            var screenRead = false
            val got = AssistSuggester.suggest {
                BackgroundModels.suggestions(b, "chosen", http)?.let { m -> screenRead = true; m to "screen" }
            }
            assertEquals(AssistSuggestions.NONE, got)
            assertTrue(!screenRead)
        }
        assertSame(onPhone, BackgroundModels.brief(local, "chosen", http))
        assertSame(onPhone, BackgroundModels.weather(local, options, http))
        assertSame(onPhone, BackgroundModels.suggestions(local, "chosen", http))
        assertEquals(0, onPhone.calls)
    }

    @Test fun routinesStartedByANotificationOrAnEventNeverRunOnACloudModel() {
        val routine = Routine(id = 7, title = "Ответ", trigger = Trigger.Notification(keyword = "счёт"), action = RoutineAction.Ask("Ответь"))
        val byNotification = RoutineRun.of(routine, RoutineEvent.NotificationPosted("com.whatsapp", "Иван", "Пришли счёт", 0))
        val byEvent = RoutineRun.of(routine, RoutineEvent.EventSoon(7, "Встреча", "Офис", 0))
        val byTime = RoutineRun.of(routine, RoutineEvent.TimeDue(7))
        for (mode in AuthMode.entries.filter { it != AuthMode.LOCAL }) {
            // Even with the cloud allowed.
            assertEquals("$mode", PrivacyPolicy.ROUTINE_LOCAL_ONLY, PrivacyPolicy.refusal(mode, true, byNotification.thirdParty))
            assertEquals("$mode", PrivacyPolicy.ROUTINE_LOCAL_ONLY, PrivacyPolicy.refusal(mode, true, byEvent.thirdParty))
            // A routine of the user's own words runs like a typed task.
            assertNull("$mode", PrivacyPolicy.refusal(mode, true, byTime.thirdParty))
            assertEquals("$mode", PrivacyPolicy.CLOUD_OFF, PrivacyPolicy.refusal(mode, false, byTime.thirdParty))
        }
        assertNull(PrivacyPolicy.refusal(AuthMode.LOCAL, false, byNotification.thirdParty))
    }

    @Test fun everyBackgroundModelCallGoesThroughThePolicy() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val sources = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.associateBy { it.relativeTo(dir).invariantSeparatorsPath }
        val text = sources.mapValues { it.value.readText() }
        // The one source of background backends applies the rule.
        val runner = text.getValue("com/phoneuse/app/AgentRunner.kt")
        assertTrue(runner.contains("fun automaticBackend(): ModelBackend? = PrivacyPolicy.background("))
        // Exactly the tasks of the map ask for one, and each builds its client through BackgroundModels.
        val background = mapOf(
            "com/phoneuse/understand/UnderstandWorker.kt" to "BackgroundModels.understand(",
            "com/phoneuse/widget/BriefWork.kt" to "BackgroundModels.brief(",
            "com/phoneuse/assist/PhoneUseSession.kt" to "BackgroundModels.suggestions(",
            "com/phoneuse/proactive/ProactiveSystem.kt" to "BackgroundModels.weather(",
        )
        assertEquals(background.keys, text.filterValues { "automaticBackend()" in it }.keys - "com/phoneuse/app/AgentRunner.kt")
        for ((file, call) in background) {
            assertTrue("$file builds its model through $call", call in text.getValue(file))
            assertTrue("$file builds no client of its own", "backend.client(" !in text.getValue(file))
        }
        // Nobody else picks a backend: tasks go through AgentRunner (and PrivacyPolicy.refusal there). The digest
        // screen only asks whether a model is set up, for its notice; it calls none.
        val pickers = text.filterValues { "resolveBackend()" in it || "chosenBackend(" in it }.keys
        assertEquals(
            setOf("com/phoneuse/app/AgentRunner.kt", "com/phoneuse/app/ModelBackend.kt", "com/phoneuse/ui/digest/DigestScreen.kt"),
            pickers,
        )
        assertTrue("backend.client(" !in text.getValue("com/phoneuse/ui/digest/DigestScreen.kt"))
    }

    /** UnderstandRun's app side with [client] standing in for UnderstandWorker's. */
    private class Deps(private val client: () -> Pair<ModelClient, String>?) : UnderstandDeps {
        private val sql = JdbcSqlPort.fresh()
        private var clock = 1_794_877_200_000L
        override val store = UnderstandingStore(sql) { clock }
        var notificationsRead = 0
        private val rows = mutableListOf<StoredNotification>()

        fun post(key: String, title: String, text: String) {
            rows += StoredNotification(key, "com.whatsapp", "WhatsApp", title, text, clock)
            sql.exec(com.phoneuse.phone.NotificationSql.UPSERT, listOf(key, "com.whatsapp", "WhatsApp", title, text, clock, 0))
            store.noteArrival(key, clock, changed = false)
            clock += 60_000
        }

        override suspend fun enabled() = true
        override suspend fun client() = client.invoke()
        override suspend fun notifications(keys: List<String>): List<StoredNotification> {
            notificationsRead++
            return rows.filter { it.key in keys }
        }
        override suspend fun recordUsage(inputTokens: Int, outputTokens: Int) = Unit
        override fun appLanguage() = "ru"
        override fun zone(): ZoneId = ZoneId.of("Europe/Sofia")
        override fun now() = clock
        override suspend fun pokeProactive() = Unit
    }
}
