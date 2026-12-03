package com.phoneuse.ui.cards

import com.phoneuse.app.SettingsStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K29, audit finding 11: no OpenStreetMap tiles are requested until the user taps "Show map" or turns on
 * "Maps from the internet" (off by default). Every MapView is built inside OnlineMapGate.
 */
class OnlineMapTest {
    private val root: File = listOf(File("src/main/java/com/phoneuse"), File("app/src/main/java/com/phoneuse")).first { it.isDirectory }

    private fun src(rel: String) = File(root, rel).readText()

    @Test fun mapsFromTheInternetAreOffByDefault() {
        assertFalse(SettingsStore.MAPS_ONLINE_DEFAULT)
        assertFalse(OnlineMap.shows(settingOn = SettingsStore.MAPS_ONLINE_DEFAULT, tapped = false))
    }

    @Test fun aTapOrTheSettingShowsTheMap() {
        assertTrue(OnlineMap.shows(settingOn = false, tapped = true))
        assertTrue(OnlineMap.shows(settingOn = true, tapped = false))
    }

    @Test fun theButtonSaysTilesComeFromTheInternet() {
        assertTrue(OnlineMap.SHOW, OnlineMap.SHOW.contains("internet") || OnlineMap.SHOW.contains("인터넷") || OnlineMap.SHOW.contains("интернет"))
    }

    @Test fun everyMapViewIsBuiltInsideTheGate() {
        val withMap = root.walkTopDown().filter { it.isFile && it.extension == "kt" && "MapView(ctx)" in it.readText() }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toSortedSet()
        // The two maps of the app (NetworkAuditTest lists the same files).
        assertTrue(withMap.toString(), withMap == sortedSetOf("ui/cards/PlacesCardView.kt", "ui/routines/RoutineParts.kt"))

        // The routine area map: the whole body of RadiusMap is the gate's content.
        val routine = src("ui/routines/RoutineParts.kt")
        val radius = routine.substring(routine.indexOf("fun RadiusMap("))
        assertTrue(radius.indexOf("OnlineMapGate(") in 0 until radius.indexOf("MapView(ctx)"))

        // The places card: the small map and the button that opens the large one are inside the gate.
        val places = src("ui/cards/PlacesCardView.kt")
        val card = places.substring(places.indexOf("fun PlacesCardView("), places.indexOf("private fun PlaceRow("))
        val gate = card.indexOf("OnlineMapGate(")
        assertTrue(gate >= 0)
        assertTrue(card.indexOf("PinMap(") > gate)
        assertTrue(Regex("full = true").findAll(card).all { it.range.first > gate })
        // The large map (FullMap) opens only from there.
        assertTrue(card.indexOf("FullMap(card") > gate)
    }

    @Test fun theSettingIsInSettings() {
        val settings = src("ui/settings/SettingsScreen.kt")
        assertTrue(settings.contains("settings.setMapsOnline(v)"))
        assertTrue(settings.contains("OnlineMap.SETTING_TITLE"))
    }
}
