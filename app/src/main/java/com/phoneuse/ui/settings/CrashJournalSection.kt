package com.phoneuse.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.crash.CrashEntry
import com.phoneuse.crash.CrashJournal
import com.phoneuse.crash.CrashText
import com.phoneuse.crash.ServiceStatus
import com.phoneuse.service.PhoneUseAccessibilityService
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The "Crash journal" part of the check screen (GOLOS K28): the service's state, how many records the journal has
 * and the last one in short, and three buttons. "Share" goes through the screen's share sheet ([onShare]), so the
 * user chooses where the journal goes; nothing is sent by the app.
 */
@Composable
fun CrashJournalSection(onShare: (subject: String, text: String) -> Unit) {
    val c = pu
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<CrashEntry>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var note by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf(serviceStatus()) }

    LaunchedEffect(reload) {
        entries = withContext(Dispatchers.IO) { CrashJournal.current?.entries().orEmpty() }
    }
    // The status line follows the service while the screen is open.
    LaunchedEffect(Unit) {
        while (true) {
            status = serviceStatus()
            delay(STATUS_REFRESH_MS)
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            CrashText.title, Modifier.semantics { heading() },
            fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text,
        )
        Text(CrashText.service(status), fontSize = 13.sp, color = c.text)
        Text(CrashText.intro, fontSize = 13.sp, lineHeight = 19.5.sp, color = c.textSub)
        Text(if (entries.isEmpty()) CrashText.empty else CrashText.count(entries.size), fontSize = 14.sp, color = c.text)
        entries.lastOrNull()?.let { Text(CrashText.last(it), fontSize = 13.sp, color = c.text2) }
        PuButton(
            CrashText.copy,
            {
                copy(context, CrashText.report(entries, serviceStatus()))
                note = CrashText.copied
            },
            Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE,
        )
        PuButton(CrashText.share, { onShare(CrashText.shareTitle, CrashText.report(entries, serviceStatus())) }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
        PuButton(
            CrashText.clear,
            {
                scope.launch {
                    withContext(Dispatchers.IO) { CrashJournal.current?.clear() }
                    note = CrashText.cleared
                    reload++
                }
            },
            Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE, enabled = entries.isNotEmpty(),
        )
        note?.let {
            Text(it, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 13.sp, color = c.text2)
        }
    }
}

private const val STATUS_REFRESH_MS = 2_000L

private fun serviceStatus() = ServiceStatus(
    PhoneUseAccessibilityService.connected.value,
    PhoneUseAccessibilityService.connections.get(),
    PhoneUseAccessibilityService.lastEventAt,
)

private fun copy(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(CrashText.shareTitle, text))
}
