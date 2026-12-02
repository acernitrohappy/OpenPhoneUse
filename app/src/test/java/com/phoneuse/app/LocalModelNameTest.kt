package com.phoneuse.app

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** K12 (K11's tail): the local provider is named after the model the model manager connected, E2B or E4B. */
class LocalModelNameTest {
    @After fun reset() {
        ModelProviders.connectedLocalModel = { null }
    }

    @Test fun withoutAConnectedModelItIsE2b() {
        assertEquals("gemma-4-E2B-it", ModelProviders.localModel())
        assertEquals(ModelProviders.LOCAL_MODEL, ModelProviders.defaultModel(AuthMode.LOCAL))
    }

    @Test fun theConnectedE4bIsTheLocalModelEverywhere() {
        ModelProviders.connectedLocalModel = { "gemma-4-E4B-it" }
        assertEquals("gemma-4-E4B-it", ModelProviders.localModel())
        assertEquals("gemma-4-E4B-it", ModelProviders.defaultModel(AuthMode.LOCAL))
        assertEquals(listOf("gemma-4-E4B-it"), ModelProviders.presets(AuthMode.LOCAL))
        assertEquals("gemma-4-E4B-it", ModelProviders.chosenModel(emptyPreferences(), AuthMode.LOCAL))
        // A name picked while E2B was connected does not stay.
        val picked = mutablePreferencesOf(ModelProviders.modelPref(AuthMode.LOCAL) to "gemma-4-E2B-it")
        assertEquals("gemma-4-E4B-it", ModelProviders.chosenModel(picked, AuthMode.LOCAL))
        // Other providers keep their own choice.
        val openai = mutablePreferencesOf(ModelProviders.modelPref(AuthMode.API_KEY) to "gpt-6-luna")
        assertEquals("gpt-6-luna", ModelProviders.chosenModel(openai, AuthMode.API_KEY))
    }

    @Test fun aFailingLookupFallsBackToE2b() {
        ModelProviders.connectedLocalModel = { error("no disk") }
        assertEquals(ModelProviders.LOCAL_MODEL, ModelProviders.localModel())
        ModelProviders.connectedLocalModel = { " " }
        assertEquals(ModelProviders.LOCAL_MODEL, ModelProviders.localModel())
    }
}
