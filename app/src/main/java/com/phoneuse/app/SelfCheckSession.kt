package com.phoneuse.app

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.phoneuse.BuildConfig
import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.AgentLoop
import com.phoneuse.agent.SteeringQueue
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.UserGate
import com.phoneuse.crash.CrashJournal
import com.phoneuse.diagnostics.AccessState
import com.phoneuse.diagnostics.CheckMark
import com.phoneuse.diagnostics.Diagnostics
import com.phoneuse.diagnostics.JournalEntry
import com.phoneuse.diagnostics.MeasuringModel
import com.phoneuse.diagnostics.ModelSandbox
import com.phoneuse.diagnostics.PhoneInfo
import com.phoneuse.diagnostics.SandboxDevice
import com.phoneuse.diagnostics.Scenario
import com.phoneuse.diagnostics.ScenarioResult
import com.phoneuse.diagnostics.SelfCheck
import com.phoneuse.diagnostics.SelfCheckReport
import com.phoneuse.diagnostics.SelfCheckText
import com.phoneuse.diagnostics.WindowLine
import com.phoneuse.diagnostics.SpeedBench
import com.phoneuse.diagnostics.SpeedWays
import com.phoneuse.i18n.tr
import kotlinx.coroutines.flow.first
import com.phoneuse.model.local.LocalAccel
import com.phoneuse.model.local.LocalModel
import com.phoneuse.phone.PhoneUseNotificationListener
import com.phoneuse.risk.RiskCategory
import com.phoneuse.service.PhoneUseAccessibilityService
import com.phoneuse.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** What the self-check screen shows. */
data class SelfCheckUi(
    val running: Boolean = false,
    val current: Scenario? = null,
    val results: List<ScenarioResult> = emptyList(),
    /** The last report's text (this run's, or the one kept from an earlier run). */
    val report: String? = null,
    val note: String? = null,
)

/**
 * GOLOS K49 «Самопроверка» on the phone: [SelfCheck] with the real parts, run in the app's own scope (the screen may
 * go to the background while Settings and Telegram are in front). While it runs, the run overlay is up: the user's
 * touches are blocked and its Stop button stops the check. At the end touches are given back, the overlay goes and
 * GOLOS comes to the front again.
 *
 * Kept on the phone only: the last report (filesDir/[REPORT_FILE]) and the scenario running now
 * (filesDir/[STEP_FILE], cleared at the end), which tells the next start where a check the app did not survive
 * stopped. Nothing is sent: the report leaves the phone only through the share sheet, on the user's press.
 */
object SelfCheckSession {
    private const val TAG = "PhoneUse"
    const val REPORT_FILE = "selfcheck_report.txt"
    const val STEP_FILE = "selfcheck_step.txt"

    /** The overlay's dock keeps a draft per conversation; the self-check has none, so it gets its own number. */
    private const val OVERLAY_ID = -49L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(SelfCheckUi())
    val state: StateFlow<SelfCheckUi> = _state.asStateFlow()

    @Volatile private var job: Job? = null

    /** Reads the last report and an unfinished check's step, when the screen opens (not while a check runs). */
    fun load(context: Context) {
        if (job?.isActive == true) return
        val dir = context.applicationContext.filesDir
        val text = runCatching { File(dir, REPORT_FILE).takeIf { it.isFile }?.readText() }.getOrNull()
        val stopped = previousStep(context)
        _state.value = SelfCheckUi(report = text ?: _state.value.report, note = stopped?.let { (s, vision) -> SelfCheckText.stopNote(s, vision) })
    }

    private fun previousStop(context: Context): Scenario? = previousStep(context)?.first

    /** The scenario an unfinished check stopped at, and whether it ran with vision (K53, «S5 со зрением»). */
    private fun previousStep(context: Context): Pair<Scenario, Boolean>? {
        val f = File(context.applicationContext.filesDir, STEP_FILE)
        if (!f.isFile) return null
        val name = runCatching { f.readText() }.getOrNull() ?: return null
        return SelfCheckText.parseStep(name)
    }

    fun stop() {
        job?.cancel()
    }

