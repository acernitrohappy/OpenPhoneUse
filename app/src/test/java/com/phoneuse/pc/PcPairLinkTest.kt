package com.phoneuse.pc

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.ui.settings.PcBrainText
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * GOLOS K79: the pairing link of ГОЛОС ПК's QR code (golos-pc://pair?a=…&c=…&fp=…&v=1, pc/golos-bridge pair_link):
 * read from a scan, a tap or the clipboard; the fields fill from it; pairing from it requires the certificate it
 * names; a link from outside the app pairs only after the owner says yes.
 */
class PcPairLinkTest {
    private val code = "ABCDEFGHJKMNPQRSTUVW"
    private val fp = "3f".repeat(32)
    private val http = OkHttpClient()
    private val servers = mutableListOf<TestTls.Server>()

    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun tearDown() {
        Lang.choose(null)
        servers.forEach { it.close() }
    }

    private fun ok(raw: String): PcPairLink.Link {
        val p = PcPairLink.parse(raw)
        assertTrue("$raw -> $p", p is PcPairLink.Parsed.Ok)
        return (p as PcPairLink.Parsed.Ok).link
    }

    // ---- reading the link

    @Test fun theBridgesLinkWithSeveralAddresses() {
        // The very string test_golos_bridge.py test_link_format expects pair_link to make.
        val link = ok("golos-pc://pair?a=192.168.0.108:11500&a=172.24.0.1:11500&c=$code&fp=$fp&v=1")
        assertEquals(listOf("https://192.168.0.108:11500/", "https://172.24.0.1:11500/"), link.addresses.map { it.base })
        assertEquals(code, link.code)
        assertEquals(fp, link.pin)
        assertEquals("192.168.0.108:11500", link.shownAddress)
        // IPv6 in brackets, the default port, a repeated address once.
        val v6 = ok("golos-pc://pair?a=[fd00::5]:11500&a=10.0.0.7&a=10.0.0.7:11500&c=$code&fp=$fp&v=1")
        assertEquals(listOf("https://[fd00::5]:11500/", "https://10.0.0.7:11500/"), v6.addresses.map { it.base })
    }

    @Test fun asScannedTappedOrPasted() {
        val plain = "golos-pc://pair?a=192.168.0.108:11500&c=$code&fp=$fp&v=1"
        // Inside a messenger message, with the scheme in capitals, the code in lower case with dashes.
        assertEquals(code, ok("Ссылка для телефона: $plain\nне пересылать").code)
        assertEquals(code, ok("GOLOS-PC://PAIR?a=192.168.0.108:11500&c=abcd-efgh-jkmn-pqrs-tuvw&fp=${fp.uppercase()}&v=1").code)
        assertEquals(fp, ok("GOLOS-PC://pair?a=192.168.0.108:11500&c=$code&fp=${fp.uppercase()}&v=1").pin)
        // Percent-escaped by an app, "&amp;" kept by a web page, a slash after the host, an unknown parameter.
        assertEquals("https://192.168.0.108:11500/", ok("golos-pc://pair?a=192.168.0.108%3A11500&c=$code&fp=$fp&v=1").addresses.single().base)
        assertEquals(code, ok("golos-pc://pair?a=192.168.0.108:11500&amp;c=$code&amp;fp=$fp&amp;v=1").code)
        assertEquals(code, ok("golos-pc://pair/?a=192.168.0.108:11500&c=$code&fp=$fp&v=1&name=desk").code)
    }

