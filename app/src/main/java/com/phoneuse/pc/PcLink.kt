package com.phoneuse.pc

import com.phoneuse.app.ModelProviders
import com.phoneuse.i18n.tr
import com.phoneuse.model.ChatCompletionsClient
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager

/**
 * GOLOS K37: the phone's side of "ГОЛОС ПК". A paired computer is [PcPairing]: its https address, the pairing code
 * (sent as `Authorization: Bearer`, only over the pinned connection) and the SHA-256 of its certificate.
 *
 * Pairing sends no secret: the phone sends a random nonce over a connection that accepts any certificate, and the
 * bridge must answer HMAC-SHA256(code, "golos-pair-v1|nonce|fingerprint of the certificate this connection saw").
 * Only a bridge that knows the code can, and a stand-in in the middle shows another certificate, so its answer (or
 * the relayed real one) does not match. From then on every connection must show that very certificate ([pinned]).
 */
@Serializable
data class PcPairing(
    /** The https base, scheme + host + port + "/" ([PcAddress.Parsed.Ok.base]). */
    val base: String,
    /** The 20 letters of the code ([PcAddress.code]). */
    val code: String,
    /** The bridge certificate's SHA-256, lowercase hex. */
    val pin: String,
    /** The Ollama model the agent uses. */
    val model: String,
    /** Settings "Use the computer". */
    val enabled: Boolean = true,
    /** The models the computer had at the last check (for the model choice). */
    val models: List<String> = emptyList(),
    /**
     * GOLOS K80: the owner's "trust this computer" ([PcTrust]): the key of the certificate and the code it was given
     * for, empty while not trusted. A new pairing starts empty, so a new certificate or code asks again.
     */
    val trustedFor: String = "",
)

/** What the computer says it has ([PcLink.health]). */
data class PcHealth(val ollamaUp: Boolean, val ollama: String?, val models: List<String>, val model: String?)

sealed interface PcPairResult {
    data class Paired(val pairing: PcPairing, val health: PcHealth?) : PcPairResult
    data object BadCode : PcPairResult
    data object WrongCode : PcPairResult
    data object NotGolos : PcPairResult
    data class Unreachable(val why: String) : PcPairResult
    /** GOLOS K79: the computer at the address showed another certificate than the QR code / link names. */
    data object WrongCertificate : PcPairResult
}

/** Settings → "Check connection": what answered and how. */
data class PcCheck(
    val reachable: Boolean,
    val wrongCode: Boolean = false,
    val health: PcHealth? = null,
    /** The model answered the test request. */
    val answered: Boolean = false,
    /** Ollama lists "tools" among the model's capabilities (null: this Ollama does not say). */
    val toolsDeclared: Boolean? = null,
    /** The model called the test tool. */
    val toolCalled: Boolean = false,
    val millis: Long? = null,
    val error: String? = null,
)

/** Only home-network addresses, whatever a name resolves to. */
object LanDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val all = Dns.SYSTEM.lookup(hostname)
        return all.filter(PcAddress::private).ifEmpty { throw UnknownHostException("$hostname is not on the home network") }
    }
}