    /**
     * [cpuModel] (K51, «S5 на процессоре»): only S5, on the CPU without vision, to compare with the usual engine.
     * [visionModel] (K53, «S5 со зрением»): only S5, on the GPU with vision, the model reading a synthetic picture of the
     * whole screen; the step journal names it, so a crash on the picture is told at the next opening.
     * [voiceOnly] (K77, «S9 Голос»): only S9, the local recognition on recordings the local voice makes in memory.
     */
    fun start(context: Context, cpuModel: Boolean = false, visionModel: Boolean = false, voiceOnly: Boolean = false) {
        val app = context.applicationContext
        if (job?.isActive == true) return
        // The model and the screen are the task's: one at a time.
        if (AppGraph.runner.running.value) {
            _state.update { it.copy(note = SelfCheckText.busy) }
            return
        }
        val previous = previousStop(app)
        val stepFile = File(app.filesDir, STEP_FILE)
        _state.value = SelfCheckUi(running = true, report = null, note = null)
        val vision = visionModel && !cpuModel
        val check = create(app, cpuModel, vision)
        val scenarios = when {
            cpuModel || vision -> listOf(Scenario.MODEL)
            voiceOnly -> listOf(Scenario.VOICE)
            // GOLOS K78: S6 (the journal of how the process ended) first, so a run that dies later in S5 or S9 still has
            // read why the previous one died; and the scenario the previous run died in is left to its own button once.
            else -> listOf(Scenario.JOURNAL) + Scenario.entries.filter {
                it != Scenario.JOURNAL && !(it == previous && (it == Scenario.MODEL || it == Scenario.VOICE))
            }
        }
        job = scope.launch {
            val overlay = OverlaySession(onStop = { stop() }, onSteer = { false })
            val results = ArrayList<ScenarioResult>()
            var report: SelfCheckReport? = null
            try {
                val engaged = overlay.engage(OVERLAY_ID, SelfCheckText.title)
                if (!engaged) Log.w(TAG, "self-check: no overlay (the accessibility service is off)")
                report = check.run(
                    scenarios = scenarios,
                    previousStop = previous,
                    onStart = { s ->
                        runCatching { stepFile.writeText(SelfCheckText.stepName(s, vision)) }
                        _state.update { it.copy(current = s) }
                        overlay.addLine("${s.code} · ${s.title}")
                    },
                    onResult = { r ->
                        synchronized(results) { results += r }
                        _state.update { it.copy(results = it.results + r) }
                        overlay.addLine("${r.scenario.code} ${r.mark.sign} ${r.summary}")
                    },
                )
            } catch (e: CancellationException) {
                report = check.report(synchronized(results) { results.toList() }, stopped = true, previousStop = previous)
                throw e
            } catch (t: Throwable) {
                com.phoneuse.crash.CrashJournal.record("selfcheck", t)
                report = check.report(synchronized(results) { results.toList() }, stopped = true, previousStop = previous)
            } finally {
                withContext(NonCancellable) {
                    runCatching { overlay.releaseNow() }
                    runCatching { stepFile.delete() }
                    val text = report?.text()
                    if (text != null) runCatching { File(app.filesDir, REPORT_FILE).writeText(text) }
                    _state.update { it.copy(running = false, current = null, report = text ?: it.report) }
                    returnToApp(app)
                }
            }
        }
    }

    /**
     * GOLOS K62, «S8 Скорость»: the sandbox task (S5's) done by code without the model, then by the phone's model at
     * every step, and the model on a short prompt ([SpeedBench]). Only the sandbox and the model: no overlay, no
     * real screen, nothing sent. The report replaces the screen's last report (and is kept like it).
     */
    fun startSpeed(context: Context) {
        val app = context.applicationContext
        if (job?.isActive == true) return
        if (AppGraph.runner.running.value) {
            _state.update { it.copy(note = SelfCheckText.busy) }
            return
        }
        _state.value = SelfCheckUi(running = true, report = null, note = SelfCheckText.speed + ": " + SelfCheckText.running)
        job = scope.launch {
            var text: String? = null
            try {
                text = speedBench(app)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                com.phoneuse.crash.CrashJournal.record("selfcheck-speed", t)
                text = SelfCheckText.speed + ": " + t.javaClass.simpleName
            } finally {
                withContext(NonCancellable) {
                    val t = text
                    if (t != null) runCatching { File(app.filesDir, REPORT_FILE).writeText(t) }
                    _state.update { it.copy(running = false, current = null, report = t ?: it.report, note = null) }
                }
            }
        }
    }

