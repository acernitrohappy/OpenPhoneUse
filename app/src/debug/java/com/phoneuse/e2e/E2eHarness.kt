package com.phoneuse.e2e

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import android.util.Log
import com.phoneuse.app.AppGraph
import com.phoneuse.app.AuthMode
import com.phoneuse.app.InstructionMode
import com.phoneuse.app.LocalModelSource
import com.phoneuse.app.ModelProviders
import com.phoneuse.app.ScreenContent
import com.phoneuse.app.Source
import com.phoneuse.chat.MessageRole
import com.phoneuse.model.ChatCompletionsClient
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.service.PhoneUseAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit

/*
 * GOLOS K22: the adb hook of the agent e2e tests (debug build only, declared in app/src/debug/AndroidManifest.xml).
 * Only a sender holding android.permission.DUMP may call it, as with the service's DEBUG_* receiver: that is adb
 * shell (and the system), never another app. Commands, by the extra "cmd":
 *   load    script64=<base64 JSON>  the scripted model (ScriptedModel.kt) becomes the "local model" of the next runs
 *           (quick=false: GOLOS K43 quick commands off, for a scenario of the model's own route; on otherwise)
 *   bridge  base=<url> model=<name> a model server (Ollama on the emulator's host) stands in as the "local model"
 *           (both take prompt=auto|compact|full, GOLOS K31 Settings "Instruction"; load defaults to full, as in K22,
 *           bridge to auto, which is compact for this "local model"; bridge also takes timeout_min=<minutes per request>)
 *   pc      base=<https url> code=<pairing code> model=<name>  GOLOS K37: pairs with golos-bridge as the app does
 *           (Settings → My computer: HMAC proof, pinned certificate, home network only) and uses that client as the
 *           "local model"; takes prompt= and timeout_min= as bridge does
 *   cloud   provider=openai|anthropic model=<id> key64=<base64 key>  GOLOS K42 model stand (bench/compare_models.py
 *           --cloud, run by the owner by hand, never in CI): the app's own OpenAI / Claude client with the owner's key from
 *           his environment stands in as the "local model" of the next runs; the key is kept in memory only, never
 *           written to the journal or the settings; takes prompt= (default full) and timeout_min=
 *   hybrid  script64=<base64 JSON>  GOLOS K42: a second scripted model stands in for the cloud provider of the
 *           "Auto (hybrid)" brain, which is switched on (after load: the local one stays the phone's model)
 *   run     task64=<base64 text>    starts a task as if typed in a new conversation; its end and reply go to the journal
 *   status                          writes whether the accessibility service is connected and a run is going
 *   messenger_post / messenger_clear  K38: posts / removes the test messenger's chat notifications (E2eMessenger.kt)
 *   clear                           back to the app's own local model (and no stand-in cloud, hybrid off)
 * The journal: <external files>/k22/journal.jsonl (adb shell cat), one JSON object per line, also logcat tag GOLOS_K22.
 */
class E2eReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        E2eHarness.scope.launch {
            try {
                E2eHarness.handle(app, intent)
            } catch (e: Exception) {
                Log.e(E2eHarness.TAG, "command failed", e)
                E2eHarness.write(app, buildJsonObject { put("ev", "error"); put("message", e.toString().take(500)) })
            } finally {
                pending.finish()
            }
        }
    }
}

object E2eHarness {
    const val TAG = "GOLOS_K22"
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile private var journalFile: File? = null

