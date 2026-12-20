package com.phoneuse.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K08-4: every network address in the app's sources and every source file that opens a connection, against the lists
 * below. A new address (host) or a new file that talks to the network fails this test until it is added here with
 * the reason, so nothing new reaches the network unseen. A host or file that is gone fails it too: the lists stay
 * the true picture (GOLOS report K08 copies them).
 */
class NetworkAuditTest {
    /** Every host written in the sources, and why the app knows it. */
    private val hosts = mapOf(
        // Model providers: a task's request goes here only for the provider the user chose (and only with the cloud
        // allowed, see PrivacyPolicy). Anthropic's host is inside its SDK, not in our sources.
        "api.openai.com" to "OpenAI API: model calls for the OpenAI key and the ChatGPT plan, model list",
        "auth.openai.com" to "ChatGPT plan sign-in (OAuth, token refresh, revoke)",
        "chatgpt.com" to "link the user opens in the browser to manage plan usage; never fetched by the app",
        "api.x.ai" to "Grok model calls",
        "generativelanguage.googleapis.com" to "Gemini model calls",
        "integrate.api.nvidia.com" to "NVIDIA NIM preset (user-selected external model; cloud consent applies)",
        "openrouter.ai" to "OpenAI-compatible preset (used only if the user picks it)",
        "api.together.xyz" to "OpenAI-compatible preset (used only if the user picks it)",
        "api.mistral.ai" to "OpenAI-compatible preset (used only if the user picks it)",
        "api.groq.com" to "OpenAI-compatible preset (used only if the user picks it)",
        "api.deepseek.com" to "OpenAI-compatible preset (used only if the user picks it)",
        "localhost" to "OpenAI-compatible presets for a server on this phone (Ollama, LM Studio)",
        "127.0.0.1" to "the sign-in redirect back to the app (loopback server on the phone itself)",
        // Google connector, only once the user connects Google.
        "accounts.google.com" to "Google connector sign-in page",
        "oauth2.googleapis.com" to "Google connector token and revoke",
        "www.googleapis.com" to "Google Drive API, and the names of the OAuth scopes",
        "gmail.googleapis.com" to "Gmail API",
        // MCP connector preset, only once the user connects it.
        "mcp.notion.com" to "Notion MCP server preset",
        // Places.
        "nominatim.openstreetmap.org" to "place search and reverse geocoding (get_location, geocode, places cards)",
        "www.google.com" to "Google Maps links handed to the maps app or browser (directions); never fetched by the app",
        // Model manager (K11), only after the user agrees in the download dialog; redirects only to Hugging Face's
        // file CDN (under hf.co), checked by ModelDownloader.isModelSource.
        "huggingface.co" to "download of model files with the user's consent (Gemma 4 .litertlm, pinned revision); " +
            "the Supertonic voice's license text, a link opened in the browser, never fetched by the app",
        // Voice models (K12), only after the user agrees in the download dialog: sherpa-onnx release assets
        // (k2-fsa/sherpa-onnx/releases/download/ only); redirects only to GitHub's release-file host
        // (release-assets.githubusercontent.com, formerly objects.githubusercontent.com), checked by
        // ModelDownloader.isModelSource.
        "github.com" to "download of voice model archives (.tar.bz2) with the user's consent, SHA-256 checked",
    )

