package com.phoneuse.pc

import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelException
import com.phoneuse.model.ModelOptions
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

/**
 * GOLOS K37 (K2): the phone's client of golos-bridge against a stand-in bridge with its own certificate: pairing
 * proves the code over the certificate seen, every later connection must show that certificate, the code goes only
 * as a Bearer header, and nothing leaves the home network.
 */
class PcLinkTest {
    private val code = "ABCDEFGHJKLMNPQRSTUV"
    private val http = OkHttpClient()
    private val servers = mutableListOf<TestTls.Server>()

    @After fun tearDown() = servers.forEach { it.close() }

    /** A bridge that knows [knows] (the code) and answers like golos_bridge.py. */
    private fun bridge(id: TestTls.Identity, knows: String = code, chat: String? = null): TestTls.Server = TestTls.Server(id) { req ->
        val authed = req.headers["authorization"] == "Bearer $knows"
        when {
            req.method == "POST" && req.path == "/golos/pair" -> {
                val nonce = Json.parseToJsonElement(req.body).jsonObject["nonce"]!!.jsonPrimitive.content
                TestTls.Resp(200, """{"golos":"pc","proof":"${PcLink.proof(knows, nonce, id.fingerprint)}","model":"qwen3:8b"}""")
            }
            !authed -> TestTls.Resp(401, """{"error":"wrong or missing pairing code"}""")
            req.path == "/golos/health" -> TestTls.Resp(200, """{"ok":true,"ollama":"0.13.0","models":["qwen3:8b","qwen2.5:7b"],"model":"qwen3:8b"}""")
            req.path == "/v1/chat/completions" && chat != null -> TestTls.Resp(200, chat, "text/event-stream")
            else -> TestTls.Resp(404, "{}")
        }
    }.also { servers += it }

    private fun ok(server: TestTls.Server) = PcAddress.parse(server.address) as PcAddress.Parsed.Ok

    @Test fun pairingPinsTheCertificateTheProofNamed() = runBlocking {
        val id = TestTls.identity()
        val server = bridge(id)
        val r = PcLink(http).pair(ok(server), "abcd-efgh-jklm-npqr-stuv")
        assertTrue(r.toString(), r is PcPairResult.Paired)
        val p = (r as PcPairResult.Paired).pairing
        assertEquals(id.fingerprint, p.pin)
        assertEquals(code, p.code)
        assertEquals("qwen3:8b", p.model)
        assertEquals(listOf("qwen3:8b", "qwen2.5:7b"), p.models)
        assertEquals("https://127.0.0.1:${server.port}/", p.base)
        // The pairing request itself carries no code; the health check after it does, as a header.
        val pairReq = server.requests.first { it.path == "/golos/pair" }
        assertNull(pairReq.headers["authorization"])
        assertFalse(pairReq.body.contains(code))
        assertEquals("Bearer $code", server.requests.first { it.path == "/golos/health" }.headers["authorization"])
        assertTrue(server.requests.none { it.path.contains(code) })
    }

    @Test fun aBridgeWithoutTheCodeIsRefused() = runBlocking {
        val server = bridge(TestTls.identity(), knows = "ZZZZZZZZZZZZZZZZZZZZ")
        assertEquals(PcPairResult.WrongCode, PcLink(http).pair(ok(server), code))
        assertTrue("no request with the code after a failed proof", server.requests.none { it.headers.containsKey("authorization") })
    }

    @Test fun aStandInRelayingTheRealProofIsRefused() = runBlocking {
        // The stand-in knows nothing but relays the real bridge's answer: that proof names the real certificate.
        val real = TestTls.identity()
        val fake = TestTls.identity()
        val relay = TestTls.Server(fake) { req ->
            val nonce = Json.parseToJsonElement(req.body).jsonObject["nonce"]!!.jsonPrimitive.content
            TestTls.Resp(200, """{"proof":"${PcLink.proof(code, nonce, real.fingerprint)}","model":"x"}""")
        }.also { servers += it }
        assertEquals(PcPairResult.WrongCode, PcLink(http).pair(ok(relay), code))
    }

    @Test fun aTypoInTheCodeIsCaughtBeforeAnyRequest() = runBlocking {
        val server = bridge(TestTls.identity())
        assertEquals(PcPairResult.BadCode, PcLink(http).pair(ok(server), "ABCD-EFGH"))
        assertEquals(PcPairResult.BadCode, PcLink(http).pair(ok(server), "IOIO-IOIO-IOIO-IOIO-IOIO"))
        assertEquals(0, server.handshakes.get())
    }

