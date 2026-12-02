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

/** K12: Settings "Only local voice" is saved. K20 (audit finding 5): it is on until the user turns it off (was off). */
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

    @Test fun onByDefaultAndSaved() = runBlocking {
        val settings = SettingsStore(MemoryPrefs(), box)
        assertTrue(settings.localVoiceOnly.first())
        settings.setLocalVoiceOnly(false)
        assertFalse(settings.localVoiceOnly.first())
        settings.setLocalVoiceOnly(true)
        assertTrue(settings.localVoiceOnly.first())
    }

    @Test fun theVoiceModelsAreOfferedOnceWhileThereAreNone() = runBlocking {
        val settings = SettingsStore(MemoryPrefs(), box)
        assertFalse(settings.voiceModelsNoticeShown.first())
        assertTrue(com.phoneuse.voice.VoiceModelsNotice.show(settings.localVoiceOnly.first(), hasLocalRecognizer = false, shown = false))
        assertFalse(com.phoneuse.voice.VoiceModelsNotice.show(true, hasLocalRecognizer = true, shown = false))
        assertFalse(com.phoneuse.voice.VoiceModelsNotice.show(false, hasLocalRecognizer = false, shown = false))
        settings.markVoiceModelsNoticeShown()
        assertTrue(settings.voiceModelsNoticeShown.first())
        assertFalse(com.phoneuse.voice.VoiceModelsNotice.show(true, hasLocalRecognizer = false, shown = settings.voiceModelsNoticeShown.first()))
    }
}
