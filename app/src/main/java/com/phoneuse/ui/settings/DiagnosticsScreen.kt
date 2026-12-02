package com.phoneuse.ui.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.phoneuse.diagnostics.AndroidDiagnostics
import com.phoneuse.diagnostics.DiagnosticReport
import com.phoneuse.diagnostics.DiagnosticStep
import com.phoneuse.diagnostics.DiagnosticText
import com.phoneuse.diagnostics.Diagnostics
import com.phoneuse.diagnostics.VoiceDiagnostics
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → "Check model and voice" (GOLOS K23): its row in the Settings list, which opens [DiagnosticsScreen]
 * over Settings. One line in SettingsScreen places it.
 */
@Composable
fun DiagnosticsEntry() {
    val c = pu
    var open by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.lineSoft))
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClickLabel = DiagnosticText.title, onClick = { open = true })
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(DiagnosticText.title, fontSize = 15.sp, color = c.text)
            Text(DiagnosticText.entrySub, fontSize = 12.5.sp, color = c.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text("›", fontSize = 13.5.sp, color = c.textSub)
    }
    if (open) {
        Dialog(
            onDismissRequest = { open = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            DiagnosticsScreen(onBack = { open = false })
        }
    }
}

/**
 * The check itself: one button starts it, each step is announced as it begins (a polite live region, so TalkBack
 * reads it without moving focus), and the report is shown on the screen. It leaves the phone only through Android's
 * share sheet when the user presses "Share the report". Leaving the screen stops the check.
 */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val c = pu
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<DiagnosticReport?>(null) }
    // A check that did not finish last time (the app closed in the middle): said at once, with the advice.
    var note by remember { mutableStateOf(AndroidDiagnostics.journal(context).last()?.let(DiagnosticText::previousStop)) }

    // The screen stays on while the check runs (it takes minutes and the phone must not sleep in the middle).
    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    // A live region speaks only when it changes, so the warning about the last check is also announced once on opening.
    LaunchedEffect(Unit) {
        note?.let { @Suppress("DEPRECATION") view.announceForAccessibility(it) }
    }

    fun start(gpu: Boolean) {
        if (running) return
        running = true
        note = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    AndroidDiagnostics.create(context).run(gpu) { step ->
                        val text = DiagnosticText.progress(step)
                        scope.launch(Dispatchers.Main) { progress = text }
                    }
                }
                report = result
                progress = DiagnosticText.progress(DiagnosticStep.DONE)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                note = DiagnosticText.stopped + (t.message ?: t.javaClass.simpleName)
            } finally {
                running = false
            }
        }
    }

    fun listen() {
        val current = report ?: return
        if (listening || running) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            note = DiagnosticText.noMicrophone
            return
        }
        val stt = AndroidDiagnostics.listener(context) ?: run {
            note = DiagnosticText.noListener
            return
        }
        listening = true
        note = DiagnosticText.listening
        scope.launch {
            try {
                val heard = VoiceDiagnostics().listen(stt)
                report = Diagnostics.withSpoken(current, heard)
                note = null
            } finally {
                stt.release()
                listening = false
            }
        }
    }

    // The one way anything leaves this screen: Android's share sheet, where the user picks the app (K23, K28).
    fun shareText(subject: String, text: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, text)
        try {
            context.startActivity(Intent.createChooser(send, subject).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            note = e.message
        }
    }

    fun share() {
        val r = report ?: return
        shareText(DiagnosticText.shareTitle, DiagnosticText.shareText(r))
    }

    Column(
        modifier
            .fillMaxSize()
            .background(c.bg)
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
    ) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(PuIcons.Back, DiagnosticText.back, onBack)
            Text(
                DiagnosticText.title,
                Modifier.weight(1f).semantics { heading() },
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.width(44.dp))
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(DiagnosticText.intro, fontSize = 13.sp, lineHeight = 19.5.sp, color = c.textSub)
            PuButton(
                if (report == null) DiagnosticText.start else DiagnosticText.again, { start(gpu = true) },
                Modifier.fillMaxWidth(), enabled = !running && !listening, loading = running,
            )
            // For phones whose GPU driver closed the app in an earlier check.
            PuButton(
                DiagnosticText.startCpu, { start(gpu = false) },
                Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE, enabled = !running && !listening,
            )
            // Announced by TalkBack as it changes, without moving the focus.
            progress?.let {
                Text(
                    it,
                    Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    fontSize = 14.sp, color = c.text,
                )
            }
            note?.let {
                Text(it, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 13.sp, color = c.text2)
            }
            report?.let { r ->
                PuButton(DiagnosticText.share, ::share, Modifier.fillMaxWidth(), enabled = !running)
                PuButton(
                    DiagnosticText.say, ::listen, Modifier.fillMaxWidth(),
                    kind = ButtonKind.OUTLINE, enabled = !running && !listening, loading = listening, maxLines = 2,
                )
                val shape = RoundedCornerShape(14.dp)
                SelectionContainer {
                    Text(
                        DiagnosticText.summary(r),
                        Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(14.dp),
                        fontSize = 13.sp, lineHeight = 19.sp, color = c.text, fontFamily = FontFamily.Monospace,
                    )
                }
            }
            // GOLOS K28: the service's state and the crash journal, readable without adb.
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.lineSoft))
            CrashJournalSection(onShare = ::shareText)
        }
    }
}
