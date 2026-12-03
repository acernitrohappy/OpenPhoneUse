package com.phoneuse.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.phoneuse.auth.PlanAuth
import com.phoneuse.auth.PlanTokenClient
import com.phoneuse.auth.SettingsPlanStore
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.StyledModelClient
import com.phoneuse.model.ToolSpec
import com.phoneuse.model.promptStyle
import com.phoneuse.security.SecretBox
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** GOLOS K31-1: Settings "Instruction: auto / compact / full"; auto = compact for local models, full for the cloud. */
class PromptChoiceTest {
    private class MemoryPrefs : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        private val lock = Mutex()
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            lock.withLock { transform(state.value).also { state.value = it } }
    }

    private val box = object : SecretBox {
        override fun seal(plain: String) = plain
        override fun open(sealed: String): String? = sealed
    }
    private val settings = SettingsStore(MemoryPrefs(), box)
    private val planAuth = PlanAuth(SettingsPlanStore(settings), PlanTokenClient(OkHttpClient()))
    private val options = ModelOptions("m", false, "low")

    private val local = object : LocalModelSource {
        val model = object : ModelClient {
            override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
                error("not called")
        }
        override fun installed() = true
        override fun client(screenshots: Boolean): ModelClient = model
    }

    @Test fun autoIsCompactOnlyForLocalModels() {
        val auto = InstructionMode.AUTO
        assertEquals(PromptStyle.COMPACT, PromptChoice.style(auto, AuthMode.LOCAL))
        for (cloud in listOf(AuthMode.CHATGPT, AuthMode.API_KEY, AuthMode.CLAUDE, AuthMode.GROK, AuthMode.GEMINI)) {
            assertEquals(cloud.name, PromptStyle.FULL, PromptChoice.style(auto, cloud))
        }
        // An OpenAI-compatible server: local when it runs on this phone, the emulator's host or the home network.
        for (base in listOf(
            "http://localhost:11434/v1/", "http://127.0.0.1:1234/v1/", "http://10.0.2.2:11434/v1/",
            "https://192.168.1.20:11434/v1/", "https://172.20.0.5/v1/", "https://10.1.2.3/v1/", "https://my-pc.local:11434/v1/",
        )) {
            assertEquals(base, PromptStyle.COMPACT, PromptChoice.style(auto, AuthMode.COMPATIBLE, base))
        }
        for (base in listOf("https://openrouter.ai/api/v1/", "https://api.groq.com/openai/v1/", "https://172.32.0.1/v1/", "https://11.0.0.1/v1/", "", "not a url")) {
            assertEquals(base, PromptStyle.FULL, PromptChoice.style(auto, AuthMode.COMPATIBLE, base))
        }
        // The explicit choices win everywhere.
        for (mode in AuthMode.entries) {
            assertEquals(PromptStyle.COMPACT, PromptChoice.style(InstructionMode.COMPACT, mode))
            assertEquals(PromptStyle.FULL, PromptChoice.style(InstructionMode.FULL, mode, "http://localhost:11434/v1/"))
        }
    }

    @Test fun theSettingIsAutoUntilChosen() = runBlocking {
        assertEquals(InstructionMode.AUTO, settings.instructionMode.first())
        settings.setInstructionMode(InstructionMode.FULL)
        assertEquals(InstructionMode.FULL, settings.instructionMode.first())
    }

    @Test fun cloudClientsStayAsTheyWereAndLocalOnesCarryTheCompactPrompt() = runBlocking {
        // Cloud by default: the client is the provider's own, unwrapped (nothing changes for cloud models).
        settings.setAuthMode(AuthMode.API_KEY)
        settings.setApiKey("sk-test")
        val cloud = settings.chosenBackend(planAuth, local)!!
        assertEquals(PromptStyle.FULL, cloud.promptStyle)
        val cloudClient = cloud.client(options, OkHttpClient())
        assertFalse(cloudClient is StyledModelClient)
        assertEquals(PromptStyle.FULL, cloudClient.promptStyle)

        settings.setAuthMode(AuthMode.LOCAL)
        val onPhone = settings.chosenBackend(planAuth, local)!!.client(options, OkHttpClient())
        assertEquals(PromptStyle.COMPACT, onPhone.promptStyle)

        // "Full" for the local model; "Compact" for a cloud one.
        settings.setInstructionMode(InstructionMode.FULL)
        assertTrue(settings.chosenBackend(planAuth, local)!!.client(options, OkHttpClient()) === local.model)
        settings.setInstructionMode(InstructionMode.COMPACT)
        settings.setAuthMode(AuthMode.API_KEY)
        assertEquals(PromptStyle.COMPACT, settings.chosenBackend(planAuth, local)!!.client(options, OkHttpClient()).promptStyle)
    }

    @Test fun ollamaOnTheComputerGetsTheCompactPromptByDefault() = runBlocking {
        settings.setAuthMode(AuthMode.COMPATIBLE)
        settings.setCompatibleBaseUrl("http://127.0.0.1:11434/v1/")
        settings.setModel("qwen2.5:3b")
        assertEquals(PromptStyle.COMPACT, settings.chosenBackend(planAuth, local)!!.promptStyle)
        settings.setCompatibleBaseUrl("https://openrouter.ai/api/v1/")
        settings.setModel("qwen/qwen-2.5-7b-instruct")
        assertEquals(PromptStyle.FULL, settings.chosenBackend(planAuth, local)!!.promptStyle)
    }
}