    /** Every source file that makes or opens network connections, and what for. */
    private val files = mapOf(
        "app/AppGraph.kt" to "builds the one OkHttpClient of the process",
        "auth/LoopbackLogin.kt" to "sign-in token exchange",
        "auth/LoopbackServer.kt" to "loopback server on 127.0.0.1 for the sign-in redirect",
        "auth/PlanAuth.kt" to "ChatGPT plan sign-in, refresh, revoke, model list",
        "connectors/GoogleApi.kt" to "Gmail and Drive calls",
        "mcp/HttpCalls.kt" to "cancellable OkHttp call helper for connectors",
        "mcp/McpClient.kt" to "MCP server calls",
        "mcp/McpOAuth.kt" to "MCP server sign-in",
        "model/ChatCompletionsClient.kt" to "Grok, Gemini and OpenAI-compatible model calls",
        "model/ClaudeClient.kt" to "Anthropic SDK client (api.anthropic.com)",
        "model/OpenAiResponsesClient.kt" to "OpenAI model calls",
        "model/manager/ModelDownloader.kt" to "download of model files with the user's consent (Hugging Face, sherpa-onnx GitHub releases), no personal data",
        "pc/PcLink.kt" to "GOLOS K37: the owner's paired computer (golos-bridge) on the home network only, pinned TLS; the address the user typed",
        "phone/Geocoder.kt" to "Nominatim place search",
        "ui/cards/PlacesCardView.kt" to "osmdroid map: downloads OpenStreetMap tiles",
        "ui/routines/RoutineParts.kt" to "osmdroid map in the routine editor: downloads OpenStreetMap tiles",
    )

    private val root: File = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private val javaRoot = File(root, "java/com/phoneuse")

    private fun sources(): List<File> =
        root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() +
            listOf(File(root, "AndroidManifest.xml")) +
            File(root, "res/xml").walkTopDown().filter { it.isFile && it.extension == "xml" }.toList()

    @Test fun everyAddressInTheSourcesIsKnown() {
        val found = sortedSetOf<String>()
        for (f in sources()) {
            for (m in URL.findAll(f.readText())) {
                val host = m.groupValues[1].lowercase()
                if (host !in XML_NAMESPACES) found += host
            }
        }
        val unknown = found - hosts.keys
        assertTrue("new network address(es) in the sources: $unknown — add each to NetworkAuditTest.hosts with its reason", unknown.isEmpty())
        val gone = hosts.keys - found
        assertTrue("no longer in the sources, remove from NetworkAuditTest.hosts: $gone", gone.isEmpty())
    }

    @Test fun everyFileThatTalksToTheNetworkIsKnown() {
        val found = javaRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f -> NETWORK.any { it.containsMatchIn(f.readText()) } }
            .map { it.relativeTo(javaRoot).invariantSeparatorsPath }
            .toSortedSet()
        val unknown = found - files.keys
        assertTrue("new file(s) with network code: $unknown — add each to NetworkAuditTest.files with its reason", unknown.isEmpty())
        val gone = files.keys - found
        assertTrue("no network code any more, remove from NetworkAuditTest.files: $gone", gone.isEmpty())
    }

    @Test fun thePatternsSeeWhatTheyShould() {
        // The scanner itself: an address with a template, a new client, a socket; not a WorkManager or geofence builder.
        assertEquals("api.example.org", URL.find("val u = \"https://api.example.org/v1/\$path\"")!!.groupValues[1])
        assertTrue(NETWORK.any { it.containsMatchIn("val c = OkHttpClient.Builder().build()") })
        assertTrue(NETWORK.any { it.containsMatchIn("java.net.Socket(host, 80)") })
        assertTrue(NETWORK.any { it.containsMatchIn("URL(\"x\").openConnection()") })
        assertTrue(NETWORK.none { it.containsMatchIn("NetworkRequest.Builder().addTransportType(t)") })
        assertTrue(NETWORK.none { it.containsMatchIn("GeofencingRequest.Builder()") })
    }

    private companion object {
        val URL = Regex("""https?://([A-Za-z0-9.-]+)""")
        val XML_NAMESPACES = setOf("schemas.android.com")
        val NETWORK = listOf(
            Regex("""(?<![A-Za-z])Request\.Builder\("""),
            Regex("""\.newCall\("""),
            Regex("""OkHttpClient\.Builder\("""),
            Regex("""OkHttpClient\(\)"""),
            Regex("""\.newBuilder\(\)\.callTimeout"""),
            Regex("""AnthropicOkHttpClient"""),
            Regex("""HttpURLConnection"""),
            Regex("""\.openConnection\("""),
            Regex("""newWebSocket\("""),
            Regex("""(?<![A-Za-z])(Server)?Socket\("""),
            Regex("""callCancellable\("""),
            Regex("""org\.osmdroid\.views\.MapView"""),
            Regex("""DownloadManager"""),
        )
    }
}