    @Test fun aWrongFingerprintCodeOrVersionIsRefused() {
        val a = "a=192.168.0.108:11500"
        assertEquals(PcPairLink.Parsed.BadFingerprint, PcPairLink.parse("golos-pc://pair?$a&c=$code&fp=${"3f".repeat(31)}&v=1"))
        assertEquals(PcPairLink.Parsed.BadFingerprint, PcPairLink.parse("golos-pc://pair?$a&c=$code&fp=${"zz".repeat(32)}&v=1"))
        assertEquals(PcPairLink.Parsed.BadFingerprint, PcPairLink.parse("golos-pc://pair?$a&c=$code&v=1"))
        assertEquals(PcPairLink.Parsed.BadCode, PcPairLink.parse("golos-pc://pair?$a&c=ABCD&fp=$fp&v=1"))
        assertEquals(PcPairLink.Parsed.BadCode, PcPairLink.parse("golos-pc://pair?$a&c=IOIOIOIOIOIOIOIOIOIO&fp=$fp&v=1"))
        assertEquals(PcPairLink.Parsed.BadCode, PcPairLink.parse("golos-pc://pair?$a&fp=$fp&v=1"))
        assertEquals(PcPairLink.Parsed.Unsupported, PcPairLink.parse("golos-pc://pair?$a&c=$code&fp=$fp&v=2"))
        assertEquals(PcPairLink.Parsed.Unsupported, PcPairLink.parse("golos-pc://pair?$a&c=$code&fp=$fp"))
        // Two codes or two fingerprints: not the bridge's link.
        assertEquals(PcPairLink.Parsed.NotALink, PcPairLink.parse("golos-pc://pair?$a&c=$code&c=ZZZZZZZZZZZZZZZZZZZZ&fp=$fp&v=1"))
        assertEquals(PcPairLink.Parsed.NotALink, PcPairLink.parse("golos-pc://pair?$a&c=$code&fp=$fp&fp=${"ab".repeat(32)}&v=1"))
    }

    @Test fun addressesOnlyOnTheHomeNetwork() {
        val tail = "c=$code&fp=$fp&v=1"
        assertEquals(PcPairLink.Parsed.NoAddress, PcPairLink.parse("golos-pc://pair?$tail"))
        assertEquals(PcPairLink.Parsed.PublicAddress, PcPairLink.parse("golos-pc://pair?a=8.8.8.8:11500&$tail"))
        // One public address among home ones: the whole link is refused, not just that address.
        assertEquals(PcPairLink.Parsed.PublicAddress, PcPairLink.parse("golos-pc://pair?a=192.168.0.108:11500&a=evil.example.com&$tail"))
        assertEquals(PcPairLink.Parsed.BadAddress, PcPairLink.parse("golos-pc://pair?a=192.168.0.108:99999&$tail"))
        assertEquals(PcPairLink.Parsed.BadAddress, PcPairLink.parse("golos-pc://pair?a=192.168.0.108:11500/v1/chat&$tail"))
        assertEquals(PcPairLink.Parsed.BadAddress, PcPairLink.parse("golos-pc://pair?a=user@192.168.0.108&$tail"))
        val many = (1..9).joinToString("&") { "a=192.168.0.$it:11500" }
        assertEquals(PcPairLink.Parsed.BadAddress, PcPairLink.parse("golos-pc://pair?$many&$tail"))
    }

    @Test fun garbageIsNotALink() {
        for (raw in listOf(
            null, "", "   ", "hello", "https://192.168.0.108:11500/?c=$code", "golos-pc://", "golos-pc://pair",
            "golos-pc://other?a=192.168.0.108&c=$code&fp=$fp&v=1", "golos-pc:pair?c=$code",
            "golos-pc://pair?a=192.168.0.108&c=$code&fp=$fp&v=1%", "golos-pc://pair?a=192.168.0.108&c=$code&fp=$fp&v=%0a1",
            "golos-pc://pair?" + "x".repeat(2000),
        )) {
            assertEquals(raw.toString(), PcPairLink.Parsed.NotALink, PcPairLink.parse(raw))
        }
        // Broken escapes inside a value, non-ASCII: never half-read.
        assertEquals(PcPairLink.Parsed.NotALink, PcPairLink.parse("golos-pc://pair?a=192.168.0.108&c=ABCDEFGHJKMNPQRSTUVW%G1&fp=$fp&v=1"))
        assertEquals(PcPairLink.Parsed.NotALink, PcPairLink.parse("golos-pc://pair?a=192.168.0.108&c=ПРИВЕТ&fp=$fp&v=1"))
    }

