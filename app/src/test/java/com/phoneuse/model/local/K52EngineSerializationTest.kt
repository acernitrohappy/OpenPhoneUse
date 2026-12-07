package com.phoneuse.model.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * GOLOS K52 (three CRASH_NATIVE in libart.so during local tasks): a stopped turn (Stop, a screen that changed while the
 * model thought, a time limit) must not close the conversation or the engine, or open another conversation, while the
 * engine's decode still runs on its own thread. A fake engine whose «native» decode ends only when the test says so.
 */
class K52EngineSerializationTest {
    /** One conversation's decode, which goes on after a cancel until [finish]. */
    private class NativeLike(private val log: MutableList<String>) : LocalEngine {
        override val supportsImages = false
        val decoding = CompletableDeferred<Unit>()
        @Volatile var running = false
        @Volatile var closedWhileRunning = false
        var opens = 0

        fun finish() {
            log += "decode-end"
            running = false
            decoding.complete(Unit)
        }

        override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession {
            if (running) closedWhileRunning = true // a second conversation under a running decode
            opens++
            log += "open"
            return object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply {
                    if (decoding.isCompleted) return LocalReply("ok", emptyList(), "stop")
                    running = true
                    log += "decode-start"
                    try {
                        decoding.await()
                    } catch (e: CancellationException) {
                        log += "cancel-asked" // the engine was asked to stop; its thread ends the decode later
                        throw e
                    }
                    return LocalReply("ok", emptyList(), "stop")
                }

                override suspend fun awaitIdle(timeoutMs: Long): Boolean {
                    if (!running) return true
                    return kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { decoding.await(); true } ?: false
                }

                override fun close() {
                    if (running) closedWhileRunning = true
                    log += "close"
                }
            }
        }

        override fun close() {
            if (running) closedWhileRunning = true
            log += "engine-close"
        }
    }

    private fun request(text: String) = LocalPrompt.Request("system", emptyList(), emptyList(), LocalMessage.User(text))

    @Test fun aStoppedTurnIsClosedOnlyAfterTheDecodeEnded() = runBlocking {
        val log = Collections.synchronizedList(ArrayList<String>())
        val engine = NativeLike(log)
        val runtime = LocalRuntime(Mutex()) { engine }
        val turn = launch(Dispatchers.Default) { runtime.run({ request("first") }) {} }
        while (!engine.running) delay(5)
        turn.cancel()
        // The unload (the S5 «на процессоре» run frees the app's engine) and the next turn wait for the decode.
        val unload = launch(Dispatchers.Default) { runtime.unload() }
        delay(200)
        assertFalse("closed under the decode: $log", log.contains("close") || log.contains("engine-close"))
        assertTrue(unload.isActive)
        engine.finish()
        withTimeout(5_000) { unload.join() }
        assertFalse(engine.closedWhileRunning)
        assertEquals(listOf("open", "decode-start", "cancel-asked", "decode-end", "close", "engine-close"), log.toList())
    }

    @Test fun theNextTurnWaitsForAStoppedDecodeBeforeItOpensAConversation() = runBlocking {
        val log = Collections.synchronizedList(ArrayList<String>())
        val engine = NativeLike(log)
        val runtime = LocalRuntime(Mutex()) { engine }
        val first = launch(Dispatchers.Default) { runtime.run({ request("first") }) {} }
        while (!engine.running) delay(5)
        first.cancel()
        val next = async(Dispatchers.Default) { runtime.run({ request("second") }) {} }
        delay(200)
        assertEquals(1, engine.opens)
        assertTrue(next.isActive)
        engine.finish()
        assertEquals("ok", withTimeout(5_000) { next.await() }.text)
        assertFalse(engine.closedWhileRunning)
        assertEquals(listOf("open", "decode-start", "cancel-asked", "decode-end", "close", "open"), log.toList())
    }

    @Test fun twoRuntimesShareTheProcessLock() = runBlocking {
        // The app's runtime and S5's own one (LocalModel.separate) never run the engine at once.
        val log = Collections.synchronizedList(ArrayList<String>())
        val a = NativeLike(log)
        val b = NativeLike(log)
        val lock = Mutex()
        val ra = LocalRuntime(lock) { a }
        val rb = LocalRuntime(lock) { b }
        val one = launch(Dispatchers.Default) { ra.run({ request("a") }) {} }
        while (!a.running) delay(5)
        val two = launch(Dispatchers.Default) { rb.run({ request("b") }) {} }
        delay(200)
        assertEquals(0, b.opens)
        a.finish()
        one.join()
        while (!b.running) delay(5)
        b.finish()
        two.join()
        assertEquals(1, b.opens)
    }
}
