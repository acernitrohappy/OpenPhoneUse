package com.phoneuse.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.phoneuse.auth.PlanAuth
import com.phoneuse.auth.PlanTokenClient
import com.phoneuse.auth.SettingsPlanStore
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelOptions
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import com.phoneuse.security.SecretBox
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import com.phoneuse.model.promptStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** K06-2: "Local model (on this phone)" is a provider like the others: saved, read back, and its backend runs the local model. */
class LocalBackendTest {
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

    /** Stands in for the model file on the phone; [clients] records each client asked for (screenshots or not). */
    private class FakeLocal(private val present: Boolean) : LocalModelSource {
        val clients = mutableListOf<Boolean>()
        val model = object : ModelClient {
            override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
                error("not called")
        }
        override fun installed() = present
        override fun client(screenshots: Boolean): ModelClient {
            clients += screenshots
            return model
        }
    }

    @Test fun localIsSavedAndReadBack() = runBlocking {
        // GOLOS 0.5: the phone's model is the default; the cloud is only by the owner's choice.
        assertEquals(AuthMode.LOCAL, settings.authMode.first())
        settings.setAuthMode(AuthMode.CHATGPT)
        assertEquals(AuthMode.CHATGPT, settings.authMode.first())
        settings.setAuthMode(AuthMode.LOCAL)
        assertEquals(AuthMode.LOCAL, settings.authMode.first())
        // Its model is the one built for it; no key, no web search, no fast mode, no light model.
        assertEquals(ModelProviders.LOCAL_MODEL, settings.model.first())
        assertEquals("", settings.providerKey(AuthMode.LOCAL).first())
        assertNull(settings.lightModel.first())
        assertFalse(ModelProviders.supportsWebSearch(AuthMode.LOCAL))
        assertFalse(ModelProviders.supportsFast(AuthMode.LOCAL))
    }

    @Test fun localGivesTheLocalModelsBackend() = runBlocking {
        settings.setAuthMode(AuthMode.LOCAL)
        val local = FakeLocal(present = true)
        val backend = settings.chosenBackend(planAuth, local)
        assertTrue("$backend", backend is ModelBackend.Local)
        assertEquals(AuthMode.LOCAL, backend!!.mode)
        assertNull(backend.lightModel)
        // GOLOS K31: the local model's client carries the compact prompt (Settings "Instruction: auto").
        val client = backend.client(ModelOptions(ModelProviders.LOCAL_MODEL, false, "low"), OkHttpClient())
        assertEquals(com.phoneuse.model.PromptStyle.COMPACT, client.promptStyle)
        assertSame(local.model, (client as com.phoneuse.model.StyledModelClient).inner)
        // Screenshots follow "Screen content sent to the model".
        assertEquals(listOf(true), local.clients)
        settings.setScreenContent(ScreenContent.TEXT_ONLY)
        settings.chosenBackend(planAuth, local)!!.client(ModelOptions(ModelProviders.LOCAL_MODEL, false, "low"), OkHttpClient())
        assertEquals(listOf(true, false), local.clients)
    }

    @Test fun noModelFileNoBackend() = runBlocking {
        settings.setAuthMode(AuthMode.LOCAL)
        assertNull(settings.chosenBackend(planAuth, FakeLocal(present = false)))
        assertNull(settings.chosenBackend(planAuth, null))
    }

    @Test fun voiceConfirmationIsOnByDefaultAndApartFromReadAloud() = runBlocking {
        assertTrue(settings.voiceConfirm.first())
        assertFalse(settings.readAloud.first())
        settings.setVoiceConfirm(false)
        assertFalse(settings.voiceConfirm.first())
        settings.setReadAloud(true)
        assertFalse(settings.voiceConfirm.first())
    }

    @Test fun theAppLanguageIsKept() = runBlocking {
        assertNull(settings.appLanguage.first())
        settings.setAppLanguage(AppLanguage.RUSSIAN)
        assertEquals(AppLanguage.RUSSIAN, settings.appLanguage.first())
        settings.setAppLanguage(null)
        assertNull(settings.appLanguage.first())
    }
}