    @Test fun theLinkNeverShowsItsCode() {
        val link = ok("golos-pc://pair?a=192.168.0.108:11500&c=$code&fp=$fp&v=1")
        assertFalse(link.toString().contains(code))
        assertFalse(PcPairLink.Parsed.Ok(link).toString().contains(code))
    }

    // ---- the screen's fields and texts

    @Test fun theFieldsFillFromTheLink() {
        val link = ok("golos-pc://pair?a=192.168.0.108:11500&a=172.24.0.1:11500&c=$code&fp=$fp&v=1")
        assertEquals(PcPairLink.Fields("192.168.0.108:11500", "ABCD-EFGH-JKMN-PQRS-TUVW"), PcPairLink.fields(link))
        // What the fields hold pairs the same way typing it would.
        val f = PcPairLink.fields(link)
        assertEquals(link.addresses.first(), PcAddress.parse(f.address))
        assertEquals(link.code, PcAddress.code(f.code))
    }

    @Test fun theScreenSaysWhyALinkWasNotTaken() {
        assertEquals("Это не строка спаривания Lucirion Voice PC (она начинается с golos-pc://pair)", PcBrainText.link(PcPairLink.Parsed.NotALink))
        assertEquals("В ссылке нет верного отпечатка сертификата", PcBrainText.link(PcPairLink.Parsed.BadFingerprint))
        assertTrue(PcBrainText.link(PcPairLink.Parsed.PublicAddress).startsWith("Это не адрес домашней сети"))
        assertEquals("Подключаюсь к 192.168.0.108:11500…", PcBrainText.link(PcPairLink.parse("golos-pc://pair?a=192.168.0.108:11500&c=$code&fp=$fp&v=1")))
        assertEquals("Никому не показывайте QR-код и ссылку: в них код спаривания.", PcBrainText.QR_SECRET)
        assertTrue(PcBrainText.pair(PcPairResult.WrongCertificate).startsWith("Не подключено: по этому адресу отвечает не тот компьютер"))
    }

    // ---- a link from outside the app

    @Test fun aLinkFromOutsidePairsOnlyAfterTheOwnerSaysYes() {
        val gate = PcPairLinkGate("golos-pc://pair?a=192.168.0.108:11500&c=$code&fp=$fp&v=1")
        val pending = gate.pending
        assertEquals("192.168.0.108:11500", pending?.shownAddress)
        // Answering yes hands the link over once; a second tap gets nothing.
        assertEquals(pending, gate.confirm())
        assertNull(gate.confirm())
        assertNull(gate.pending)

        val declined = PcPairLinkGate("golos-pc://pair?a=192.168.0.108:11500&c=$code&fp=$fp&v=1")
        declined.decline()
        assertNull(declined.confirm())

        val bad = PcPairLinkGate("golos-pc://pair?a=8.8.8.8&c=$code&fp=$fp&v=1")
        assertNull(bad.pending)
        assertNull(bad.confirm())
        assertEquals(PcPairLink.Parsed.PublicAddress, bad.parsed)
    }

