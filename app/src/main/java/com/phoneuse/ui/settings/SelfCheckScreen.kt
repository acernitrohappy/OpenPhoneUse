package com.phoneuse.ui.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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
import com.phoneuse.app.SelfCheckSession
import com.phoneuse.app.SelfCheckUi
import com.phoneuse.diagnostics.Scenario
import com.phoneuse.diagnostics.SelfCheckReport
import com.phoneuse.diagnostics.SelfCheckText
import com.phoneuse.i18n.tr
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.pu

/**
 * Settings › Check and log › Self-check (GOLOS K49): its row in the Settings list, which opens [SelfCheckScreen] over
 * Settings. One line in SettingsScreen places it.
 */
@Composable
fun SelfCheckEntry() {
    val c = pu
    var open by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.lineSoft))
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClickLabel = SelfCheckText.title, onClick = { open = true })
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(SelfCheckText.title, fontSize = 15.sp, color = c.text)
            Text(SelfCheckText.entrySub, fontSize = 12.5.sp, color = c.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text("›", fontSize = 13.5.sp, color = c.textSub)
    }
    if (open) {
        Dialog(
            onDismissRequest = { open = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            SelfCheckScreen(onBack = { open = false })
        }
    }
}

/**
 * The scenarios with their status and time, «Запустить» and «Стоп», and the report with «Скопировать отчёт» and
 * «Поделиться». The check runs in [SelfCheckSession] (it goes on while Settings and Telegram are in front); leaving
 * this screen does not stop it, the Stop button here or on the overlay does. The report leaves the phone only through
 * Android's share sheet, on the user's press.
 */
@Composable
fun SelfCheckScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val c = pu
    val context = LocalContext.current
    val ui by SelfCheckSession.state.collectAsState()
    LaunchedEffect(Unit) { SelfCheckSession.load(context) }
    var sawRunning by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(ui.running) { if (ui.running) sawRunning = true }

    fun copy(text: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(SelfCheckText.shareTitle, text))
        Toast.makeText(context, SelfCheckText.copied, Toast.LENGTH_SHORT).show()
    }

    fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, SelfCheckText.shareTitle)
            .putExtra(Intent.EXTRA_TEXT, text)
        try {
            context.startActivity(Intent.createChooser(send, SelfCheckText.shareTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, e.message ?: SelfCheckText.shareTitle, Toast.LENGTH_SHORT).show()
        }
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
            IconBtn(PuIcons.Back, SelfCheckText.back, onBack)
            Text(
                SelfCheckText.title,
                Modifier.weight(1f).semantics { heading() },
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.width(44.dp))
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(SelfCheckText.intro, fontSize = 13.sp, lineHeight = 19.5.sp, color = c.textSub)
            val shape = RoundedCornerShape(14.dp)
            Column(Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(vertical = 4.dp)) {
                for (s in Scenario.entries) {
                    val r = ui.results.firstOrNull { it.scenario == s }
                    val current = ui.current == s && r == null
                    val spoken = SelfCheckText.row(s, r, current)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                            .clearAndSetSemantics { contentDescription = spoken },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(s.code, fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = c.textSub)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(s.title, fontSize = 14.sp, color = c.text)
                            r?.summary?.takeIf { it.isNotBlank() }?.let {
                                Text(it, fontSize = 12.sp, color = c.textSub, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                r != null -> "${r.mark.sign} ${SelfCheckReport.seconds(r.ms)}"
                                current -> SelfCheckText.running
                                else -> "—"
                            },
                            fontSize = 13.sp, color = c.text,
                        )
                    }
                }
            }
            // Announced by TalkBack as it changes, without moving the focus.
            ui.current?.let { s ->
                Text(
                    "${s.code} · ${s.title}: ${SelfCheckText.running}",
                    Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    fontSize = 14.sp, color = c.text,
                )
            }
            if (ui.running) {
                PuButton(SelfCheckText.stop, { SelfCheckSession.stop() }, Modifier.fillMaxWidth(), kind = ButtonKind.DANGER)
            } else {
                PuButton(
                    if (ui.report == null) SelfCheckText.start else SelfCheckText.again,
                    { SelfCheckSession.start(context) },
                    Modifier.fillMaxWidth(),
                )
                // K51: S5 alone on the CPU, to compare with the usual engine.
                PuButton(SelfCheckText.cpuModel, { SelfCheckSession.start(context, cpuModel = true) }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
                Text(SelfCheckText.cpuModelSub, fontSize = 12.sp, color = c.textSub)
                // K53: S5 alone with vision on a synthetic screen picture, to reproduce a crash on a picture (may close the app).
                PuButton(SelfCheckText.visionModel, { SelfCheckSession.start(context, visionModel = true) }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
                Text(SelfCheckText.visionModelSub, fontSize = 12.sp, color = c.textSub)
                // K62: S8, the sandbox task with the model and with code, and the model's first token.
                PuButton(SelfCheckText.speed, { SelfCheckSession.startSpeed(context) }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
                Text(SelfCheckText.speedSub, fontSize = 12.sp, color = c.textSub)
                // K77: S9 alone, the local recognition on recordings the local voice makes in memory.
                PuButton(SelfCheckText.voice, { SelfCheckSession.start(context, voiceOnly = true) }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
                Text(SelfCheckText.voiceSub, fontSize = 12.sp, color = c.textSub)
            }
            // K99: the end is said too; before, the line above only went away.
            if (finished(sawRunning, ui)) {
                Text(
                    tr("The self-check is over. The report is below.", "자체 점검이 끝났어요. 보고서는 아래에 있어요."),
                    Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    fontSize = 14.sp, color = c.text,
                )
            }
            ui.note?.let {
                Text(it, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 13.sp, color = c.text2)
            }
            val report = ui.report
            if (report != null && !ui.running) {
                PuButton(SelfCheckText.copy, { copy(report) }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
                PuButton(SelfCheckText.share, { share(report) }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
                Text(SelfCheckText.lastReport, Modifier.semantics { heading() }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                SelectionContainer {
                    Text(
                        report,
                        Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(14.dp),
                        fontSize = 12.5.sp, lineHeight = 18.sp, color = c.text, fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

/** A check seen running on this screen has ended with a report. */
private fun finished(sawRunning: Boolean, ui: SelfCheckUi): Boolean = sawRunning && !ui.running && ui.report != null
