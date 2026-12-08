package com.phoneuse.model.local

import com.phoneuse.crash.EngineVerdict
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors

/**
 * GOLOS K72 «Падение GPU без зрения и ANR» (realme RMX3851, 2026-12-08: 00:56 CRASH_NATIVE on the GPU without vision,
 * libc.so SIGABRT, and 00:57 an ANR), on fake engines: a close during a decode waits for it (or for its stop); two engines
 * are never in memory at once; an exact match without room in the window opens a new conversation instead of going on;
 * the engine's blocking work never runs on the caller's thread; the safe mode once after a crash without vision.
 */
class K72EngineSafetyTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    /** A decode that runs until [finish]; logs what happens and whether anything was closed or opened under it. */
    private class Fake(private val name: String, private val log: MutableList<String>, private val room: Int? = null) : LocalEngine {
        override val supportsImages = false
        @Volatile var running = false
        @Volatile var underDecode = false
        @Volatile var hold = false
        private var gate = CompletableDeferred<Unit>()
        var opens = 0
        val threads = Collections.synchronizedList(ArrayList<String>())

        fun finish() {
            log += "$name:decode-end"
            running = false
            gate.complete(Unit)
        }

        override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession {
            if (running) underDecode = true
            threads += Thread.currentThread().name
            opens++
            log += "$name:open"
            return object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply {
                    if (hold) {
                        running = true
                        log += "$name:decode-start"
                        try {
                            gate.await()
                        } catch (e: CancellationException) {
                            log += "$name:stop-asked"
                            throw e
                        }
                    }
                    return LocalReply("", listOf(LocalCall("tap", """{"index":$opens}""")), "stop")
                }

                override suspend fun awaitIdle(timeoutMs: Long): Boolean {
                    if (!running) return true
                    return kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { gate.await(); true } ?: false
                }

                override fun room(): Int? = room

                override fun close() {
                    if (running) underDecode = true
                    threads += Thread.currentThread().name
                    log += "$name:close"
                }
            }
        }

        override fun close() {
            if (running) underDecode = true
            threads += Thread.currentThread().name
            log += "$name:engine-close"
        }
    }

    private fun request(text: String) = LocalPrompt.Request("system", emptyList(), emptyList(), LocalMessage.User(text))

    // ---- close during a decode ----------------------------------------------------------------------------------------

    @Test fun aCloseDuringADecodeWaitsForItsStop() = runBlocking {
        val log = Collections.synchronizedList(ArrayList<String>())
        val engine = Fake("a", log).apply { hold = true }
        val runtime = LocalRuntime(Mutex()) { engine }
        val turn = launch(Dispatchers.Default) { runtime.run({ request("task") }) {} }
        while (!engine.running) delay(5)
        // «Стоп» (K66 too: the conversation's stop cancels the task) and at once an unload (Settings, S5/S8).
        turn.cancel()
        val unload = launch(Dispatchers.Default) { runtime.unload() }
        delay(200)
        assertFalse("closed under the decode: $log", log.any { it.endsWith("close") })
        assertTrue(unload.isActive)
        engine.finish()
        withTimeout(5_000) { unload.join() }
        assertFalse(engine.underDecode)
        assertEquals(listOf("a:open", "a:decode-start", "a:stop-asked", "a:decode-end", "a:close", "a:engine-close"), log.toList())
    }

    // ---- one engine in memory -------------------------------------------------------------------------------------------

    @Test fun twoEnginesAreNeverLoadedAtOnce() = runBlocking {
        val log = Collections.synchronizedList(ArrayList<String>())
        val lock = Mutex()
        val a = Fake("app", log)
        val b = Fake("s8", log)
        val app = LocalRuntime(lock) { log += "app:load"; a }
        val s8 = LocalRuntime(lock) { log += "s8:load"; b }
        app.run({ request("task") }) {}
        // S8's own engine loads: the app's is freed first (before K72 both stayed in memory when a task reloaded it).
        s8.run({ request("probe") }) {}
        // A task during S8: the app's runtime loads again, and S8's engine is freed first.
        app.run({ request("task 2") }) {}
        assertEquals(
            listOf("app:load", "app:open", "app:close", "app:engine-close", "s8:load", "s8:open", "s8:close", "s8:engine-close", "app:load", "app:open"),
            log.toList(),
        )
        // A runtime on another lock is not touched (it is not one of the process's engines).
        val other = LocalRuntime(Mutex()) { Fake("other", log) }
        other.run({ request("x") }) {}
        app.run({ request("task 3") }) {}
        assertFalse(log.contains("other:engine-close"))
    }

    @Test fun theProcessSlotHoldsOneEngine() {
        val slot = EngineSlot()
        val first = Any()
        val second = Any()
        assertTrue(slot.acquire(first, 0))
        assertTrue(slot.acquire(first, 0))
        val started = System.currentTimeMillis()
        assertFalse(slot.acquire(second, 150))
        assertTrue(System.currentTimeMillis() - started >= 140)
        // The holder before gives it back (its engine closed natively): the waiting load goes on.
        val waiting = Executors.newSingleThreadExecutor().submit<Boolean> { slot.acquire(second, 5_000) }
        Thread.sleep(100)
        slot.release(Any()) // not the holder: nothing
        assertFalse(waiting.isDone)
        slot.release(first)
        assertTrue(waiting.get())
        assertTrue(slot.held)
        slot.release(second)
        assertFalse(slot.held)
    }

    // ---- the window ------------------------------------------------------------------------------------------------------

    /** Steps whose history the open conversation already holds exactly (the case before K62, the default). */
    private fun exactSteps(room: Int?, steps: Int, safe: Boolean = false): Pair<Fake, LocalRuntime> = runBlocking {
        val engine = Fake("e", Collections.synchronizedList(ArrayList()), room)
        val runtime = LocalRuntime(Mutex(), safe = { safe }) { engine }
        val client = LocalModelClient(runtime, images = false)
        val input = arrayListOf<InputItem>(InputItem.UserText("Открой настройки"))
        repeat(steps) { i ->
            val turn = client.next("system", input, emptyList())
            input += turn.calls
            input += InputItem.FunctionOutput(turn.calls.single().callId, "OK: tapped\n\n# Screen\n[1] Button \"Шаг $i\"")
        }
        engine to runtime
    }

    @Test fun anExactMatchWithoutRoomOpensANewConversation() {
        // Room enough: one conversation for all the steps (only the new message is sent).
        val (roomy, r1) = exactSteps(room = 8_000, steps = 4)
        assertEquals(1, roomy.opens)
        assertEquals(0, r1.noRoomReopens)
        // Unknown room (an engine that does not tell) counts as room, as before.
        assertEquals(1, exactSteps(room = null, steps = 4).first.opens)
        // The window is nearly full (the model's thinking and markup the agent does not count): every step opens anew
        // with the agent's budgeted history instead of going on past EngineConfig.maxNumTokens.
        val (full, r2) = exactSteps(room = LocalRuntime.SHRUNK_RESERVE_TOKENS, steps = 4)
        assertEquals(4, full.opens)
        assertEquals(3, r2.noRoomReopens)
    }

    // ---- not on the caller's thread ------------------------------------------------------------------------------------

    @Test fun theEnginesBlockingWorkRunsOffTheCallersThread() = runBlocking {
        val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "k72-native") }
        val io = pool.asCoroutineDispatcher()
        try {
            val log = Collections.synchronizedList(ArrayList<String>())
            val engine = Fake("e", log)
            var loadedOn = ""
            val runtime = LocalRuntime(Mutex(), io = io) { loadedOn = Thread.currentThread().name; engine }
            val caller = Thread.currentThread().name
            runtime.run({ request("task") }) {}
            runtime.unload()
            // Coroutine debug mode (CI) appends " @coroutine#N" to the thread name.
            assertEquals("k72-native", loadedOn.substringBefore(" @"))
            assertNotEquals(caller, loadedOn)
            // open, the conversation's close and the engine's close: all on the native thread.
            assertEquals(listOf("k72-native", "k72-native", "k72-native"), engine.threads.toList().map { it.substringBefore(" @") })
        } finally {
            io.close()
        }
    }

    // ---- the safe mode -----------------------------------------------------------------------------------------------

    @Test fun theSafeModeGoesOnInNoConversation() {
        val (normal, _) = exactSteps(room = 8_000, steps = 4)
        val (safe, _) = exactSteps(room = 8_000, steps = 4, safe = true)
        assertEquals(1, normal.opens)
        assertEquals(4, safe.opens)
    }

    @Test fun theSafeModeIsDueOnceAndToldWithoutTheCpu() {
        val dir = Files.createTempDirectory("k72").toFile().apply { deleteOnExit() }
        val files = LocalModelFiles(dir)
        assertFalse(files.takeSafeMode())
        files.setSafeMode()
        assertTrue(LocalModelFiles(dir).takeSafeMode())
        // Once: the next task runs as the settings say.
        assertFalse(LocalModelFiles(dir).takeSafeMode())
        assertTrue(
            LocalAccel.safeModeText,
            LocalAccel.safeModeText.startsWith("Прошлый запуск модели упал — включил безопасный режим") &&
                LocalAccel.safeModeText.contains("на процессор сам не переключаю"),
        )
        // The accelerator's protection is K52's (the GPU without vision, never the CPU), whatever the safe mode.
        files.saveAccel(LocalAccel.after(LocalAccel.after(LocalAccel.State(), EngineVerdict.GPU_CRASH), EngineVerdict.GPU_CRASH))
        files.setSafeMode()
        assertEquals(listOf(LocalAccel.Attempt(gpu = true, vision = false)), LocalAccel.attempts(files.accel()))
        assertFalse(LocalAccel.onCpu(files.accel()))
        assertTrue(files.takeSafeMode())
    }

    @Test fun theSafeTaskHasNoShortRepliesAndNoReuse() {
        // The app's client: short replies and the K62 reuse are read through the safe mode (LocalModel's wiring).
        val src = java.io.File(sourceDir(), "com/phoneuse/model/local/LocalModel.kt").readText()
        assertTrue(src.contains("short = { shortReplies && !safeTask }"))
        assertTrue(src.contains("LocalRuntime(reuseShrunk = { reuseContext && !safeTask }, safe = { safeTask })"))
        val runner = java.io.File(sourceDir(), "com/phoneuse/app/AgentRunner.kt").readText()
        assertTrue(runner.contains("LocalModel.beginTask(context)"))
        assertTrue(runner.contains("LocalModel.endTask()"))
    }

    private fun sourceDir(): java.io.File = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }

    @Test fun aSecondConversationNeverStartsUnderARunningDecode() = runBlocking {
        val log = Collections.synchronizedList(ArrayList<String>())
        val engine = Fake("a", log).apply { hold = true }
        val runtime = LocalRuntime(Mutex()) { engine }
        val first = launch(Dispatchers.Default) { runtime.run({ request("first") }) {} }
        while (!engine.running) delay(5)
        first.cancel()
        val next = async(Dispatchers.Default) { runtime.run({ request("second") }) {} }
        delay(200)
        assertEquals(1, engine.opens)
        engine.finish()
        withTimeout(5_000) { next.await() }
        assertEquals(2, engine.opens)
        assertFalse(engine.underDecode)
    }
}
