package com.phoneuse.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.app.AppGraph
import com.phoneuse.app.AppVoice
import com.phoneuse.app.Refusals
import com.phoneuse.app.ScreenReader
import com.phoneuse.app.SpeechChannel
import com.phoneuse.app.SpeechRules
import com.phoneuse.assist.ConversationLoop
import com.phoneuse.assist.HandsFreeRun
import com.phoneuse.i18n.tr
import com.phoneuse.service.AccessState
import com.phoneuse.service.PhoneUseAccessibilityService
import com.phoneuse.service.ServiceText
import com.phoneuse.service.ServiceWatch
import com.phoneuse.ui.settings.PermissionKey
import com.phoneuse.ui.settings.Permissions
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.delay

/** The live region a screen reader reads [AppVoice.announcements] from; one in each window (the app, the panel over apps). */
@Composable
fun AnnouncerNode() {
    val latest by AppVoice.announcements.collectAsState()
    var text by remember { mutableStateOf("") }
    LaunchedEffect(latest) {
        val a = latest ?: return@LaunchedEffect
        if (!NoticeText.fresh(a, System.currentTimeMillis())) return@LaunchedEffect
        delay(APPEAR_MS) // the node must be on the screen before its words change
        text = NoticeText.spoken(a)
    }
    if (text.isEmpty()) {
        Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite })
    } else {
        Box(
            Modifier.size(1.dp).semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = text
            },
        )
    }
}

private const val APPEAR_MS = 300L

/**
 * GOLOS K92, over every screen of the app: why something did not start ([Refusals], UX-10), and for a screen reader the
 * app's own lines and the end of a task (UX-06).
 */
@Composable
fun NoticeHost(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val refusal by Refusals.shown.collectAsState()
    LaunchedEffect(Unit) {
        var startedAt = 0L
        AppGraph.runner.running.collect { running ->
            if (running) {
                startedAt = System.currentTimeMillis()
                Refusals.clear()
            } else if (startedAt != 0L) {
                val since = startedAt
                startedAt = 0L
                // A voice conversation reads its answers itself; so does the runner when reading aloud is on.
                val channel = SpeechRules.answer(ScreenReader.on(context), AppVoice.wanted() || ConversationLoop.active)
                if (channel == SpeechChannel.SCREEN_READER) {
                    HandsFreeRun.answerSince(since)?.let { AppVoice.announce(NoticeText.taskEnded(it)) }
                }
            }
        }
    }
    Column(modifier) {
        AnnouncerNode()
        refusal?.let { RefusalLine(it) }
    }
}

@Composable
private fun RefusalLine(text: String) {
    val c = pu
    val shape = RoundedCornerShape(16.dp)
    LaunchedEffect(text) {
        delay(REFUSAL_MS)
        Refusals.clear()
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(12.dp)
            .clip(shape)
            .background(c.surface)
            .border(2.dp, c.danger, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(text, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = c.text)
        PuButton(tr("Close", "닫기"), { Refusals.clear() }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
    }
}

/** Long enough to be read slowly; "Close" takes it away sooner. */
private const val REFUSAL_MS = 30_000L

/** The accessibility service now, looked at again every few seconds while the screen is up. */
@Composable
fun rememberAccessState(): AccessState {
    val context = LocalContext.current
    val connected by PhoneUseAccessibilityService.connected.collectAsState()
    val state by produceState(AccessState.STARTING, connected) {
        while (true) {
            value = ServiceWatch.state(context)
            delay(ACCESS_POLL_MS)
        }
    }
    return state
}

private const val ACCESS_POLL_MS = 3_000L

/**
 * GOLOS K92 (UX-02, UX-03): the service is off, or on and silent: on the home screen whatever the setup's state, since a
 * phone may turn it off long after the setup was finished.
 */
@Composable
fun ServiceBanner(state: AccessState, modifier: Modifier = Modifier) {
    val text = ServiceText.problem(state) ?: return
    val c = pu
    val context = LocalContext.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(2.dp, c.danger, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = c.text,
        )
        PuButton(ServiceText.OPEN, { Permissions.open(context, PermissionKey.ACCESSIBILITY) }, Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY)
    }
}