    /**
     * K69: every way of S8 on the sandbox ([SpeedWays]): code and the skill first (no model), then the phone's model on an
     * engine of S8's own that measures prefill and decode apart (its benchmark on; the app's engine is freed first and
     * loads again on the next task), each way with its own switches (context reuse, short replies) on that engine only:
     * the owner's settings are not changed. If the measuring engine cannot be used, the app's own runtime is used.
     */
    private suspend fun speedBench(app: Context): String {
        val setup = LocalAgentPath.typedTask(AppGraph.settings)
        val ways = SpeedWays(
            executor = { device -> ToolExecutor(device, SandboxGate, null, trustUserAuthorized = false, screenshots = false, registry = { d -> LocalAgentPath.registry(d) }) },
            instructions = setup.instructions, style = setup.style, observeFirst = setup.observeFirst,
            clock = { SystemClock.elapsedRealtime() },
        )
        val reuse = AppGraph.settings.speedReuse.first()
        val short = AppGraph.settings.speedShort.first()
        val code = ways.code()
        val skill = ways.skill()
        val modelWays = listOf(SpeedBench.Way.MODEL, SpeedBench.Way.MODEL_REUSE, SpeedBench.Way.MODEL_SHORT, SpeedBench.Way.PLAN, SpeedBench.Way.PLAN_REUSE)
        fun table(model: Map<SpeedBench.Way, SpeedBench.Run>, note: String?): List<SpeedBench.Entry> =
            modelWays.take(3).map { SpeedBench.Entry(it, model[it], note) } +
                SpeedBench.Entry(SpeedBench.Way.SKILL, skill) +
                modelWays.drop(3).map { SpeedBench.Entry(it, model[it], note) } +
                SpeedBench.Entry(SpeedBench.Way.CODE, code)
        if (!LocalModel.isInstalled(app)) {
            val none = tr("no model on the phone", "휴대폰에 모델 없음")
            return SpeedBench.text(table(emptyMap(), none), null, reuse, short)
        }
        val separate = runCatching { LocalModel.separate(app, LocalModel.attempts(app), measure = true) }.getOrNull()
        try {
            // The short prompt first: it also loads the engine, so the ways do not pay for the load.
            var shortPrompt = separate?.let { h -> runCatching { probe(h.client()) }.getOrNull() }
            // The measuring engine did not answer: S8 goes on with the app's own runtime (timing by the stream).
            val holder = separate?.takeIf { shortPrompt != null }
            if (separate != null && holder == null) withContext(NonCancellable) { separate.close() }
            val model = LinkedHashMap<SpeedBench.Way, SpeedBench.Run>()
            val engineNote: String
            if (holder != null) {
                engineNote = (holder.backend ?: "?") + tr(", measuring (S8's own engine)", ", 측정 중 (S8 전용 엔진)")
                for (way in modelWays) {
                    holder.reuse = way == SpeedBench.Way.MODEL_REUSE || way == SpeedBench.Way.PLAN_REUSE
                    holder.short = way == SpeedBench.Way.MODEL_SHORT
                    val plans = way == SpeedBench.Way.PLAN || way == SpeedBench.Way.PLAN_REUSE
                    model[way] = ways.model(holder.client(), plans, holder.runtime)
                }
            } else {
                val runtime = LocalModel.runtime(app)
                shortPrompt = runCatching { probe(LocalModel.client(app, screenshots = false)) }.getOrNull()
                engineNote = (LocalModel.lastBackend ?: "?") + tr(", the app's engine (timing by the stream)", ", 앱 엔진 (스트림 기준 시간)")
                try {
                    for (way in modelWays) {
                        LocalModel.reuseContext = way == SpeedBench.Way.MODEL_REUSE || way == SpeedBench.Way.PLAN_REUSE
                        LocalModel.shortReplies = way == SpeedBench.Way.MODEL_SHORT
                        val plans = way == SpeedBench.Way.PLAN || way == SpeedBench.Way.PLAN_REUSE
                        model[way] = ways.model(LocalModel.client(app, screenshots = false), plans, runtime)
                    }
                } finally {
                    LocalModel.reuseContext = reuse
                    LocalModel.shortReplies = short
                }
            }
            return SpeedBench.text(table(model, null), shortPrompt, reuse, short, engineNote)
        } finally {
            withContext(NonCancellable) { separate?.close() }
        }
    }

    /** The phone's model on [SpeedBench]'s short prompt: the first output's time, the whole reply's, its characters. */
    private suspend fun probe(client: com.phoneuse.model.ModelClient): SpeedBench.Probe {
        val out = StringBuilder()
        val started = SystemClock.elapsedRealtime()
        val turn = client.next(SpeedBench.PROBE_SYSTEM, listOf(com.phoneuse.model.InputItem.UserText(SpeedBench.PROBE_USER)), emptyList(), { out.append(it) })
        val total = SystemClock.elapsedRealtime() - started
        val text = turn.text ?: out.toString()
        return SpeedBench.Probe(turn.firstOutputMs, total, text.length, text)
    }

