package com.phoneuse.ui.settings

import android.content.ActivityNotFoundException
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.phoneuse.BuildConfig
import com.phoneuse.app.AppGraph
import com.phoneuse.i18n.tr
import com.phoneuse.speed.SpeedLog
import com.phoneuse.speed.SpeedReport
import com.phoneuse.speed.Stage
import com.phoneuse.speed.TaskProfile
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.PuColors
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.PuSwitch
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.launch
import java.io.File

/** GOLOS K62: the screen's words. */
private object SpeedText {
    val title: String get() = tr("Speed", "속도")
    val entrySub: String get() = tr("Where the time of the last tasks went", "최근 작업의 시간이 어디에 쓰였는지")
    val intro: String
        get() = tr(
            "For each task the phone keeps how long each stage took (the last 50 tasks, only numbers, on this phone). The bottleneck is the stage with the largest share.",
            "작업마다 단계별 시간을 이 휴대폰에 남겨요(최근 50개, 숫자만). 병목은 몫이 가장 큰 단계예요.",
        )
    val empty: String get() = tr("No tasks measured yet. Give Lucirion Voice a task and come back.", "아직 측정한 작업이 없어요. 작업을 맡기고 다시 와 주세요.")
    val bottleneck: String get() = tr("Bottleneck", "병목")
    val averages: String get() = tr("Average by kind", "종류별 평균")
    val last: String get() = tr("Last tasks", "최근 작업")
    val share: String get() = tr("Share the report", "보고서 공유")
    val clear: String get() = tr("Clear", "지우기")
    val phrase: String get() = tr("Include the wording", "문구 포함")
    val phraseSub: String
        get() = tr(
            "The report and this list show the first 30 characters of each task. Off: only the kind of task and numbers.",
            "보고서와 목록에 각 작업의 처음 30자를 보여요. 끄면 작업 종류와 숫자만.",
        )
    val reuse: String get() = tr("Speed-up: reuse of the context", "가속: 맥락 재사용")
    val reuseSub: String
        get() = tr(
            "The phone's model goes on in its open conversation when only older screens were shortened, instead of reading everything again. Experimental: off until checked on this phone (S8 shows the full prefills).",
            "예전 화면만 줄었을 때 휴대폰 모델이 전부 다시 읽지 않고 열린 대화를 이어가요. 실험 기능: 이 휴대폰에서 확인하기 전까지 꺼 두세요(S8이 전체 prefill을 보여 줘요).",
        )
    val short: String get() = tr("Short model replies", "짧은 모델 답")
    val shortSub: String
        get() = tr(
            "The phone's model writes only the tool call, without thinking aloud, and an action step is capped at 96 tokens. Fewer tokens to write: a shorter step. Experimental: off until checked on this phone (S8 compares the reply length).",
            "휴대폰 모델이 생각을 쓰지 않고 도구 호출만 쓰며, 동작 단계는 96토큰까지예요. 쓸 토큰이 적으면 단계가 짧아져요. 실험 기능: 이 휴대폰에서 확인하기 전까지 꺼 두세요(S8이 답 길이를 비교해요).",
        )
    val on: String get() = tr("on", "켜짐")
    val off: String get() = tr("off", "꺼짐")
    val back: String get() = tr("Back", "뒤로")
    val shareTitle: String get() = tr("Lucirion Voice speed report", "Lucirion Voice 속도 보고서")
    val other: String get() = tr("other", "기타")
}

/** Settings › Check and log › Speed: its row, which opens [SpeedScreen] over Settings (one line in SettingsScreen). */
@Composable
fun SpeedEntry() {
    val c = pu
    var open by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.lineSoft))
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClickLabel = SpeedText.title, onClick = { open = true })
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(SpeedText.title, fontSize = 15.sp, color = c.text)
            Text(SpeedText.entrySub, fontSize = 12.5.sp, color = c.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text("›", fontSize = 13.5.sp, color = c.textSub)
    }
    if (open) {
        Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            SpeedScreen(onBack = { open = false })
        }
    }
}

/** The colour of [stage]'s part of a bar (null: time no stage accounts for). */
private fun stageColor(c: PuColors, stage: Stage?): Color = when (stage) {
    Stage.MODEL -> c.accent
    Stage.READ -> c.memory
    Stage.SETTLE -> c.money
    Stage.ACTION -> c.success
    Stage.ROUTE -> c.secure
    Stage.CHECK -> c.danger
    Stage.ASR -> c.text2
    Stage.TTS -> c.textSub
    null -> c.line
}

/**
 * The last tasks with their bars, the averages by kind, the bottleneck, the two switches and «Поделиться отчётом».
 * The report leaves the phone only through Android's share sheet, on the owner's press.
 */