class PcLink(private val http: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * GOLOS K79: pairs from a QR code or a golos-pc:// link: each address in turn until one pairs, and only with the
     * certificate the link names. The first [PcPairResult.Paired] wins; otherwise the most telling failure (another
     * certificate, then a wrong code, then not GOLOS PC, then no answer).
     */
    suspend fun pair(link: PcPairLink.Link): PcPairResult {
        var worst: PcPairResult? = null
        for (address in link.addresses) {
            val r = pair(address, link.code, expectedPin = link.pin)
            if (r is PcPairResult.Paired) return r
            if (worst == null || rank(r) > rank(worst)) worst = r
        }
        return worst ?: PcPairResult.Unreachable("no address")
    }

    private fun rank(r: PcPairResult): Int = when (r) {
        PcPairResult.WrongCertificate -> 4
        PcPairResult.WrongCode -> 3
        PcPairResult.NotGolos -> 2
        PcPairResult.BadCode -> 1
        else -> 0
    }

    /**
     * Pairs with the computer at [address] using the code as typed. With [expectedPin] (K79: from the QR code) the
     * computer must also show exactly that certificate, checked before its answer counts.
     */
    suspend fun pair(address: PcAddress.Parsed.Ok, typedCode: String, expectedPin: String? = null): PcPairResult = withContext(Dispatchers.IO) {
        val code = PcAddress.code(typedCode) ?: return@withContext PcPairResult.BadCode
        val nonce = nonce()
        val seen = AtomicReference<String?>(null)
        val client = pinned(http, pin = null, seen = { seen.set(it) }, timeoutSeconds = 10)
        val body = buildJsonObject { put("nonce", nonce) }.toString().toRequestBody(JSON)
        val reply = try {
            client.newCall(Request.Builder().url(address.base + "golos/pair").post(body).build()).execute().use { r ->
                if (r.code != 200) return@withContext PcPairResult.NotGolos
                r.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            return@withContext PcPairResult.Unreachable(e.message ?: e.javaClass.simpleName)
        }
        val obj = runCatching { json.parseToJsonElement(reply).jsonObject }.getOrNull() ?: return@withContext PcPairResult.NotGolos
        val proof = obj.str("proof") ?: return@withContext PcPairResult.NotGolos
        val fp = seen.get() ?: return@withContext PcPairResult.NotGolos
        if (expectedPin != null && !MessageDigest.isEqual(fp.toByteArray(), expectedPin.lowercase().toByteArray())) {
            return@withContext PcPairResult.WrongCertificate
        }
        if (!MessageDigest.isEqual(proof.lowercase().toByteArray(), proof(code, nonce, fp).toByteArray())) return@withContext PcPairResult.WrongCode
        val pairing = PcPairing(address.base, code, fp, obj.str("model").orEmpty())
        val health = health(pairing)
        val models = health?.models.orEmpty()
        val model = pairing.model.takeIf { it.isNotEmpty() && (models.isEmpty() || it in models) } ?: models.firstOrNull() ?: pairing.model
        PcPairResult.Paired(pairing.copy(model = model, models = models), health)
    }

    /** GET /golos/health over the pinned connection; null when the computer did not answer (off, asleep, away). */
    suspend fun health(p: PcPairing, timeoutSeconds: Long = 4): PcHealth? = withContext(Dispatchers.IO) {
        healthOrCode(p, timeoutSeconds).first
    }

    /** The health, or the HTTP status that refused it (401: the code changed on the computer). */
    private fun healthOrCode(p: PcPairing, timeoutSeconds: Long): Pair<PcHealth?, Int?> = try {
        pinned(http, p.pin, timeoutSeconds = timeoutSeconds).newCall(authed(p, "golos/health").get().build()).execute().use { r ->
            if (r.code != 200) return null to r.code
            val o = json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
            PcHealth(
                ollamaUp = (o["ok"] as? JsonPrimitive)?.contentOrNull == "true",
                ollama = o.str("ollama"),
                models = (o["models"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
                model = o.str("model"),
            ) to 200
        }
    } catch (e: IOException) {
        null to null
    } catch (e: IllegalArgumentException) {
        null to null
    }

    /** Whether the computer answers now (the check before each task; short, the task waits for it). */
    suspend fun reachable(p: PcPairing, timeoutSeconds: Long = PROBE_SECONDS): Boolean = health(p, timeoutSeconds)?.ollamaUp == true

    /**
     * Settings → "Check connection": the computer, its Ollama, and one real request to [PcPairing.model] with one tool
     * through the app's own Chat Completions client (the same path the agent uses).
     */
    suspend fun check(p: PcPairing): PcCheck = withContext(Dispatchers.IO) {
        val (health, status) = healthOrCode(p, 6)
        if (health == null) return@withContext PcCheck(reachable = status != null, wrongCode = status == 401)
        if (!health.ollamaUp) return@withContext PcCheck(true, health = health, error = tr("Ollama is not running on the computer", "컴퓨터에서 Ollama가 실행 중이 아니에요"))
        val declared = toolsDeclared(p)
        val started = System.nanoTime()
        try {
            val turn = client(p, ModelOptions(p.model, fast = false, effort = "low"), http.newBuilder().readTimeout(3, TimeUnit.MINUTES).callTimeout(3, TimeUnit.MINUTES).build())
                .next(CHECK_INSTRUCTIONS, listOf(InputItem.UserText(CHECK_TASK)), listOf(PING_TOOL)) {}
            PcCheck(
                reachable = true, health = health, answered = true, toolsDeclared = declared,
                toolCalled = turn.calls.any { it.name == PING_TOOL.name },
                millis = (System.nanoTime() - started) / 1_000_000,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            PcCheck(true, health = health, toolsDeclared = declared, error = e.message ?: e.javaClass.simpleName)
        }
    }

    private fun toolsDeclared(p: PcPairing): Boolean? = try {
        val body = buildJsonObject { put("model", p.model) }.toString().toRequestBody(JSON)
        pinned(http, p.pin, timeoutSeconds = 20).newCall(authed(p, "api/show").post(body).build()).execute().use { r ->
            if (r.code != 200) return null
            val caps = json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject["capabilities"] as? JsonArray ?: return null
            caps.any { (it as? JsonPrimitive)?.contentOrNull == "tools" }
        }
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /** The agent's model on the computer: Chat Completions through the bridge, pinned, home network only. */
    fun client(p: PcPairing, options: ModelOptions, base: OkHttpClient = http): ModelClient = ChatCompletionsClient(
        endpoint(p.base),
        p.code,
        options.copy(model = p.model, fast = false, webSearch = false),
        pinned(base, p.pin),
    )

    private fun authed(p: PcPairing, path: String) = Request.Builder().url(p.base + path).header("Authorization", "Bearer " + p.code)

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    companion object {
        /** How long the check before a task waits for the computer. */
        const val PROBE_SECONDS = 3L

        private val JSON = "application/json".toMediaType()
        private val PAIR_LABEL = "golos-pair-v1|"

        fun endpoint(base: String) = ChatCompletionsClient.Endpoint(
            base + "v1/",
            tr("The computer refused the pairing code: pair again in Settings → My computer", "컴퓨터가 페어링 코드를 거부했어요. 설정 → 내 컴퓨터에서 다시 연결해 주세요"),
            // K34: a bounded answer for a model on the user's own hardware.
            maxTokens = ModelProviders.LOCAL_MAX_TOKENS,
        )

        /** HMAC-SHA256(code, "golos-pair-v1|nonce|fingerprint"), lowercase hex: golos_bridge.pair_proof. */
        fun proof(code: String, nonce: String, fingerprint: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(code.toByteArray(Charsets.US_ASCII), "HmacSHA256"))
            return hex(mac.doFinal((PAIR_LABEL + nonce + "|" + fingerprint.lowercase()).toByteArray(Charsets.US_ASCII)))
        }

        fun fingerprint(cert: X509Certificate): String = hex(MessageDigest.getInstance("SHA-256").digest(cert.encoded))

        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        private fun nonce(): String {
            val b = ByteArray(16)
            SecureRandom().nextBytes(b)
            return hex(b)
        }

        /**
         * [base] for the computer: TLS that trusts exactly the certificate [pin] (null only while pairing, when the
         * HMAC proof decides), home-network addresses only ([LanDns] for names, a check for literals), no proxy, no
         * redirects, and [seen] told each certificate the connection saw.
         */
        fun pinned(base: OkHttpClient, pin: String?, seen: ((String) -> Unit)? = null, timeoutSeconds: Long? = null): OkHttpClient {
            val trust = PinTrust(pin, seen)
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
            return base.newBuilder()
                .sslSocketFactory(ssl.socketFactory, trust)
                .hostnameVerifier(PinHostnames(pin))
                .dns(LanDns)
                // OkHttp dials an address literal without asking [LanDns], and a system proxy would dial for us.
                .proxy(Proxy.NO_PROXY)
                .addInterceptor { chain ->
                    val host = chain.request().url.host
                    if (!PcAddress.localName(host)) throw UnknownHostException("$host is not on the home network")
                    chain.proceed(chain.request())
                }
                .followRedirects(false)
                .followSslRedirects(false)
                .apply {
                    if (timeoutSeconds != null) {
                        connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
                        readTimeout(timeoutSeconds, TimeUnit.SECONDS)
                        callTimeout(timeoutSeconds * 2, TimeUnit.SECONDS)
                    }
                }
                .build()
        }

        private val CHECK_INSTRUCTIONS = "You are checking a connection. Call the tool ping once, with no arguments."
        private val CHECK_TASK = "Call ping now."
        private val PING_TOOL = ToolSpec(
            "ping", "Answers the connection check. Call it once.",
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {})
            },
        )
    }
}

/** Trusts the one certificate [pin]; with no pin (pairing) any, reporting what it saw to [seen]. */
internal class PinTrust(private val pin: String?, private val seen: ((String) -> Unit)?) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
        val fp = PcLink.fingerprint(leaf)
        seen?.invoke(fp)
        if (pin != null && !MessageDigest.isEqual(fp.toByteArray(), pin.lowercase().toByteArray())) {
            throw CertificateException("not the paired computer's certificate")
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
        throw CertificateException("not a server")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** The name in the certificate does not matter (an IP on a home network); the pinned certificate does. */
internal class PinHostnames(private val pin: String?) : HostnameVerifier {
    override fun verify(hostname: String?, session: SSLSession?): Boolean {
        if (pin == null) return true // pairing: the HMAC proof over the certificate decides
        val leaf = runCatching { session?.peerCertificates?.firstOrNull() as? X509Certificate }.getOrNull() ?: return false
        return MessageDigest.isEqual(PcLink.fingerprint(leaf).toByteArray(), pin.lowercase().toByteArray())
    }
}