    /** GOLOS in front again (Settings or Telegram was): the self-check screen is still open over Settings. */
    private fun returnToApp(app: Context) {
        val from: Context = PhoneUseAccessibilityService.instance ?: app
        runCatching {
            from.startActivity(
                Intent(from, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }.onFailure { Log.w(TAG, "self-check: could not bring GOLOS back", it) }
    }

    private fun create(app: Context, cpuModel: Boolean, visionModel: Boolean): SelfCheck {
        val model: (suspend () -> ScenarioResult)? = if (LocalModel.isInstalled(app)) suspend { sandbox(app, cpuModel, visionModel) } else null
        return create(app, model)
    }

    private fun create(app: Context, model: (suspend () -> ScenarioResult)?): SelfCheck = SelfCheck(
        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        phone = { phone() },
        access = { access(app) },
        device = LiveDeviceController,
        settingsPackage = { settingsPackage(app) },
        model = model,
        journal = { journal() },
        windows = { windows() },
        // S7 (K57): the message journal's counts of the last day.
        messages = { com.phoneuse.digest.JournalHealth.read(com.phoneuse.digest.AndroidJournalSource(app), System.currentTimeMillis()) },
        // S9 (K77): the local voice's recordings heard by the local recognizer, in memory; skipped without the models.
        voice = { com.phoneuse.diagnostics.AndroidVoiceLoopback.run(app) },
    )

    // ---- the parts -------------------------------------------------------------------------------------------------

    /** K56: the same facts the quick «какая версия андроида» tells ([PhoneFacts]). */
    private fun phone(): PhoneInfo = PhoneFacts.read()

    private fun access(app: Context): AccessState {
        val service = PhoneUseAccessibilityService.instance
        val connected = service != null && PhoneUseAccessibilityService.connected.value && service.isConnectionLive()
        val enabled = connected || runCatching {
            val list = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            list.split(':').any { it.startsWith(app.packageName + "/") }
        }.getOrDefault(false)
        return AccessState(
            accessibilityOn = enabled,
            accessibilityConnected = connected,
            notificationAccess = runCatching { PhoneUseNotificationListener.enabled(app) }.getOrDefault(false),
            postNotifications = app.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true,
            microphone = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            batteryUnrestricted = app.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName) == true,
        )
    }

    private fun settingsPackage(app: Context): String? = runCatching {
        app.packageManager.resolveActivity(Intent(Settings.ACTION_SETTINGS), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull() ?: "com.android.settings"

    private fun journal(): List<JournalEntry> =
        CrashJournal.current?.entries().orEmpty().map { JournalEntry(it.at, it.kind, it.where, it.error, it.stack) }

    /** The windows as the system lists them now (our overlay left out): type, package, nodes. */
    private fun windows(): List<WindowLine>? {
        val service = PhoneUseAccessibilityService.instance ?: return null
        return runCatching {
            service.windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.map { w ->
                val root = w.root
                WindowLine(typeName(w.type), root?.packageName?.toString(), root?.let { nodeCount(it) } ?: 0)
            }
        }.getOrNull()
    }

    private fun typeName(type: Int): String = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "app"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "keyboard"
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "divider"
        else -> "type$type"
    }

    /** Nodes under [root], at most [MAX_NODES]. */
    private fun nodeCount(root: AccessibilityNodeInfo): Int {
        var n = 0
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty() && n < MAX_NODES) {
            val node = queue.removeFirst()
            n++
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return n
    }

    private const val MAX_NODES = 5000

    // ---- S5: the local model in the sandbox ------------------------------------------------------------------------

    /** Refuses every card and question: in the sandbox nobody answers and nothing may be confirmed. */
    private object SandboxGate : UserGate {
        override suspend fun confirm(category: RiskCategory, summary: String): Boolean = false
        override suspend fun ask(question: String, options: List<String>): String = ""
        override suspend fun handToUser(reason: String) = Unit
    }

    private fun rssMb(): Long? = runCatching { Diagnostics.rssMb(File("/proc/self/status").readText()) }.getOrNull()

    /**
     * The agent's own loop with the local model, on [SandboxDevice] only: the executor gets no phone, files, messages,
     * memory, connectors or app context, so the registry's modules of the phone's data offer nothing and every tap, text
     * and key goes to the sandbox; nothing can reach the phone or leave it. K52: the rest is the real local run's path
     * ([LocalAgentPath]): the same registry, the same instructions and prompt style from Settings, the same start as a
     * typed or spoken task (the model reads the screen itself), the same client (LocalPrompt, Gemma4ToolCalls).
     */
    private suspend fun sandbox(app: Context, cpu: Boolean, vision: Boolean): ScenarioResult {
        val started = SystemClock.elapsedRealtime()
        // K51: «S5 на процессоре» runs on an engine of its own, the CPU without vision (the app's engine is freed first).
        // K53: «S5 со зрением» too, on the GPU with the vision part and nothing else (whatever the protection holds now).
        val separate = when {
            cpu -> LocalModel.separate(app, listOf(LocalAccel.Attempt(gpu = false, vision = false)))
            vision -> LocalModel.separate(app, listOf(LocalAccel.Attempt(gpu = true, vision = true)))
            else -> null
        }
        try {
            val main = sandboxRun(app, started, separate, cpu, vision)
            // K54: then «S5 со старта ГОЛОС»: the same task from GOLOS's own screen (D8); not when the model did not
            // answer, and not for the comparison runs (on the processor, with vision).
            if (main.mark == CheckMark.FAIL || cpu || vision) return main
            val own = sandboxRun(app, SystemClock.elapsedRealtime(), separate, cpu, vision, fromOwnApp = true)
            return ModelSandbox.merge(main, own)
        } finally {
            withContext(NonCancellable) { separate?.close() }
        }
    }

    /**
     * K53: the picture of «S5 со зрением»: one colour, the whole screen (1080×2400), made in code — a JPEG as the
     * phone's own screenshots are (Bitmap), or the sandbox's PNG if the phone cannot make one. Never the phone's screen.
     */
    private fun syntheticScreen(): ByteArray = runCatching {
        val bmp = android.graphics.Bitmap.createBitmap(SandboxDevice.WIDTH, SandboxDevice.HEIGHT, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            bmp.eraseColor(android.graphics.Color.rgb(0xF2, 0xF2, 0xF2))
            java.io.ByteArrayOutputStream().use { out ->
                check(bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, out))
                out.toByteArray()
            }
        } finally {
            bmp.recycle()
        }
    }.getOrElse { SandboxDevice.solidPng(SandboxDevice.WIDTH, SandboxDevice.HEIGHT) }

    private suspend fun sandboxRun(
        app: Context, started: Long, separate: LocalModel.SeparateRuntime?, cpu: Boolean, vision: Boolean, fromOwnApp: Boolean = false,
    ): ScenarioResult {
        val measuring = MeasuringModel(separate?.client(images = vision) ?: LocalModel.client(app, screenshots = false))
        val device = if (vision) SandboxDevice(syntheticScreen(), startsOnOwnApp = fromOwnApp) else SandboxDevice(startsOnOwnApp = fromOwnApp)
        val setup = LocalAgentPath.typedTask(AppGraph.settings)
        val executor = ToolExecutor(
            device, SandboxGate, null,
            trustUserAuthorized = false,
            screenshots = vision,
            registry = { d -> LocalAgentPath.registry(d) },
        )
        val loop = AgentLoop(
            measuring, executor, SteeringQueue(),
            maxSteps = ModelSandbox.MAX_STEPS,
            instructions = setup.instructions,
            checkResults = false,
            promptStyle = setup.style,
        )
        var answer: String? = null
        var failure: String? = null
        val (done, peak) = ModelSandbox.withPeak(::rssMb) {
            withTimeoutOrNull(ModelSandbox.LIMIT_MS) {
                loop.run(emptyList(), ModelSandbox.GOAL, observeFirst = setup.observeFirst).collect { e ->
                    when (e) {
                        is AgentEvent.Finished ->
                            if (e.status == TaskStatus.FAILED) failure = e.note ?: e.summary else answer = listOfNotNull(e.summary, e.note).joinToString(" ")
                        is AgentEvent.Failed -> failure = e.message
                        else -> Unit
                    }
                }
                true
            }
        }
        val pss = runCatching { Debug.getPss() / 1024 }.getOrNull()
        val outcome = ModelSandbox.Outcome(
            steps = measuring.steps,
            answer = answer,
            failure = failure,
            timedOut = done == null,
            actions = device.actions,
            contextTokens = measuring.contextTokens,
            memoryPeakMb = peak,
            pssMb = pss,
            backend = if (separate != null) separate.backend else LocalModel.lastBackend,
            cpuRun = cpu,
            setting = runCatching { LocalAccel.settingText(LocalModel.files(app).accel()) }.getOrNull(),
            observeFirst = setup.observeFirst,
            visionRun = vision,
        )
        val ms = SystemClock.elapsedRealtime() - started
        if (fromOwnApp) return ModelSandbox.ownStartResult(outcome, ms, ModelSandbox.OwnStart(device.openedFromOwnApp, device.ownAppReads))
        return ModelSandbox.result(outcome, ms)
    }
}
