package com.phoneuse.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.phoneuse.security.SecretBox
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** K12: Settings "Only local voice" is off until the user turns it on, and is saved. */
class LocalVoiceOnlySettingTest {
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

    @Test fun offByDefaultAndSaved() = runBlocking {
        val settings = SettingsStore(MemoryPrefs(), box)
        assertFalse(settings.localVoiceOnly.first())
        settings.setLocalVoiceOnly(true)
        assertTrue(settings.localVoiceOnly.first())
        settings.setLocalVoiceOnly(false)
        assertFalse(settings.localVoiceOnly.first())
    }
}
