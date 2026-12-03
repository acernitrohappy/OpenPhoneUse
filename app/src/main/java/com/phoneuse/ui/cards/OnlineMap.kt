package com.phoneuse.ui.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.app.AppGraph
import com.phoneuse.app.SettingsStore
import com.phoneuse.i18n.tr
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * K29 (audit finding 11): an osmdroid map loads its tiles from tile.openstreetmap.org, which then sees the area on
 * the map (often around the user), the IP and the app. So no map is drawn, and nothing is requested, until the user
 * asks: a tap on [SHOW] for this one map, or Settings "Maps from the internet" for all of them ([SettingsStore.mapsOnline],
 * off by default). Every MapView of the app is built inside [OnlineMapGate].
 */
object OnlineMap {
    /** Whether a map may load tiles: the setting is on, or the user tapped this map's button. */
    fun shows(settingOn: Boolean, tapped: Boolean): Boolean = settingOn || tapped

    /** The button that stands in for the map. */
    val SHOW: String get() = tr("Show map — loads map tiles from the internet", "지도 보기 — 인터넷에서 지도 타일을 불러와요")

    /** The Settings switch and its line. */
    val SETTING_TITLE: String get() = tr("Maps from the internet", "인터넷 지도")
    val SETTING_SUBTITLE: String
        get() = tr(
            "Places and routine areas show their map at once. The map tiles come from OpenStreetMap, which sees the area shown and your IP address. Off: a map loads only when you tap Show map",
            "장소와 루틴 지역의 지도를 바로 보여줘요. 지도 타일은 OpenStreetMap에서 받아요. 그쪽은 보여 주는 지역과 IP 주소를 알 수 있어요. 끄면 지도 보기를 누를 때만 불러와요",
        )

    /** The setting, or "off" where the app's settings are not ready (previews). */
    internal fun setting(): Flow<Boolean> =
        runCatching { AppGraph.settings.mapsOnline }.getOrElse { flowOf(SettingsStore.MAPS_ONLINE_DEFAULT) }
}

/** Draws [map] only once [OnlineMap.shows] says so; until then a button with [OnlineMap.SHOW] fills [modifier]. */
@Composable
fun OnlineMapGate(modifier: Modifier = Modifier, map: @Composable () -> Unit) {
    val flow = remember { OnlineMap.setting() }
    val settingOn by flow.collectAsState(SettingsStore.MAPS_ONLINE_DEFAULT)
    var tapped by rememberSaveable { mutableStateOf(false) }
    if (OnlineMap.shows(settingOn, tapped)) {
        Box(modifier) { map() }
        return
    }
    Box(
        modifier
            .background(pu.surface)
            .clickable(role = Role.Button) { tapped = true }
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(OnlineMap.SHOW, color = pu.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    }
}
