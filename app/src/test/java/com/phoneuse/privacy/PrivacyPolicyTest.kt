package com.phoneuse.privacy

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.phoneuse.app.AuthMode
import com.phoneuse.app.LocalModelSource
import com.phoneuse.app.ModelBackend
import com.phoneuse.app.SettingsStore
import com.phoneuse.app.chosenBackend
import com.phoneuse.auth.PlanAuth
import com.phoneuse.auth.PlanTokenClient
import com.phoneuse.auth.SettingsPlanStore
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** K08-1: a cloud provider with "Allow the cloud model" off refuses the task before any model call; the local one runs. */
class PrivacyPolicyTest {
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

    private val local = object : LocalModelSource {
        override fun installed() = true
        override fun client(screenshots: Boolean): ModelClient = object : ModelClient {
            override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
                error("not called")
        }
    }

    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    /** What AgentRunner does once the backend is resolved: the refusal for the settings as they are now. */
    private suspend fun admit(): String? {
        val backend = settings.chosenBackend(planAuth, local)!!
        return PrivacyPolicy.refusal(backend.mode, settings.cloudAllowed.first())
    }

    @Test fun theCloudIsOffByDefault() = runBlocking {
        assertFalse(settings.cloudAllowed.first())
        settings.setCloudAllowed(true)
        assertTrue(settings.cloudAllowed.first())
        settings.setCloudAllowed(false)
        assertFalse(settings.cloudAllowed.first())
    }

    @Test fun aCloudProviderWithTheCloudOffRefusesTheTask() = runBlocking {
        settings.setAuthMode(AuthMode.CLAUDE)
        settings.setProviderKey(AuthMode.CLAUDE, "sk-ant-test")
        assertTrue(settings.chosenBackend(planAuth, local) is ModelBackend.Claude)
        assertEquals(PrivacyPolicy.CLOUD_OFF, admit())
        // Allowed: the task runs.
        settings.setCloudAllowed(true)
        assertNull(admit())
    }

    @Test fun theLocalModelRunsWithTheCloudOff() = runBlocking {
        settings.setAuthMode(AuthMode.LOCAL)
        assertTrue(settings.chosenBackend(planAuth, local) is ModelBackend.Local)
        assertFalse(settings.cloudAllowed.first())
        assertNull(admit())
    }

    @Test fun everyProviderButTheLocalOneIsCloud() {
        for (mode in AuthMode.entries) {
            val expected = if (mode == AuthMode.LOCAL) null else PrivacyPolicy.CLOUD_OFF
            assertEquals("$mode", expected, PrivacyPolicy.refusal(mode, cloudAllowed = false))
            assertNull("$mode allowed", PrivacyPolicy.refusal(mode, cloudAllowed = true))
            assertEquals("$mode", mode == AuthMode.LOCAL, PrivacyPolicy.isLocal(mode))
        }
    }

    @Test fun theRefusalReadsAsTheOwnerWroteIt() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals(
            "Облачная модель выключена в настройках приватности; выберите локальную модель или разрешите облако.",
            PrivacyPolicy.CLOUD_OFF,
        )
    }

    @Test fun theRunnerRefusesBeforeAnythingGoesToTheModel() {
        // Wiring: the refusal comes right after the backend is resolved, before the first model client is built.
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val runner = File(dir, "com/phoneuse/app/AgentRunner.kt").readText()
        val resolved = runner.indexOf("val backend = forced?.backend ?: resolveBackend()") // K42: the hybrid brain's cloud run brings its own
        val refusal = runner.indexOf("PrivacyPolicy.refusal(backend.mode, forced != null || settings.cloudAllowed.first(), routine?.thirdParty == true)") // K42: a yes for one task
        val firstClient = runner.indexOf("CloudRun.client(backend, options, http") // K55: the first model client (CloudRun wraps it for the cloud wait)
        assertTrue("resolve $resolved, refusal $refusal, client $firstClient", resolved in 0 until refusal && refusal < firstClient)
        // The memories of the prompt stay on the phone: a cloud model asks for them through recall.
        assertTrue(runner.contains("if (policy.inject && onPhone)"))
    }
}
