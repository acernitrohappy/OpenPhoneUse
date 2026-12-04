package com.phoneuse.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** GOLOS K37 (K2): the computer's address is taken only on the home network; the pairing code as typed. */
class PcAddressTest {
    private fun base(raw: String) = (PcAddress.parse(raw) as PcAddress.Parsed.Ok).base

    @Test fun homeNetworkAddressesAsTyped() {
        assertEquals("https://192.168.1.20:11500/", base("192.168.1.20"))
        assertEquals("https://192.168.1.20:11500/", base(" 192.168.1.20:11500 "))
        assertEquals("https://192.168.1.20:11600/", base("http://192.168.1.20:11600/v1/chat"))
        assertEquals("https://10.0.2.2:11500/", base("https://10.0.2.2:11500/"))
        assertEquals("https://172.20.0.5:11500/", base("172.20.0.5"))
        assertEquals("https://my-pc.local:11500/", base("My-PC.local"))
        assertEquals("https://desktop-7k2:11500/", base("DESKTOP-7K2"))
        assertEquals("https://localhost:11500/", base("localhost"))
        assertEquals("https://[fd00::5]:11500/", base("[fd00::5]:11500"))
        assertEquals("https://[fe80::1]:11500/", base("[fe80::1]"))
    }

    @Test fun publicAddressesAreRefusedByDefault() {
        for (raw in listOf("8.8.8.8", "93.184.216.34:11500", "172.32.0.1", "192.169.0.1", "100.64.0.1", "example.com", "my.pc.example.org", "[2001:db8::1]:11500", "0.0.0.0")) {
            assertEquals(raw, PcAddress.Parsed.Public, PcAddress.parse(raw))
        }
        assertTrue(PcAddress.parse("example.com", allowPublic = true) is PcAddress.Parsed.Ok)
    }

    @Test fun nonsenseIsInvalid() {
        for (raw in listOf("", "   ", "192.168.1.20:", "192.168.1.20:99999", "192.168.1.20:abc", "a b", "[fd00::5", "fd00::5", "https://")) {
            assertEquals(raw, PcAddress.Parsed.Invalid, PcAddress.parse(raw))
        }
    }

    @Test fun privateIsLoopbackPrivateOrLinkLocal() {
        for (ip in listOf("127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.0.1", "169.254.1.1", "::1", "fe80::1", "fd12:3456::1", "::ffff:192.168.1.2")) {
            assertTrue(ip, PcAddress.private(InetAddress.getByName(ip)))
        }
        for (ip in listOf("8.8.8.8", "172.15.0.1", "172.32.0.1", "100.64.0.1", "2001:4860::8888", "::ffff:8.8.8.8")) {
            assertFalse(ip, PcAddress.private(InetAddress.getByName(ip)))
        }
    }

    @Test fun theCodeAsTyped() {
        assertEquals("ABCDEFGHJKLMNPQRSTUV", PcAddress.code("abcd-efgh-jklm-npqr-stuv"))
        assertEquals("ABCDEFGHJKLMNPQRSTUV", PcAddress.code(" ABCD EFGH JKLM NPQR STUV "))
        assertNull(PcAddress.code("ABCD-EFGH-JKLM-NPQR"))
        assertNull("no O, I, 0 or 1 in a code", PcAddress.code("ABCD-EFGH-JKLM-NPQR-STU0"))
        assertNull(PcAddress.code("ABCD-EFGH-JKLM-NPQR-STUVW"))
        assertEquals("ABCD-EFGH-JKLM-NPQR-STUV", PcAddress.shownCode("ABCDEFGHJKLMNPQRSTUV"))
        assertEquals(32, PcAddress.CODE_ALPHABET.toSet().size)
        assertEquals("192.168.1.20:11500", PcAddress.shown("https://192.168.1.20:11500/"))
    }
}