@Composable
fun SpeedScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val c = pu
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = AppGraph.settings
    LaunchedEffect(Unit) { runCatching { SpeedLog.attach(File(context.applicationContext.filesDir, SpeedLog.FILE)) } }
    val profiles by SpeedLog.profiles.collectAsState()
    val phrase by settings.speedPhrase.collectAsState(false)
    val reuse by settings.speedReuse.collectAsState(false)
    val short by settings.speedShort.collectAsState(false)

    fun share() {
        val header = listOf("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}")
        val text = SpeedReport.text(profiles, includePhrase = phrase, header = header)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, SpeedText.shareTitle).putExtra(Intent.EXTRA_TEXT, text)
        try {
            context.startActivity(Intent.createChooser(send, SpeedText.shareTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, e.message ?: SpeedText.shareTitle, Toast.LENGTH_SHORT).show()
        }
    }

    Column(modifier.fillMaxSize().background(c.bg).windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(PuIcons.Back, SpeedText.back, onBack)
            Text(
                SpeedText.title,
                Modifier.weight(1f).semantics { heading() },
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.width(44.dp))
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(SpeedText.intro, fontSize = 13.sp, lineHeight = 19.5.sp, color = c.textSub)
            val shape = RoundedCornerShape(14.dp)
            if (profiles.isEmpty()) {
                Text(SpeedText.empty, fontSize = 14.sp, color = c.text)
            } else {
                SpeedReport.bottleneck(profiles)?.let { b ->
                    Column(Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(14.dp)) {
                        Text("${SpeedText.bottleneck}: ${b.stage.title} — ${b.percent}%", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                        Text(SpeedReport.hint(b.stage), Modifier.padding(top = 4.dp), fontSize = 12.5.sp, lineHeight = 18.sp, color = c.text2)
                    }
                }
                Text(SpeedText.averages, Modifier.semantics { heading() }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                Column(Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(vertical = 6.dp)) {
                    for (a in SpeedReport.averages(profiles)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
                            Text(
                                "${a.route.title}: ${a.tasks} · ${SpeedReport.seconds(a.totalMs)} · ${tr("model calls", "모델 호출")} ${String.format(java.util.Locale.ROOT, "%.1f", a.modelCalls)}",
                                fontSize = 14.sp, color = c.text,
                            )
                            a.slowest?.let { Text("${SpeedText.bottleneck}: ${it.title}", fontSize = 12.sp, color = c.textSub) }
                        }
                    }
                }
                Text(SpeedText.last, Modifier.semantics { heading() }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                for (p in profiles) TaskRow(p, phrase)
                Legend()
            }
            SwitchLine(SpeedText.phrase, SpeedText.phraseSub, phrase) { v -> scope.launch { settings.setSpeedPhrase(v) } }
            SwitchLine(SpeedText.reuse, SpeedText.reuseSub, reuse) { v -> scope.launch { settings.setSpeedReuse(v) } }
            SwitchLine(SpeedText.short, SpeedText.shortSub, short) { v -> scope.launch { settings.setSpeedShort(v) } }
            if (profiles.isNotEmpty()) {
                PuButton(SpeedText.share, { share() }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
                PuButton(SpeedText.clear, { SpeedLog.clear() }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
            }
        }
    }
}

/** One task: its line and a bar of its stages (TalkBack reads the stages with their percents). */
@Composable
private fun TaskRow(p: TaskProfile, phrase: Boolean) {
    val c = pu
    val parts = SpeedReport.parts(p)
    val spoken = SpeedReport.taskLine(p, phrase) + ". " + parts.joinToString(", ") { "${it.stage?.title ?: SpeedText.other} ${it.percent}%" }
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(12.dp).clearAndSetSemantics { contentDescription = spoken },
    ) {
        Text(SpeedReport.taskLine(p, phrase), fontSize = 13.sp, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (parts.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).height(10.dp).clip(RoundedCornerShape(5.dp))) {
                for (part in parts) {
                    Box(Modifier.weight(part.ms.toFloat().coerceAtLeast(1f)).height(10.dp).background(stageColor(c, part.stage)))
                }
            }
            Text(
                parts.take(3).joinToString(" · ") { "${it.stage?.title ?: SpeedText.other} ${it.percent}%" },
                Modifier.padding(top = 4.dp), fontSize = 12.sp, color = c.textSub,
            )
        }
    }
}

/** The colours of the bars. */
@Composable
private fun Legend() {
    val c = pu
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (s in Stage.entries.toList<Stage?>() + null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(stageColor(c, s)))
                Spacer(Modifier.width(6.dp))
                Text(s?.title ?: SpeedText.other, fontSize = 11.5.sp, color = c.textSub)
            }
        }
    }
}

@Composable
private fun SwitchLine(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = c.text)
            Text(sub, Modifier.padding(top = 2.dp), fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
        }
        PuSwitch(checked, onChange, title + " " + if (checked) SpeedText.on else SpeedText.off)
    }
}
