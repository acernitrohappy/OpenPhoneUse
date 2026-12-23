package com.phoneuse.app

import com.phoneuse.agent.UserGate
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.risk.RiskCategory
import com.phoneuse.routine.RoutineTemplates
import com.phoneuse.routine.TriggerKind
import com.phoneuse.service.AccessState
import com.phoneuse.service.AccessTracker
import com.phoneuse.service.ServiceText
import com.phoneuse.service.ServiceWatch
import com.phoneuse.ui.home.FirstRun
import com.phoneuse.ui.home.HomeText
import com.phoneuse.ui.home.NoVoiceYet
import com.phoneuse.ui.home.NoticeText
import com.phoneuse.ui.home.SetupFacts
import com.phoneuse.ui.home.SetupSpeech
import com.phoneuse.ui.home.SetupStep
import com.phoneuse.ui.home.Sight
import com.phoneuse.voice.OfflineSystemVoice
import com.phoneuse.voice.SystemVoice
import com.phoneuse.voice.TextToSpeechEngine
import com.phoneuse.voice.VoiceEngines
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

/** GOLOS K92 «Незрячий справляется сам, без зрячего и без нейросети»: the decisions behind each finding (UX-01 … UX-13). */
class K92BlindTest {
    @get:Rule val tmp = TemporaryFolder()
    private val before = Lang.current

    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private fun source(path: String): String {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return File(src, "com/phoneuse/$path").readText()
    }

    private val ru = Locale.forLanguageTag("ru-RU")

    // UX-01: the app speaks from the first start, and nothing leaves the phone

    private fun voice(name: String, tag: String, network: Boolean, missing: Boolean = false, quality: Int = 300) =
        SystemVoice(name, Locale.forLanguageTag(tag), network, missing, quality)

    @Test fun ux01OnlyAVoiceThatWorksOnTheDeviceIsPicked() {
        val network = voice("ru-net", "ru-RU", network = true, quality = 500)
        val missing = voice("ru-missing", "ru-RU", network = false, missing = true, quality = 500)
        val local = voice("ru-local", "ru-RU", network = false)
        assertEquals(local, OfflineSystemVoice.pick(listOf(network, missing, local), ru))
        // The better one of two; another language never.
        val better = voice("ru-local-2", "ru-RU", network = false, quality = 400)
        assertEquals(better, OfflineSystemVoice.pick(listOf(local, better), ru))
        assertEquals(local, OfflineSystemVoice.pick(listOf(voice("en", "en-US", network = false, quality = 500), local), Locale.forLanguageTag("ru")))
        // Only network voices: silence, never the network.
        assertNull(OfflineSystemVoice.pick(listOf(network, missing), ru))
        assertNull(OfflineSystemVoice.pick(emptyList(), ru))
    }

    private class Said(private val can: Boolean = true) : TextToSpeechEngine {
        val lines = mutableListOf<String>()
        override suspend fun canSpeak(locale: Locale) = can
        override fun speak(text: String, locale: Locale) {
            lines += text
        }

        override suspend fun speakAndWait(text: String, locale: Locale): Boolean {
            lines += text
            return can
        }

        override fun stop() = Unit
    }

    @Test fun ux01WithoutADownloadedVoiceTheOfflineOneSpeaksAndTheOrdinarySystemOneIsNeverMade() = runBlocking<Unit> {
        var ordinary = 0
        val offline = Said()
        val voices = ReadAloudVoices(system = { ordinary++; Said() }, offline = { offline }, local = { _, _, _ -> Said() })
        val engines = VoiceEngines(tmp.root) { true }
        assertTrue(voices.canSpeak(engines, ru))
        voices.speak(engines, "Здравствуйте", ru)
        assertEquals(listOf("Здравствуйте"), offline.lines)
        assertEquals(0, ordinary)
    }