    @Test fun aComputerThatIsOffIsUnreachable() = runBlocking {
        val server = bridge(TestTls.identity())
        val address = ok(server)
        server.close()
        assertTrue(PcLink(http).pair(address, code) is PcPairResult.Unreachable)
        val p = PcPairing(address.base, code, "ab".repeat(32), "qwen3:8b")
        assertFalse(PcLink(http).reachable(p, 1))
    }

    @Test fun anotherCertificateAtThePairedAddressGetsNothing() = runBlocking {
        val paired = TestTls.identity()
        val other = bridge(TestTls.identity())
        val p = PcPairing("https://${other.address}/", code, paired.fingerprint, "qwen3:8b")
        assertNull(PcLink(http).health(p))
        assertFalse(PcLink(http).reachable(p))
        assertTrue("the code never went to the other certificate", other.requests.isEmpty())
        try {
            PcLink(http).client(p, ModelOptions("ignored", fast = false, effort = "low")).next("s", listOf(InputItem.UserText("hi")), emptyList()) {}
            fail("a request reached a computer with another certificate")
        } catch (e: ModelException) {
            assertTrue(other.requests.isEmpty())
        }
    }

    @Test fun theAgentsClientGoesThroughThePinnedBridgeWithTheCode() = runBlocking {
        val id = TestTls.identity()
        val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"Готово\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
        val server = bridge(id, chat = sse)
        val p = PcPairing("https://${server.address}/", code, id.fingerprint, "qwen2.5:7b")
        val turn = PcLink(http).client(p, ModelOptions("phone-model", fast = false, effort = "low")).next("s", listOf(InputItem.UserText("hi")), emptyList()) {}
        assertEquals("Готово", turn.text)
        val req = server.requests.single { it.path == "/v1/chat/completions" }
        assertEquals("Bearer $code", req.headers["authorization"])
        val body = Json.parseToJsonElement(req.body).jsonObject
        assertEquals("the computer's model, not the phone's", "qwen2.5:7b", body["model"]!!.jsonPrimitive.content)
        assertNotNull("a bounded answer (K34)", body["max_tokens"])
        assertTrue(PcLink(http).reachable(p))
    }

    @Test fun aChangedCodeOnTheComputerIs401() = runBlocking {
        val id = TestTls.identity()
        val server = bridge(id, knows = "ZZZZZZZZZZZZZZZZZZZZ")
        val p = PcPairing("https://${server.address}/", code, id.fingerprint, "qwen3:8b")
        assertNull(PcLink(http).health(p))
        val check = PcLink(http).check(p)
        assertTrue(check.reachable)
        assertTrue(check.wrongCode)
    }

    @Test fun publicAddressesAreNeverDialled() {
        for (host in listOf("8.8.8.8", "1.1.1.1", "2001:4860:4860::8888")) {
            try {
                LanDns.lookup(host)
                fail("$host resolved")
            } catch (e: UnknownHostException) {
                // refused before any connection
            }
        }
        assertEquals(1, LanDns.lookup("127.0.0.1").size)
        assertEquals(1, LanDns.lookup("192.168.1.20").size)
        // Through the pinned client: no connection is even tried.
        val c = PcLink.pinned(http, "ab".repeat(32))
        try {
            c.newCall(Request.Builder().url("https://8.8.8.8:11500/golos/health").build()).execute().close()
            fail("a public address was dialled")
        } catch (e: IOException) {
            assertTrue(e is UnknownHostException)
        }
    }

    @Test fun proofMatchesTheBridgesVector() {
        // Same vector as pc/golos-bridge/test_golos_bridge.py test_pairing_vector_matches_the_app.
        val v = "94874c9f6c7a65b29103627d07b53ec1922e1c6367f16722cdaa6955f4ce80a2"
        assertEquals(v, PcLink.proof("ABCDEFGHJKLMNPQRSTUV", "nonce0123456789abcdef", "ab".repeat(32)))
        assertEquals(v, PcLink.proof("ABCDEFGHJKLMNPQRSTUV", "nonce0123456789abcdef", "AB".repeat(32)))
    }
}
