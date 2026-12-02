package com.phoneuse.proactive

import com.phoneuse.memory.MemoryKind
import com.phoneuse.memory.NewMemory
import com.phoneuse.memory.InMemoryMemoryStore
import com.phoneuse.phone.GeoPlace
import com.phoneuse.phone.PlaceSearch
import com.phoneuse.routine.PlaceResolver
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K20, audit finding 6: background map lookups (Nominatim) only with their own switch, off by default; the weather's
 * area only after the on-phone model is there; a memory's text never goes to the map search. Before K20 the area was
 * looked up before the model check, every check ran with no switch, and a PLACE memory's whole text was searched.
 */
class BackgroundGeoTest {
    @Test fun offByDefault() {
        assertFalse(NudgePrefs.BACKGROUND_GEOCODE_DEFAULT)
        assertFalse(BackgroundGeo.travel(NudgePrefs.BACKGROUND_GEOCODE_DEFAULT))
        assertTrue(BackgroundGeo.travel(true))
    }

    @Test fun theWeathersAreaIsLookedUpOnlyAfterTheSwitchAndTheLocalModel() = runTest {
        val asked = mutableListOf<String>()
        val model: suspend () -> String? = { asked += "model"; null }
        val area: suspend () -> String? = { asked += "area"; "Sofia" }
        assertNull(BackgroundGeo.weather(false, model, area))
        assertTrue(asked.isEmpty())
        // No on-phone model: the area is never looked up.
        assertNull(BackgroundGeo.weather(true, model, area))
        assertEquals(listOf("model"), asked)
        assertEquals("local" to "Sofia", BackgroundGeo.weather(true, { "local" }, area))
    }

    private class Search : PlaceSearch {
        val queries = mutableListOf<String>()
        override suspend fun search(query: String, nearLat: Double?, nearLng: Double?): List<GeoPlace> {
            queries += query
            return listOf(GeoPlace(query, 42.7, 23.3, "addr"))
        }
    }

    @Test fun aMemorysTextNeverGoesToTheMapSearch() = runTest {
        val memories = InMemoryMemoryStore()
        memories.add(NewMemory("Наш офис рядом с парком, второй этаж", MemoryKind.PLACE))
        val search = Search()
        assertTrue(PlaceResolver(search, memories).resolve("Офис") != null)
        assertEquals(listOf("Офис"), search.queries)
        // An address in the memory goes, and only it.
        val home = InMemoryMemoryStore()
        home.add(NewMemory("Дом: ул. Ленина, 5", MemoryKind.PLACE))
        val s2 = Search()
        PlaceResolver(s2, home).resolve("Дом")
        assertEquals(listOf("ул. Ленина, 5"), s2.queries)
    }
}