    @Test fun theManifestOpensTheLinkInTheConfirmationOnlyAndAsksForTheCameraNotAtInstall() {
        val android = "http://schemas.android.com/apk/res/android"
        val file = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file).documentElement
        fun Element.all(tag: String): List<Element> = getElementsByTagName(tag).let { n -> (0 until n.length).map { n.item(it) as Element } }
        val withScheme = doc.all("activity").filter { a -> a.all("data").any { it.getAttributeNS(android, "scheme") == "golos-pc" } }
        assertEquals(listOf(".ui.settings.PcPairLinkActivity"), withScheme.map { it.getAttributeNS(android, "name") })
        val data = withScheme.single().all("data").single()
        assertEquals("pair", data.getAttributeNS(android, "host"))
        assertTrue("android.permission.CAMERA" in doc.all("uses-permission").map { it.getAttributeNS(android, "name") })
        val features = doc.all("uses-feature").associate { it.getAttributeNS(android, "name") to it.getAttributeNS(android, "required") }
        for (f in listOf("android.hardware.camera", "android.hardware.camera.autofocus", "android.hardware.camera.any")) {
            assertEquals("a phone without a camera still installs GOLOS: $f", "false", features[f])
        }
        // The activity pairs nothing by itself: it goes through the gate.
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val activity = File(src, "com/phoneuse/ui/settings/PcPairLinkActivity.kt").readText()
        assertTrue(activity.contains("PcPairLinkGate(intent?.dataString)"))
        assertTrue(activity.contains("gate.confirm() ?: return@PuButton"))
        assertFalse("no logging of the link", Regex("""\bLog\.[a-z]\(""").containsMatchIn(activity))
        val scanner = File(src, "com/phoneuse/ui/settings/QrScanner.kt").readText()
        assertFalse(Regex("""\bLog\.[a-z]\(""").containsMatchIn(scanner))
        assertFalse(Regex("""\bLog\.[a-z]\(""").containsMatchIn(File(src, "com/phoneuse/pc/PcPairLink.kt").readText()))
    }

    // ---- pairing from the link

    private fun bridge(id: TestTls.Identity): TestTls.Server = TestTls.Server(id) { req ->
        when {
            req.method == "POST" && req.path == "/golos/pair" -> {
                val nonce = Json.parseToJsonElement(req.body).jsonObject["nonce"]!!.jsonPrimitive.content
                TestTls.Resp(200, """{"golos":"pc","proof":"${PcLink.proof(code, nonce, id.fingerprint)}","model":"qwen3:8b"}""")
            }
            req.headers["authorization"] != "Bearer $code" -> TestTls.Resp(401, "{}")
            req.path == "/golos/health" -> TestTls.Resp(200, """{"ok":true,"ollama":"0.13.0","models":["qwen3:8b"],"model":"qwen3:8b"}""")
            else -> TestTls.Resp(404, "{}")
        }
    }.also { servers += it }

    @Test fun theLinkPairsWithTheCertificateItNames() = runBlocking {
        val id = TestTls.identity()
        val server = bridge(id)
        val r = PcLink(http).pair(ok("golos-pc://pair?a=${server.address}&c=$code&fp=${id.fingerprint}&v=1"))
        assertTrue(r.toString(), r is PcPairResult.Paired)
        assertEquals(id.fingerprint, (r as PcPairResult.Paired).pairing.pin)
        assertEquals(code, r.pairing.code)
    }

    @Test fun anotherCertificateThanTheQrCodesGetsNoCode() = runBlocking {
        // The computer knows the code and proves it, but its certificate is not the one in the QR code: a stand-in.
        val server = bridge(TestTls.identity())
        val r = PcLink(http).pair(ok("golos-pc://pair?a=${server.address}&c=$code&fp=$fp&v=1"))
        assertEquals(PcPairResult.WrongCertificate, r)
        assertTrue("the code never went there", server.requests.none { it.headers.containsKey("authorization") || it.body.contains(code) })
    }

    @Test fun theAddressesAreTriedInTurn() = runBlocking {
        val id = TestTls.identity()
        val off = bridge(id)
        val offAddress = off.address
        off.close()
        val on = bridge(id)
        val r = PcLink(http).pair(ok("golos-pc://pair?a=$offAddress&a=${on.address}&c=$code&fp=${id.fingerprint}&v=1"))
        assertTrue(r.toString(), r is PcPairResult.Paired)
        assertEquals("https://${on.address}/", (r as PcPairResult.Paired).pairing.base)
        // None answers: no answer; one shows another certificate: that is what the owner is told.
        val stand = bridge(TestTls.identity())
        val r2 = PcLink(http).pair(ok("golos-pc://pair?a=$offAddress&a=${stand.address}&c=$code&fp=${id.fingerprint}&v=1"))
        assertEquals(PcPairResult.WrongCertificate, r2)
        assertTrue(PcLink(http).pair(ok("golos-pc://pair?a=$offAddress&c=$code&fp=${id.fingerprint}&v=1")) is PcPairResult.Unreachable)
    }
}