    suspend fun handle(app: Context, intent: Intent) {
        when (val cmd = intent.getStringExtra("cmd")) {
            "load" -> {
                val script = Script.parse(decode(intent.getStringExtra("script64")) ?: error("script64 required"))
                reset(app)
                // The level A scripts expect the full tool list (K22); a script may ask for another prompt.
                AppGraph.settings.setInstructionMode(promptMode(intent, InstructionMode.FULL))
                // GOLOS K43: quick commands as in the app (on), unless a scenario of the model's own route says quick=false.
                AppGraph.settings.setQuickCommands(intent.getStringExtra("quick") != "false")
                useAsLocal { ScriptedModelClient(script, { write(app, it) }) }
                write(app, buildJsonObject { put("ev", "loaded"); put("script", script.name); put("steps", script.steps.size) })
            }
            "bridge" -> {
                val base = intent.getStringExtra("base") ?: error("base required")
                val model = intent.getStringExtra("model") ?: error("model required")
                reset(app)
                AppGraph.settings.setModel(model)
                val prompt = promptMode(intent, InstructionMode.AUTO)
                AppGraph.settings.setInstructionMode(prompt)
                // A small model on the CI runner's CPU takes minutes for a long prompt: far longer than the app's own timeouts.
                val timeoutMin = intent.getStringExtra("timeout_min")?.toLongOrNull()?.coerceIn(1L, 120L) ?: BRIDGE_TIMEOUT_MIN
                val http = AppGraph.http.newBuilder()
                    .readTimeout(timeoutMin, TimeUnit.MINUTES)
                    .callTimeout(timeoutMin, TimeUnit.MINUTES)
                    .apply { if (intent.getStringExtra("strip_effort") != "false") addInterceptor(Interceptor { stripEffort(it) }) }
                    .build()
                useAsLocal { TimedClient(ChatCompletionsClient(ModelProviders.compatibleEndpoint(base), "", options(model), http)) { write(app, it) } }
                write(app, buildJsonObject { put("ev", "loaded"); put("script", "bridge"); put("model", model); put("prompt", prompt.name.lowercase()) })
            }
            "pc" -> {
                val parsed = com.phoneuse.pc.PcAddress.parse(intent.getStringExtra("base") ?: error("base required"))
                val address = (parsed as? com.phoneuse.pc.PcAddress.Parsed.Ok) ?: error("base is not a home network address: $parsed")
                val model = intent.getStringExtra("model") ?: error("model required")
                reset(app)
                AppGraph.settings.setModel(model)
                val prompt = promptMode(intent, InstructionMode.AUTO)
                AppGraph.settings.setInstructionMode(prompt)
                val timeoutMin = intent.getStringExtra("timeout_min")?.toLongOrNull()?.coerceIn(1L, 120L) ?: BRIDGE_TIMEOUT_MIN
                val http = AppGraph.http.newBuilder().readTimeout(timeoutMin, TimeUnit.MINUTES).callTimeout(timeoutMin, TimeUnit.MINUTES).build()
                val link = com.phoneuse.pc.PcLink(http)
                when (val r = link.pair(address, intent.getStringExtra("code") ?: error("code required"))) {
                    is com.phoneuse.pc.PcPairResult.Paired -> {
                        val pairing = r.pairing.copy(model = model)
                        write(app, buildJsonObject { put("ev", "pc_paired"); put("pin", pairing.pin.take(12)); put("ollama", r.health?.ollama ?: "") })
                        useAsLocal { TimedClient(link.client(pairing, options(model), http)) { write(app, it) } }
                        write(app, buildJsonObject { put("ev", "loaded"); put("script", "pc"); put("model", model); put("prompt", prompt.name.lowercase()) })
                    }
                    else -> write(app, buildJsonObject { put("ev", "error"); put("message", "pc pairing failed: $r") })
                }
            }
            "cloud" -> {
                val provider = intent.getStringExtra("provider") ?: error("provider required")
                val model = intent.getStringExtra("model") ?: error("model required")
                val key = decode(intent.getStringExtra("key64"))?.trim()?.takeIf { it.isNotEmpty() } ?: error("key64 required")
                reset(app)
                val prompt = promptMode(intent, InstructionMode.FULL)
                AppGraph.settings.setInstructionMode(prompt)
                val timeoutMin = intent.getStringExtra("timeout_min")?.toLongOrNull()?.coerceIn(1L, 120L) ?: BRIDGE_TIMEOUT_MIN
                val http = AppGraph.http.newBuilder().readTimeout(timeoutMin, TimeUnit.MINUTES).callTimeout(timeoutMin, TimeUnit.MINUTES).build()
                val backend = when (provider) {
                    "openai" -> com.phoneuse.app.ModelBackend.OpenAi(AuthMode.API_KEY, com.phoneuse.auth.ApiKeyAuth(key))
                    "anthropic", "claude" -> com.phoneuse.app.ModelBackend.Claude(key)
                    else -> error("provider must be openai or anthropic")
                }
                useAsLocal { TimedClient(backend.client(options(model), http)) { write(app, it) } }
                write(app, buildJsonObject { put("ev", "loaded"); put("script", "cloud"); put("provider", provider); put("model", model); put("prompt", prompt.name.lowercase()) })
            }
            "hybrid" -> {
                val script = Script.parse(decode(intent.getStringExtra("script64")) ?: error("script64 required"))
                com.phoneuse.app.HybridCloud.debugCloud = { ScriptedModelClient(script, { write(app, it) }) }
                AppGraph.settings.setBrainHybrid(true)
                write(app, buildJsonObject { put("ev", "hybrid_loaded"); put("script", script.name); put("steps", script.steps.size) })
            }
            "run" -> run(app, decode(intent.getStringExtra("task64")) ?: error("task64 required"))
            "status" -> write(app, status())
            // K38: the test messenger's notifications (E2eMessenger), and their removal.
            "messenger_post" -> E2eMessenger.post(app)
            "messenger_clear" -> E2eMessenger.clear(app)
            "clear" -> {
                LocalModelSource.debugOverride = null
                com.phoneuse.app.HybridCloud.debugCloud = null
                AppGraph.settings.setBrainHybrid(false)
            }
            else -> write(app, buildJsonObject { put("ev", "error"); put("message", "unknown cmd $cmd") })
        }
    }