    @Test fun ux01TheSystemEngineIsHeldToOfflineVoicesInItsCode() {
        val s = source("voice/SystemTextToSpeech.kt")
        assertTrue(s.contains("if (!useOfflineVoice(engine, locale)) return null"))
        assertTrue(s.contains("engine.voice?.isNetworkConnectionRequired == false"))
        // Android 11+: an engine not named in <queries> cannot be bound, and the app would stay mute.
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.isFile }.readText()
        assertTrue(manifest.substringAfter("<queries>").substringBefore("</queries>").contains("android.intent.action.TTS_SERVICE"))
        assertTrue(source("app/ReadAloud.kt").contains("offline = { SystemTextToSpeech(app, _speaking, offlineOnly = true) }"))
    }

    @Test fun ux01TheFirstScreenGreetsAndAsksWhetherItIsSeen() {
        assertEquals(SetupStep.SIGHT, FirstRun.steps.first())
        val hello = SetupSpeech.greeting(canAnswerByVoice = false)
        assertTrue(hello, hello.contains("Вы видите экран?") && hello.contains("нижнюю половину"))
        assertFalse(hello.contains("голосом после"))
        assertTrue(SetupSpeech.greeting(canAnswerByVoice = true).contains("ответьте голосом"))
        assertEquals("Плохо вижу или не вижу", SetupSpeech.LOW)
        for (said in listOf("не вижу", "Плохо вижу", "нет", "я незрячий", "слабо вижу", "Нет, не вижу.")) assertEquals(said, Sight.LOW, SetupSpeech.answer(said))
        for (said in listOf("вижу", "Да", "да, вижу хорошо")) assertEquals(said, Sight.SEES, SetupSpeech.answer(said))
        for (said in listOf("", "погода")) assertNull(said, SetupSpeech.answer(said))
        val wizard = source("ui/home/FirstRunScreen.kt")
        assertTrue(wizard.contains("if (answer == Sight.LOW) scope.launch { AppGraph.settings.setEyesFree(true) }"))
        // «Без экрана» turns reading aloud on with it.
        assertTrue(source("app/SettingsStore.kt").contains("if (v) it[READ_ALOUD] = true"))
        assertTrue(wizard.contains("if (ScreenReader.on(context)) return@LaunchedEffect"))
    }

    @Test fun ux01EveryStepIsSaidWithItsButtonAndStatus() {
        val f = SetupFacts(read = true)
        for (step in FirstRun.steps - SetupStep.SIGHT) {
            val text = SetupSpeech.step(step, f)
            assertTrue(text, text.startsWith(FirstRun.counter(step)))
            assertTrue(text, text.contains(if (step == SetupStep.MODEL) "«Готово» внизу справа" else "«Дальше» внизу справа"))
        }
        assertTrue(SetupSpeech.step(SetupStep.ACCESSIBILITY, f).contains("Не готово: служба выключена."))
        assertEquals("Готово: служба включена", SetupSpeech.status(SetupStep.ACCESSIBILITY, f.copy(accessibility = true)))
        // What is done already is not asked for again.
        assertFalse(SetupSpeech.step(SetupStep.MICROPHONE, f.copy(microphone = true)).contains("Нажмите"))
    }

    @Test fun ux01EyesFreeWithoutAVoiceWarnsAndOffersOne() {
        assertNull(NoVoiceYet.warning(localVoice = true, phoneVoice = false))
        assertTrue(NoVoiceYet.warning(localVoice = false, phoneVoice = true)!!.contains("голос самого телефона"))
        assertTrue(NoVoiceYet.warning(localVoice = false, phoneVoice = false)!!.contains("ответов не будет слышно"))
        assertTrue(source("ui/settings/SettingsScreen.kt").contains("if (v) noVoice = noVoiceWarning(context)"))
    }

    // UX-02, UX-03: the service

    @Test fun ux02ALossIsToldAndARestartIsNot() {
        val t = AccessTracker()
        assertEquals(AccessState.ON, t.state(enabled = true, connected = true, now = 0))
        // A restart: on in the settings, connected again within the wait.
        assertEquals(AccessState.STARTING, t.state(enabled = true, connected = false, now = 1_000))
        assertFalse(ServiceWatch.tell(wasOn = true, after = t.state(enabled = true, connected = true, now = 3_000)))
        // Turned off (ColorOS does it itself): told, once for each loss.
        val off = t.state(enabled = false, connected = false, now = 20_000)
        assertEquals(AccessState.OFF, off)
        assertTrue(ServiceWatch.tell(wasOn = true, after = off))
        assertFalse(ServiceWatch.tell(wasOn = false, after = off))
        assertFalse(ServiceWatch.tell(wasOn = true, after = AccessState.STARTING))
        assertTrue(ServiceWatch.CHECK_MS >= AccessTracker.GRACE_MS)
    }

    @Test fun ux02TheLossIsWatchedAndTheHomeScreenShowsItWhateverTheSetup() {
        val service = source("service/PhoneUseAccessibilityService.kt")
        assertTrue(service.contains("ServiceWatch.connected(this)"))
        assertEquals(2, Regex("ServiceWatch\\.disconnected\\(this\\)").findAll(service).count())
        assertTrue(source("PhoneUseApp.kt").contains("ServiceWatch.processStarted(this)"))
        val home = source("ui/home/GolosHome.kt")
        assertTrue(home.contains("            val access = rememberAccessState()\n") && home.contains("            ServiceBanner(access)\n"))
        assertTrue(source("service/ServiceWatch.kt").contains("Settings.ACTION_ACCESSIBILITY_SETTINGS"))
    }

    @Test fun ux03OnButSilentIsAStateOfItsOwn() {
        val t = AccessTracker()
        assertEquals(AccessState.STARTING, t.state(enabled = true, connected = false, now = 5_000))
        assertEquals(AccessState.STARTING, t.state(enabled = true, connected = false, now = 14_999))
        assertEquals(AccessState.NOT_ANSWERING, t.state(enabled = true, connected = false, now = 15_000))
        assertTrue(ServiceText.problem(AccessState.NOT_ANSWERING)!!.contains("включена, но не отвечает"))
        assertNull(ServiceText.problem(AccessState.STARTING))
        assertEquals("служба включена, но не отвечает: выключите и включите снова", FirstRun.serviceLine(SetupFacts(accessibilityStuck = true)))
        // Off and on again starts the wait anew.
        t.state(enabled = false, connected = false, now = 16_000)
        assertEquals(AccessState.STARTING, t.state(enabled = true, connected = false, now = 17_000))
    }

    // UX-04, UX-05: without the computer, without a neural network

    private fun away(phoneModel: Boolean) = BrainReadiness.Facts(
        AuthMode.COMPATIBLE, configured = false, pcChosen = true, pcReachable = false, cloudAllowed = true, phoneModel = phoneModel,
    )

    @Test fun ux04AComputerThatIsOffIsNoProblemWhileThePhoneHasItsModel() {
        assertNull(BrainReadiness.problem(away(phoneModel = true)))
        assertEquals(BrainProblem.ComputerNotSetUp, BrainReadiness.problem(away(phoneModel = false)))
        assertTrue(PcBrain.UNREACHABLE, PcBrain.UNREACHABLE.startsWith("Компьютер недоступен") && PcBrain.UNREACHABLE.contains("делаю на телефоне"))
        assertTrue(source("app/AgentRunner.kt").contains("if (away && chosen != null) AppVoice.say(context, PcBrain.UNREACHABLE)"))
    }

    @Test fun ux05WithoutANeuralNetworkSimpleCommandsArePromised() {
        assertEquals("Простые команды уже работают. Для сложных можно добавить нейросеть.", BrainProblem.PhoneModelMissing.banner(quickWorks = true))
        // Not when the owner turned them off, nor where every task is refused.
        assertEquals(BrainProblem.PhoneModelMissing.text, BrainProblem.PhoneModelMissing.banner(quickWorks = false))
        assertEquals(BrainProblem.CloudOff.text, BrainProblem.CloudOff.banner(quickWorks = true))
        assertFalse(BrainProblem.CloudOff.simpleWork)
        val d = BrainProblem.PhoneModelDownloading(42, BrainProblem.PhoneModelDownloading.Stage.DOWNLOADING).banner(quickWorks = true)
        assertTrue(d, d.startsWith("Простые команды уже работают.") && d.contains("42%"))
        for (blocked in listOf(true, false)) {
            assertFalse(HomeText.micName(blocked).contains("не может"))
            assertFalse(HomeText.micHint(blocked).contains("не может"))
        }
    }

    @Test fun ux05TheNeuralNetworkIsTheLastStepAndNotRequired() {
        assertEquals(SetupStep.MODEL, FirstRun.steps.last())
        assertTrue(FirstRun.steps.indexOf(SetupStep.ACCESSIBILITY) < FirstRun.steps.indexOf(SetupStep.VOICE))
        assertFalse(SetupStep.MODEL in FirstRun.missingForTasks(SetupFacts()))
        assertTrue(FirstRun.title(SetupStep.MODEL).contains("необязательно"))
    }

    // UX-06, UX-08: questions and one speech channel

    @Test fun ux08OneChannelSpeaks() {
        assertEquals(SpeechChannel.SCREEN_READER, SpeechRules.line(screenReader = true, wanted = true))
        assertEquals(SpeechChannel.APP, SpeechRules.line(screenReader = false, wanted = true))
        assertEquals(SpeechChannel.NONE, SpeechRules.line(screenReader = false, wanted = false))
        // The runner reads the answer itself when reading is on: TalkBack is then not given it too.
        assertEquals(SpeechChannel.APP, SpeechRules.answer(screenReader = true, readsAloud = true))
        assertEquals(SpeechChannel.SCREEN_READER, SpeechRules.answer(screenReader = true, readsAloud = false))
        // The spoken confirmation asks and listens: nobody speaks over it. A locked phone says nothing.
        assertEquals(SpeechChannel.NONE, SpeechRules.question(screenReader = true, wanted = true, locked = false, voiceAsks = true))
        assertEquals(SpeechChannel.NONE, SpeechRules.question(screenReader = true, wanted = true, locked = true, voiceAsks = false))
        assertEquals(SpeechChannel.APP, SpeechRules.question(screenReader = false, wanted = true, locked = false, voiceAsks = false))
    }

    @Test fun ux08HeardWordsAreNotAnnouncedWhileTheMicrophoneIsOpen() {
        val views = source("ui/voice/VoiceViews.kt")
        assertTrue(views.contains("phase == VoicePhase.PROCESSING || phase == VoicePhase.ERROR"))
        // The error line keeps its own live region; the partial text goes through the rule.
        assertEquals(2, Regex("\\.announced\\(state\\.phase\\)").findAll(views).count())
        assertTrue(source("ui/voice/ConversationBar.kt").contains("if (ui.listening) Modifier else Modifier.semantics { liveRegion"))
    }

    private class FakeVoice(private val slow: Boolean = false) : QuestionVoice {
        val said = mutableListOf<String>()
        var ended = 0
        override suspend fun begin(text: String, confirm: Boolean) {
            if (slow) awaitCancellation()
            said += text
        }

        override fun end() {
            ended++
        }
    }

    private class Card(private val answer: CompletableDeferred<String> = CompletableDeferred()) : UserGate {
        fun give(text: String) = answer.complete(text)
        override suspend fun confirm(category: RiskCategory, summary: String) = answer.await() == "yes"
        override suspend fun ask(question: String, options: List<String>) = answer.await()
        override suspend fun handToUser(reason: String) {
            answer.await()
        }
    }

    @Test fun ux06QuestionsAreSaidAndTheCardStillDecides() = runBlocking<Unit> {
        val voice = FakeVoice()
        val card = Card()
        val gate = SpokenQuestionGate(card, voice)
        launch {
            delay(20)
            card.give("Мама")
        }
        assertEquals("Мама", gate.ask("Кому написать?", listOf("Мама", "Саша")))
        assertEquals(listOf("Вопрос: Кому написать? Варианты: Мама, Саша."), voice.said)
        assertEquals(1, voice.ended)
        assertEquals("Сделайте это сами: Введите пароль. Когда закончите, нажмите кнопку на экране.", QuestionWords.handOff("Введите пароль"))
    }

    @Test fun ux06AVoiceThatHangsHoldsNoCard() = runBlocking<Unit> {
        val card = Card().apply { give("no") }
        val voice = FakeVoice(slow = true)
        // A "no" stays a "no", and the gate ends although the voice never did.
        assertFalse(SpokenQuestionGate(card, voice).confirm(RiskCategory.SEND, "Отправить сообщение"))
        assertEquals(1, voice.ended)
    }

    @Test fun ux06TheEndOfATaskAndThePhaseAreAnnounced() {
        assertEquals("Задача закончена. Будильник стоит на 7:00", NoticeText.taskEnded("Будильник стоит\nна 7:00"))
        assertTrue(NoticeText.taskEnded("а".repeat(1000)).length < 450)
        // The same line said twice differs, or the live region stays silent.
        val a = Announcement("Уже выполняется", 1, 0)
        assertFalse(NoticeText.spoken(a) == NoticeText.spoken(a.copy(seq = 2)))
        assertFalse(NoticeText.fresh(a, 60_000))
        val overlay = source("overlay/OverlayUi.kt")
        assertTrue(overlay.contains("Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }"))
        assertTrue(com.phoneuse.overlay.STOP_MIN_DP >= 56)
        assertTrue(overlay.contains("heightIn(min = STOP_MIN_DP.dp)") && overlay.contains(".size(STOP_MIN_DP.dp)"))
        assertTrue(source("app/AgentRunner.kt").contains("SpokenQuestionGate("))
    }

    // UX-09 … UX-13

    @Test fun ux09TheVoiceStepDownloadsItselfAndTheApkHoldsNoModel() {
        val wizard = source("ui/home/FirstRunScreen.kt")
        assertTrue(wizard.contains("VoiceDownload(ModelCatalog.STT_VOSK_RU"))
        // The voice for reading has a license with limits: its dialog comes first.
        assertTrue(wizard.contains("DownloadDialog(\n                    ModelCatalog.TTS_SUPERTONIC"))
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).firstOrNull { it.isDirectory }
        assertTrue(assets?.walkTopDown().orEmpty().none { it.extension in setOf("onnx", "bz2", "litertlm") })
    }

    @Test fun ux10RefusalsAreNotOnlyPopUps() {
        for (path in listOf("app/AgentRunner.kt", "ui/chat/ChatScreen.kt", "assist/AssistVoiceActivity.kt", "notify/NotifyActionReceiver.kt", "ui/home/FirstRunScreen.kt")) {
            assertFalse(path, source(path).contains("Toast.makeText"))
            assertTrue(path, source(path).contains("Refusals.tell("))
        }
        assertTrue(source("ui/MainActivity.kt").contains("com.phoneuse.ui.home.NoticeHost("))
    }

    @Test fun ux11NothingTappableIsLowerThan48dp() {
        val small = Regex("\\.height(In)?\\((min = )?(26|32|34|36|38|40|44)\\.dp\\)")
        for (path in listOf("ui/chat/MessageList.kt", "ui/memory/MemoryScreen.kt", "ui/home/NudgeCards.kt", "ui/chat/DrawerContent.kt")) {
            val tappable = source(path).split("Modifier\n").filter { it.substringBefore(") {").contains("lickable(") }
            for (m in tappable) {
                val chain = m.substringBefore("lickable(")
                assertFalse("$path: $chain", small.containsMatchIn(chain) && !chain.contains("Text("))
            }
        }
        assertTrue(source("ui/theme/Controls.kt").contains("    maxLines: Int = 2,\n"))
    }

    @Test fun ux12NoTemplateOffersWhatThisBuildCannotDo() {
        assertTrue(RoutineTemplates.all.none { it.draft.trigger == TriggerKind.PLACE })
        assertEquals(6, RoutineTemplates.all.size)
        assertTrue(source("routine/RoutineScheduler.kt").contains("fun available(): Boolean = false"))
    }

    @Test fun ux13TheHintHasTheNewNameAndTheRecordingItsOwnWords() {
        assertEquals("Скажите: «Люцирион, поставь будильник на семь утра»", com.phoneuse.diagnostics.DiagnosticText.say)
        assertTrue(com.phoneuse.diagnostics.DiagnosticText.say.contains(com.phoneuse.diagnostics.DiagnosticInputs.ASKED_PHRASE))
        // res/raw/diag_ru_phrase.wav says «Голос, …».
        assertTrue(com.phoneuse.diagnostics.DiagnosticInputs.SPOKEN_PHRASE.startsWith("Голос,"))
        val s = source("ui/settings/SettingsScreen.kt")
        val specialist = s.indexOf("Section(tr(\"For a specialist\"")
        assertTrue(specialist > s.indexOf("Section(tr(\"Display\""))
        for (row in listOf("INSTRUCTION_LABELS, instructionMode), onClick", "DiagnosticsEntry()", "SpeedEntry()", "onClick = onOpenUsage)", "onClick = onOpenConnectors)")) {
            assertTrue(row, s.indexOf(row) > specialist)
        }
    }
}
