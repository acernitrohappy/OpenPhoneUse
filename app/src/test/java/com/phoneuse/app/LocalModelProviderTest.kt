package com.phoneuse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** K07-3: "Local model (on this phone)" is in the list of providers. */
class LocalModelProviderTest {
    @Test fun theLocalModelIsListedAfterEveryCloudProvider() {
        val providers = ModelProviders.providers()
        assertEquals(AuthMode.entries.toList(), providers.mapNotNull { it.mode })
        val local = providers.last()
        assertEquals(ModelProviders.LOCAL_ID, local.id)
        // A provider like the others since K06 (AuthMode.LOCAL), still the one that is not online.
        assertEquals(AuthMode.LOCAL, local.mode)
        assertFalse(local.online)
        assertTrue(local.label.isNotBlank())
        assertEquals(1, providers.count { it.id == ModelProviders.LOCAL_ID })
        assertEquals(listOf(ModelProviders.LOCAL_ID), providers.filter { !it.online }.map { it.id })
        assertEquals(providers.size, providers.map { it.id }.toSet().size)
    }
}