    /** The extra "prompt" (auto, compact, full) as Settings "Instruction", or [default]. */
    private fun promptMode(intent: Intent, default: InstructionMode): InstructionMode =
        intent.getStringExtra("prompt")?.let { p -> InstructionMode.entries.firstOrNull { it.name.equals(p, ignoreCase = true) } } ?: default

    /** Settings for a repeatable run: the local route, text-only screens, no spoken confirmation or reading aloud. */
    private suspend fun useAsLocal(make: () -> ModelClient) {
        val s = AppGraph.settings
        s.setAuthMode(AuthMode.LOCAL)
        s.setScreenContent(ScreenContent.TEXT_ONLY)
        s.setVoiceConfirm(false)
        s.setReadAloud(false)
        // K42: the hybrid brain only where a scenario switches it on ("hybrid").
        s.setBrainHybrid(false)
        com.phoneuse.app.HybridCloud.debugCloud = null
        LocalModelSource.debugOverride = object : LocalModelSource {
            override fun installed() = true
            override fun client(screenshots: Boolean): ModelClient = make()
        }
    }

    private fun options(model: String) = ModelOptions(model, fast = false, effort = "low")

    /**
     * Drops reasoning_effort from a chat request: Ollama refuses it for a model without thinking ("does not support
     * thinking", HTTP 400), and ChatCompletionsClient only retries without it when the error names reasoning_effort
     * (finding K22-F4). Test bridge only; the app's own provider is unchanged.
     */
    private fun stripEffort(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val body = request.body ?: return chain.proceed(request)
        val buffer = okio.Buffer()
        body.writeTo(buffer)
        val json = try {
            Json.parseToJsonElement(buffer.readUtf8()) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return chain.proceed(request)
        if ("reasoning_effort" !in json) return chain.proceed(request)
        val stripped = JsonObject(json - "reasoning_effort").toString().toRequestBody(body.contentType())
        return chain.proceed(request.newBuilder().post(stripped).build())
    }

    private suspend fun run(app: Context, task: String) {
        val runner = AppGraph.runner
        val startedAt = System.currentTimeMillis()
        val before = runner.activeConversation.value
        val ok = withContextMain { runner.send(null, task, Source.APP) }
        write(app, buildJsonObject { put("ev", "run_start"); put("started", ok); put("task", task) })
        if (!ok) return
        // The rest outlives the broadcast: wait for the run to end, then journal its stored reply.
        scope.launch {
            withTimeoutOrNull(START_WAIT_MS) { runner.running.first { it } }
            // The run picks its (new) conversation once its provider is chosen, a moment after it started.
            var conversation = withTimeoutOrNull(START_WAIT_MS) { runner.activeConversation.first { it != null && it != before } }
            runner.running.first { !it }
            val end = System.currentTimeMillis()
            // K42: a task the hybrid brain moved to the cloud ends in a new conversation: the reply of record is there.
            val firstConversation = conversation
            runner.activeConversation.value?.takeIf { it != before }?.let { conversation = it }
            if (conversation == null) conversation = AppGraph.chats.conversations().first().maxByOrNull { it.updatedAt }?.id
            var reply: String? = null
            var steps: List<String> = emptyList()
            var notice = ""
            // The reply is written as the run ends; give the write a moment.
            for (i in 0 until REPLY_POLLS) {
                val last = conversation?.let { id -> AppGraph.chats.messages(id).first().lastOrNull { it.role == MessageRole.ASSISTANT && it.createdAt >= startedAt } }
                if (last != null) {
                    reply = last.text
                    steps = last.steps.map { it.text }
                    notice = last.extras.notice ?: ""
                    break
                }
                delay(REPLY_POLL_MS)
            }
            write(
                app,
                buildJsonObject {
                    put("ev", "run_end")
                    put("conversation", conversation ?: -1L)
                    put("first_conversation", firstConversation ?: -1L)
                    put("notice", notice)
                    put("seconds", (end - startedAt) / 1000.0)
                    put("reply", reply ?: "")
                    put("steps", JsonArray(steps.map { JsonPrimitive(it) }))
                    // K43: the runner's own count of model calls in this run (0: done without the model).
                    put("model_calls", runner.lastModelCalls)
                },
            )
        }
    }

    private suspend fun <T> withContextMain(block: () -> T): T = kotlinx.coroutines.withContext(Dispatchers.Main) { block() }

    private fun status(): JsonObject = buildJsonObject {
        put("ev", "status")
        put("service", PhoneUseAccessibilityService.connected.value)
        put("overlay", PhoneUseAccessibilityService.instance?.overlay != null)
        put("running", AppGraph.runner.running.value)
        put("override", LocalModelSource.debugOverride != null)
    }

    private fun reset(app: Context) {
        val dir = File(app.getExternalFilesDir(null), "k22").apply { mkdirs() }
        journalFile = File(dir, "journal.jsonl").apply { writeText("") }
    }

    @Synchronized
    fun write(app: Context, event: JsonObject) {
        val line = JsonObject(event + ("t" to JsonPrimitive(System.currentTimeMillis()))).toString()
        val file = journalFile ?: File(File(app.getExternalFilesDir(null), "k22").apply { mkdirs() }, "journal.jsonl").also { journalFile = it }
        try {
            file.appendText(line + "\n")
        } catch (e: Exception) {
            Log.w(TAG, "journal write failed: ${e.javaClass.simpleName}")
        }
        Log.i(TAG, line.take(LOG_CHARS))
    }

    private fun decode(b64: String?): String? = b64?.let { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }

    private const val START_WAIT_MS = 10_000L
    private const val REPLY_POLLS = 50
    private const val REPLY_POLL_MS = 200L
    private const val LOG_CHARS = 3500
    private const val BRIDGE_TIMEOUT_MIN = 20L
}

/** A real model (level B) with each call's time, size and answer in the journal: steps and seconds of a run. */
class TimedClient(private val inner: ModelClient, private val journal: (JsonObject) -> Unit) : ModelClient {
    private var calls = 0

