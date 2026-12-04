package com.phoneuse.pc

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread

/**
 * GOLOS K37 tests: a stand-in golos-bridge. A self-signed RSA certificate made at test time with the JDK alone (the
 * same DER as pc/golos-bridge/golos_bridge.py builds, no key in the repository), and a one-request-per-connection
 * HTTPS server on 127.0.0.1.
 */
object TestTls {
    class Identity(val keys: KeyPair, val cert: X509Certificate) {
        val fingerprint: String get() = PcLink.fingerprint(cert)

        fun serverContext(): SSLContext {
            val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
            ks.setKeyEntry("k", keys.private, PASS, arrayOf(cert))
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, PASS) }
            return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        }
    }

    private val PASS = "test".toCharArray()

    fun identity(name: String = "GOLOS PC"): Identity {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pub = keys.public as RSAPublicKey
        val alg = seq(oid("1.2.840.113549.1.1.11"), byteArrayOf(5, 0))
        val rdn = seq(tlv(0x31, seq(oid("2.5.4.3"), tlv(0x0C, name.toByteArray()))))
        val spki = seq(seq(oid("1.2.840.113549.1.1.1"), byteArrayOf(5, 0)), tlv(0x03, byteArrayOf(0) + seq(int(pub.modulus), int(pub.publicExponent))))
        val tbs = seq(
            tlv(0xA0, int(BigInteger.valueOf(2))), int(BigInteger.valueOf(System.nanoTime() and 0x7FFFFFFFL)), alg, rdn,
            seq(tlv(0x17, "200101000000Z".toByteArray()), tlv(0x17, "450101000000Z".toByteArray())), rdn, spki,
        )
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(keys.private); update(tbs) }.sign()
        val der = seq(tbs, alg, tlv(0x03, byteArrayOf(0) + sig))
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
        return Identity(keys, cert)
    }

    private fun len(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
    }

    private fun tlv(tag: Int, body: ByteArray) = byteArrayOf(tag.toByte()) + len(body.size) + body
    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun int(v: BigInteger) = tlv(0x02, v.toByteArray())

    private fun oid(dotted: String): ByteArray {
        val n = dotted.split('.').map { it.toLong() }
        val out = ByteArrayOutputStream()
        out.write((40 * n[0] + n[1]).toInt())
        for (x in n.drop(2)) {
            var v = x
            val chunk = mutableListOf((v and 0x7F).toInt())
            v = v shr 7
            while (v > 0) {
                chunk.add(((v and 0x7F) or 0x80).toInt())
                v = v shr 7
            }
            chunk.reversed().forEach(out::write)
        }
        return tlv(0x06, out.toByteArray())
    }

    data class Req(val method: String, val path: String, val headers: Map<String, String>, val body: String)
    data class Resp(val status: Int, val body: String, val type: String = "application/json")

    /** Answers each request with [handler]; [requests] keeps what came (after a successful handshake only). */
    class Server(identity: Identity, private val handler: (Req) -> Resp) : Closeable {
        private val socket: ServerSocket = identity.serverContext().serverSocketFactory.createServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val requests = CopyOnWriteArrayList<Req>()
        val handshakes = java.util.concurrent.atomic.AtomicInteger()
        val port: Int get() = socket.localPort
        val address: String get() = "127.0.0.1:$port"
        @Volatile private var closed = false

        init {
            thread(isDaemon = true) {
                while (!closed) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { serve(s) }
                }
            }
        }

        private fun serve(s: Socket) = runCatching {
            s.use {
                val input = BufferedInputStream(s.getInputStream())
                val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n")) {
                    val b = input.read()
                    if (b < 0) return@use
                    head.append(b.toChar())
                }
                handshakes.incrementAndGet()
                val lines = head.trim().split("\r\n")
                val (method, path) = lines[0].split(" ").let { it[0] to it[1] }
                val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
                val n = headers["content-length"]?.toInt() ?: 0
                val body = ByteArray(n).also { var off = 0; while (off < n) { val r = input.read(it, off, n - off); if (r < 0) break; off += r } }
                val req = Req(method, path, headers, String(body, Charsets.UTF_8))
                requests.add(req)
                val resp = handler(req)
                val bytes = resp.body.toByteArray(Charsets.UTF_8)
                val out = s.getOutputStream()
                out.write("HTTP/1.1 ${resp.status} X\r\nContent-Type: ${resp.type}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(bytes)
                out.flush()
            }
        }

        override fun close() {
            closed = true
            socket.close()
        }
    }
}