    override suspend fun next(
        instructions: String,
        input: List<InputItem>,
        tools: List<ToolSpec>,
        onTextDelta: (String) -> Unit,
    ): ModelTurn {
        val n = ++calls
        val chars = instructions.length + input.sumOf {
            when (it) {
                is InputItem.UserText -> it.text.length
                is InputItem.FunctionOutput -> it.output.length
                is InputItem.FunctionCall -> it.argumentsJson.length
                is InputItem.AssistantText -> it.text.length
                is InputItem.DeveloperText -> it.text.length
                else -> 0
            }
        } + tools.sumOf { it.description.length + it.parameters.toString().length }
        val start = System.currentTimeMillis()
        journal(
            buildJsonObject {
                put("ev", "request"); put("request", n); put("chars", chars); put("tools", tools.size)
                // GOLOS K31: what the model was offered (the compact list grows with more_tools).
                put("instructions_chars", instructions.length); put("tool_names", tools.joinToString(",") { it.name })
            },
        )
        val turn = try {
            inner.next(instructions, input, tools, onTextDelta)
        } catch (e: Exception) {
            journal(buildJsonObject { put("ev", "model_error"); put("request", n); put("ms", System.currentTimeMillis() - start); put("message", e.toString().take(300)) })
            throw e
        }
        journal(
            buildJsonObject {
                put("ev", "turn")
                put("request", n)
                put("ms", System.currentTimeMillis() - start)
                put("calls", JsonArray(turn.calls.map { c -> buildJsonObject { put("name", c.name); put("args", c.argumentsJson.take(500)) } }))
                turn.text?.let { put("text", it.take(1000)) }
                turn.usage?.let { put("in_tokens", it.inputTokens); put("out_tokens", it.outputTokens) }
            },
        )
        return turn
    }
}
