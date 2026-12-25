package com.phoneuse.ui.home

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.phoneuse.app.AppGraph
import com.phoneuse.app.AppVoice
import com.phoneuse.app.AuthMode
import com.phoneuse.app.ReadAloud
import com.phoneuse.app.Refusals
import com.phoneuse.app.ScreenReader
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr
import com.phoneuse.model.local.LocalModel
import com.phoneuse.model.manager.CatalogModel
import com.phoneuse.model.manager.DeviceProfile
import com.phoneuse.model.manager.ModelCatalog
import com.phoneuse.model.manager.ModelManager
import com.phoneuse.model.manager.ModelSizes
import com.phoneuse.model.manager.ModelStatus
import com.phoneuse.ui.settings.AppLanguageChoice
import com.phoneuse.service.AccessState
import com.phoneuse.service.PhoneUseAccessibilityService
import com.phoneuse.service.ServiceWatch
import com.phoneuse.ui.settings.DownloadDialog
import com.phoneuse.ui.settings.ModelManagerScreen
import com.phoneuse.ui.settings.PermissionKey
import com.phoneuse.ui.settings.Permissions
import com.phoneuse.ui.settings.statusText
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.GolosSizes
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.PuRadio
import com.phoneuse.ui.theme.pu
import com.phoneuse.ui.voice.VoiceCaptionText
import com.phoneuse.ui.voice.announced
import com.phoneuse.ui.voice.rememberVoiceInput
import com.phoneuse.voice.VoiceEngines
import com.phoneuse.voice.VoicePhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** The words of the setup screen that the e2e flows and TalkBack find it by. */
object FirstRunText {
    val TITLE: String get() = tr("Let's set up Lucirion Voice", "Lucirion Voice를 설정해요")
    val SKIP: String get() = tr("Skip setup", "설정 건너뛰기")
    val NEXT: String get() = tr("Next", "다음")
    val BACK: String get() = tr("Back", "뒤로")
    val FINISH: String get() = tr("Finish", "마치기")
    val OPEN_SCREEN: String get() = tr("Open the screen", "해당 화면 열기")
    val DONE_MARK: String get() = tr("Done", "완료")
    val NOT_YET: String get() = tr("Not yet", "아직 안 됨")
    val CHECK_PHRASE: String get() = tr("Say: open settings", "말해 보세요: 설정 열어줘")
    val RUN: String get() = tr("Do it", "실행")
    val AGAIN_LATER: String get() = tr("You can come back to this in Settings › Check and log › Setup wizard.", "설정 › 확인과 기록 › 설정 마법사에서 다시 할 수 있어요.")

    /** A step's status for TalkBack and the screen: "Done: …" / "Not yet: …". */
    fun status(done: Boolean, what: String): String = (if (done) DONE_MARK else NOT_YET) + ": " + what
}

/** The step's main button while the setup speaks: kept at one place, the bottom, so it is found without sight. */
private class StepAction(val label: String, val run: () -> Unit)

/** Where a step puts its main button: in its own text, or (GOLOS K92, [pinned]) in the fixed place above Next. */
private class ActionPlace(val pinned: Boolean, val slot: MutableState<StepAction?>)

/**
 * GOLOS K36: the first-run setup, step by step. GOLOS K92: it speaks first and asks whether the owner sees the screen;
 * after «плохо вижу» every step is said ([SetupSpeech]), «Читать ответы вслух» and «Без экрана» are on, and the main
 * button stays above Next. Then language, accessibility service, voice, microphone, notifications, a spoken check, and
 * the neural network, which is optional. Each step says what it is for, checks itself on the phone (read again whenever GOLOS
 * comes back from a system screen, [resumeTick]) and opens the screen where it is done. It can be skipped as a whole
 * or step by step; Settings › Check and log opens it again. [onRunCheck] starts the heard check phrase as a task.
 */
@Composable
fun FirstRunScreen(
    resumeTick: Int,
    onRunCheck: (String) -> Boolean,
    onFinish: (completed: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = pu
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var index by rememberSaveable { mutableIntStateOf(0) }
    val step = FirstRun.steps[index]
    var heard by rememberSaveable { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var modelsOpen by rememberSaveable { mutableStateOf(false) }
    val authMode by AppGraph.settings.authMode.collectAsState(null)
    val connected by PhoneUseAccessibilityService.connected.collectAsState()
    val facts by produceState(SetupFacts(), resumeTick, refresh, authMode, modelsOpen, connected) {
        // Looked at again while the step is open: a download ends, a service stops answering, with no return to the app.
        while (true) {
            value = withContext(Dispatchers.Default) { readFacts(context, authMode) }
            delay(FACTS_POLL_MS)
        }
    }
    val shown = facts.copy(heard = heard)
    val reread: () -> Unit = { refresh++ }
    val eyesFree by AppGraph.settings.eyesFree.collectAsState(false)
    var sight by rememberSaveable { mutableStateOf<Sight?>(null) }
    // Opened again from Settings by someone who uses «Без экрана»: it speaks from the start.
    val aloud = sight == Sight.LOW || (sight == null && eyesFree)
    val place = remember(aloud) { ActionPlace(aloud, mutableStateOf(null)) }
    val finish: (Boolean) -> Unit = { completed ->
        // Without speech recognition the voice models offer comes next and speaks itself (MainActivity).
        if (aloud && facts.voiceLocal) AppVoice.speak(context, SetupSpeech.FINISHED) else ReadAloud.stop()
        onFinish(completed)
    }
    val answerSight: (Sight) -> Unit = { answer ->
        sight = answer
        ReadAloud.stop()
        if (answer == Sight.LOW) scope.launch { AppGraph.settings.setEyesFree(true) } // turns reading aloud on with it
        if (step == SetupStep.SIGHT) index++
    }
    // Each step is said on arriving; then only its status, when it changes and on coming back from a system screen.
    // With TalkBack on nothing is said here: it reads the screen (the title and the statuses are live regions).
    val status = SetupSpeech.status(step, shown)
    var saidStep by remember { mutableStateOf<SetupStep?>(null) }
    LaunchedEffect(step, status, aloud, shown.read, resumeTick) {
        if (!aloud || !shown.read || step == SetupStep.SIGHT) return@LaunchedEffect
        if (saidStep != step) {
            saidStep = step
            AppVoice.speak(context, SetupSpeech.step(step, shown))
        } else if (status != null) {
            AppVoice.speak(context, status)
        }
    }

    BackHandler {
        if (index > 0) index-- else finish(false)
    }

    Column(
        modifier
            .fillMaxSize()
            .background(c.bg)
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
    ) {
        // Top: step counter and Skip.
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(FirstRunText.TITLE, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.textSub)
                Text(FirstRun.counter(step), fontSize = 14.sp, color = c.textSub)
            }
            Box(
                Modifier
                    .heightIn(min = GolosSizes.MIN_TOUCH_DP.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { finish(false) }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(FirstRunText.SKIP, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.text)
            }
        }
        StepDots(index, shown)

        if (step == SetupStep.SIGHT) {
            SightStep(onAnswer = answerSight, modifier = Modifier.weight(1f))
        } else {
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    FirstRun.title(step),
                    Modifier.semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    },
                    fontSize = GolosSizes.TITLE_SP.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, color = c.text,
                )
                when (step) {
                    SetupStep.SIGHT -> Unit // drawn above, over the whole screen
                    SetupStep.LANGUAGE -> LanguageStep()
                    SetupStep.MODEL -> ModelStep(shown, onOpen = { modelsOpen = true }, onUsePhone = {
                        scope.launch {
                            AppGraph.settings.setAuthMode(AuthMode.LOCAL)
                            reread()
                        }
                    })
                    SetupStep.VOICE -> VoiceStep(shown, place, aloud, onOpen = { modelsOpen = true }, reread = reread)
                    SetupStep.ACCESSIBILITY -> AccessibilityStep(shown, place)
                    SetupStep.NOTIFICATIONS -> NotificationsStep(shown, place, reread)
                    SetupStep.MICROPHONE -> MicrophoneStep(shown, place, reread)
                    SetupStep.CHECK -> CheckStep(
                        shown,
                        place,
                        onHeard = { heard = it },
                        onGoTo = { index = it.ordinal },
                        onRun = { text ->
                            if (onRunCheck(text)) {
                                ReadAloud.stop()
                                onFinish(true)
                            } else {
                                Refusals.tell(context, tr("You can do that when the current task finishes", "지금 작업이 끝나면 할 수 있어요"), byVoice = true)
                            }
                        },
                    )
                }
                Text(FirstRunText.AGAIN_LATER, fontSize = 14.sp, lineHeight = 20.sp, color = c.textSub)
            }

            // GOLOS K92: the step's main button, always at the same place while the setup speaks.
            val nav = if (aloud) 96.dp else 56.dp
            place.slot.value?.let { action ->
                PuButton(
                    action.label, { action.run() }, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    height = 120.dp, radius = 18.dp, fontSize = 20, maxLines = 3,
                )
            }
            // Bottom: Back and Next (Finish on the last step).
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (index > 0) {
                    PuButton(FirstRunText.BACK, { index-- }, Modifier.weight(1f), kind = ButtonKind.OUTLINE, height = nav, fontSize = 17)
                }
                val last = index == FirstRun.steps.lastIndex
                PuButton(
                    if (last) FirstRunText.FINISH else FirstRunText.NEXT,
                    { if (last) finish(true) else index++ },
                    Modifier.weight(1f),
                    height = nav,
                    fontSize = 17,
                )
            }
        }
    }

    if (modelsOpen) {
        Dialog(onDismissRequest = { modelsOpen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            ModelManagerScreen(onBack = { modelsOpen = false }, modifier = Modifier.fillMaxSize())
        }
    }
}

private const val FACTS_POLL_MS = 3_000L

/** What each step checks, read off the main thread. */
internal fun readFacts(context: Context, mode: AuthMode?): SetupFacts = SetupFacts(
    modelInstalled = runCatching { ModelManager.installedLlm(context) != null || LocalModel.files(context).installed() != null }.getOrDefault(false),
    brainIsPhone = mode == AuthMode.LOCAL,
    voiceLocal = runCatching { VoiceEngines.of(context).canListenLocally() }.getOrDefault(false),
    readsLocally = runCatching { VoiceEngines.of(context).forSpeaking(Lang.tag) is VoiceEngines.Choice.Local }.getOrDefault(false),
    accessibility = Permissions.status(context, PermissionKey.ACCESSIBILITY).granted,
    accessibilityStuck = ServiceWatch.state(context) == AccessState.NOT_ANSWERING,
    battery = Permissions.status(context, PermissionKey.BATTERY).granted,
    notifications = Permissions.status(context, PermissionKey.NOTIFICATIONS).granted,
    notificationReading = Permissions.status(context, PermissionKey.NOTIFICATION_ACCESS).granted,
    microphone = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
    read = true,
)

/** One dot per step: green when done, a ring around the one on screen. Not read by TalkBack (the counter is). */
@Composable
private fun StepDots(index: Int, facts: SetupFacts) {
    val c = pu
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp).semantics { contentDescription = FirstRun.counter(FirstRun.steps[index]) },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FirstRun.steps.forEachIndexed { i, s ->
            val done = if (s == SetupStep.SIGHT || s == SetupStep.LANGUAGE) i < index else FirstRun.done(s, facts)
            Box(
                Modifier
                    .weight(1f)
                    .height(if (i == index) 8.dp else 6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (done) c.accent else if (i == index) c.primary else c.line),
            )
        }
    }
}

@Composable
private fun Body(text: String) {
    Text(text, fontSize = 17.sp, lineHeight = 25.sp, color = pu.text2)
}

/** "✓ Done: …" or "✗ Not yet: …", announced by TalkBack when it changes (coming back from a system screen). */
@Composable
private fun StatusLine(done: Boolean, what: String) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    val text = FirstRunText.status(done, what)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (done) c.accentSoft else c.sunken)
            .border(1.dp, if (done) c.accentBorder else c.line, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            // One node with its words: a region without text of its own is not read when the text inside changes.
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(if (done) c.accent else c.surface).border(1.dp, if (done) c.accent else c.inputBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (done) PuIcons.Check else PuIcons.Alert, null, tint = if (done) (if (c.dark) c.bg else c.surface) else c.danger, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(text, Modifier.weight(1f), fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = if (done) c.accentText else c.text)
    }
}

/** The large "Open the screen" button of a step. */
@Composable
private fun OpenButton(onClick: () -> Unit, text: String = FirstRunText.OPEN_SCREEN, kind: ButtonKind = ButtonKind.PRIMARY) {
    PuButton(text, onClick, Modifier.fillMaxWidth(), kind = kind, height = GolosSizes.MAIN_ACTION_DP.dp, radius = 18.dp, fontSize = 18, maxLines = 2)
}

/** The step's main button: in the step's text, or in the fixed place above Next while the setup speaks. */
@Composable
private fun PrimaryAction(place: ActionPlace, label: String, onClick: () -> Unit) {
    if (!place.pinned) {
        OpenButton(onClick, label)
        return
    }
    val latest by rememberUpdatedState(onClick)
    DisposableEffect(place, label) {
        val action = StepAction(label) { latest() }
        place.slot.value = action
        onDispose { if (place.slot.value === action) place.slot.value = null }
    }
}

/**
 * GOLOS K92 (UX-01): «Вы видите экран?». Two buttons, the upper and the lower half of the screen, so the lower one is
 * found without sight. The question is said by the app itself (never over TalkBack), twice; when speech recognition and
 * the microphone are already there it then listens for the answer.
 */
@Composable
private fun SightStep(onAnswer: (Sight) -> Unit, modifier: Modifier) {
    val c = pu
    val context = LocalContext.current
    val voice = rememberVoiceInput(onText = { text -> SetupSpeech.answer(text)?.let(onAnswer) })
    LaunchedEffect(Unit) {
        if (ScreenReader.on(context)) return@LaunchedEffect
        val listens = withContext(Dispatchers.Default) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
                runCatching { VoiceEngines.of(context).canListenLocally() }.getOrDefault(false)
        }
        repeat(2) {
            ReadAloud.speakAndWait(context, SetupSpeech.greeting(listens), Locale.forLanguageTag(Lang.tag))
            if (listens && !voice.state.active) voice.toggle()
            delay(ASK_AGAIN_MS)
        }
    }
    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            FirstRun.title(SetupStep.SIGHT),
            Modifier.fillMaxWidth().semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
            fontSize = GolosSizes.TITLE_SP.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, color = c.text, textAlign = TextAlign.Center,
        )
        SightButton(SetupSpeech.SEES, primary = true, Modifier.weight(1f)) { onAnswer(Sight.SEES) }
        // Larger: together with the title and the counter above, the screen's middle falls between the two.
        SightButton(SetupSpeech.LOW, primary = false, Modifier.weight(2.4f)) { onAnswer(Sight.LOW) }
    }
}

private const val ASK_AGAIN_MS = 12_000L

@Composable
private fun SightButton(text: String, primary: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (primary) c.primary else c.surface)
            .border(3.dp, c.primary, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, color = if (primary) c.onPrimary else c.text, textAlign = TextAlign.Center)
    }
}

@Composable
private fun LanguageStep() {
    val c = pu
    val context = LocalContext.current
    var chosen by remember { mutableStateOf(AppLanguageChoice.current(context)) }
    Body(tr("Lucirion Voice speaks and listens in the language you choose. Russian is the main one.", "Lucirion Voice는 고른 언어로 말하고 들어요. 기본은 러시아어예요."))
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(c.surface).border(1.dp, c.line, shape)) {
        for ((language, label) in AppLanguageChoice.OPTIONS) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .selectable(selected = language == chosen, role = Role.RadioButton) {
                        chosen = language
                        AppLanguageChoice.apply(context, language)
                    }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PuRadio(language == chosen)
                Spacer(Modifier.width(14.dp))
                Text(label, fontSize = 18.sp, color = c.text)
            }
        }
    }
    StatusLine(true, tr("screen language: ", "화면 언어: ") + languageName(chosen))
}

/** The chosen language's name; while the app follows the device, the language it shows now ("Русский"). */
private fun languageName(language: AppLanguage?): String =
    AppLanguageChoice.OPTIONS.firstOrNull { it.first == (language ?: Lang.current) }?.second ?: ""

@Composable
private fun ModelStep(facts: SetupFacts, onOpen: () -> Unit, onUsePhone: () -> Unit) {
    val context = LocalContext.current
    val advice = remember {
        runCatching {
            val profile = DeviceProfile.read(context)
            val pick = profile.recommend().model
            FirstRun.modelAdvice(profile.ramGb, pick?.title, pick?.sizeBytes?.let(ModelSizes::format))
        }.getOrDefault("")
    }
    Body(
        tr("Simple commands already work: open an app, set an alarm or a timer, call, read the screen.", "간단한 명령은 이미 돼요: 앱 열기, 알람과 타이머, 전화, 화면 읽기.") + " " +
            tr("For complex tasks you can add a neural network. On the phone nothing leaves it: no account, no internet after the download.", "복잡한 일을 하려면 신경망을 추가할 수 있어요. 휴대폰에서는 아무것도 밖으로 나가지 않아요. 계정도, 다운로드 후 인터넷도 필요 없어요."),
    )
    if (advice.isNotEmpty()) Body(advice)
    StatusLine(
        FirstRun.done(SetupStep.MODEL, facts),
        FirstRun.modelLine(facts),
    )
    if (facts.modelInstalled && !facts.brainIsPhone) {
        OpenButton(onUsePhone, tr("Think on the phone", "휴대폰에서 생각하기"))
    }
    OpenButton(onOpen, if (facts.modelInstalled) tr("Open the model manager", "모델 관리 열기") else FirstRunText.OPEN_SCREEN, if (facts.modelInstalled) ButtonKind.OUTLINE else ButtonKind.PRIMARY)
    Body(tr("Your own computer or the cloud instead: Settings › Brain.", "내 컴퓨터나 클라우드를 쓰려면: 설정 › 두뇌."))
}

@Composable
private fun VoiceStep(facts: SetupFacts, place: ActionPlace, aloud: Boolean, onOpen: () -> Unit, reread: () -> Unit) {
    val context = LocalContext.current
    // GOLOS K41: on phones with 8 GB or more, GigaAM is suggested too (accurate second pass after Vosk).
    val ramGb = remember { runCatching { DeviceProfile.read(context).ramGb }.getOrDefault(0) }
    Body(tr("To understand speech without the internet, Lucirion Voice needs speech recognition. It is downloaded once.", "인터넷 없이 말을 알아들으려면 음성 인식이 필요해요. 한 번만 내려받으면 돼요."))
    StatusLine(facts.voiceLocal, FirstRun.listeningLine(facts.voiceLocal))
    if (!facts.voiceLocal) {
        VoiceDownload(ModelCatalog.STT_VOSK_RU, aloud, reread) { size, start ->
            PrimaryAction(place, tr("Download speech recognition ($size)", "음성 인식 내려받기 ($size)"), start)
        }
    }
    Body(
        if (facts.readsLocally) {
            tr("Answers are read by the voice downloaded to this phone.", "답은 이 휴대폰에 내려받은 음성이 읽어요.")
        } else {
            tr("Answers are read by the phone's own voice, if it works without the internet. You can download a better one.", "답은 휴대폰의 음성이 읽어요(인터넷 없이 되는 경우). 더 좋은 음성을 내려받을 수도 있어요.")
        },
    )
    if (!facts.readsLocally) {
        var asking by remember { mutableStateOf(false) }
        VoiceDownload(ModelCatalog.TTS_SUPERTONIC, aloud, reread) { size, start ->
            val label = tr("Download a voice for reading ($size)", "읽어 줄 음성 내려받기 ($size)")
            // Pinned once speech recognition is there; its license limits the use, so the download is confirmed first.
            if (facts.voiceLocal) PrimaryAction(place, label) { asking = true } else OpenButton({ asking = true }, label, ButtonKind.OUTLINE)
            if (asking) {
                DownloadDialog(
                    ModelCatalog.TTS_SUPERTONIC, remember { DeviceProfile.read(context) },
                    onDownload = { wifiOnly ->
                        asking = false
                        if (wifiOnly) start() else ModelManager.start(context, ModelCatalog.TTS_SUPERTONIC, wifiOnly = false)
                    },
                    onDismiss = { asking = false },
                )
                LaunchedEffect(Unit) {
                    if (aloud) AppVoice.speak(context, tr("Download the voice, $size? Its license limits how it may be used. Download is at the bottom right of the window, Cancel is to the left of it.", "음성 $size 을(를) 내려받을까요? 라이선스에 사용 제한이 있어요. 창의 오른쪽 아래가 다운로드, 그 왼쪽이 취소예요."))
                }
            }
        }
    }
    FirstRun.accurateSpeechAdvice(ramGb, ModelCatalog.STT_GIGAAM_RU.sizeBytes?.let(ModelSizes::format))?.let { Body(it) }
    OpenButton(onOpen, tr("All voice models", "모든 음성 모델"), ButtonKind.OUTLINE)
}

/**
 * GOLOS K92 (UX-09): one voice model's download inside the setup: its button ([button] gets the size and what starts
 * it), then how it goes, and while it waits for Wi-Fi a way to use mobile data. The file itself is not in the APK.
 */
@Composable
private fun VoiceDownload(model: CatalogModel, aloud: Boolean, reread: () -> Unit, button: @Composable (size: String, start: () -> Unit) -> Unit) {
    val context = LocalContext.current
    val flow = remember(model.id) { ModelManager.work(context, model) }
    val work by flow.collectAsState(null)
    val status = remember(work) { ModelManager.status(context, model, work) }
    val idle = status is ModelStatus.NotDownloaded || status is ModelStatus.Failed
    val moving = status is ModelStatus.Waiting || status is ModelStatus.Downloading || status is ModelStatus.Verifying
    if (idle) button(ModelSizes.format(model.sizeBytes ?: 0L)) { ModelManager.start(context, model, wifiOnly = true) }
    if (moving || status is ModelStatus.Failed) Body(statusText(model, status, null))
    if (status is ModelStatus.Waiting && status.wifiOnly) {
        OpenButton(
            {
                ModelManager.cancel(context, model)
                ModelManager.start(context, model, wifiOnly = false)
            },
            tr("Download over mobile data", "모바일 데이터로 내려받기"), ButtonKind.OUTLINE,
        )
    }
    // A new phase is said, not every percent.
    val phase = when (status) {
        is ModelStatus.Waiting -> "waiting"
        is ModelStatus.Downloading -> "downloading"
        is ModelStatus.Failed -> "failed"
        ModelStatus.Ready -> "ready"
        else -> null
    }
    var before by remember(model.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(phase) {
        if (phase == "ready") reread()
        if (aloud && phase != null && (moving || before != null)) AppVoice.speak(context, statusText(model, status, null))
        before = phase ?: "idle"
    }
}

@Composable
private fun AccessibilityStep(facts: SetupFacts, place: ActionPlace) {
    val context = LocalContext.current
    val skin = remember { FirstRun.skin(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty()) }
    Body(tr("Through this service Lucirion Voice sees the screen and taps for you. In the list open Downloaded apps › Lucirion Voice and turn it on.", "이 서비스로 Lucirion Voice가 화면을 보고 대신 눌러요. 목록에서 설치된 앱 › Lucirion Voice를 열고 켜 주세요."))
    StatusLine(facts.accessibility, FirstRun.serviceLine(facts))
    PrimaryAction(place, FirstRunText.OPEN_SCREEN) { Permissions.open(context, PermissionKey.ACCESSIBILITY) }
    if (!facts.accessibility && !facts.accessibilityStuck) {
        Hint(FirstRun.restrictedHint(skin))
        OpenButton({ openAppInfo(context) }, tr("Open Lucirion Voice app info", "Lucirion Voice 앱 정보 열기"), ButtonKind.OUTLINE)
    }
    StatusLine(facts.battery, if (facts.battery) tr("battery: unrestricted", "배터리: 제한 없음") else tr("battery: Lucirion Voice may be stopped in the background", "배터리: 백그라운드에서 멈출 수 있어요"))
    if (!facts.battery) {
        Hint(FirstRun.batteryHint(skin))
        OpenButton({ Permissions.open(context, PermissionKey.BATTERY) }, tr("Battery: no restrictions", "배터리: 제한 없음"), ButtonKind.OUTLINE)
    }
}

@Composable
private fun NotificationsStep(facts: SetupFacts, place: ActionPlace, reread: () -> Unit) {
    val context = LocalContext.current
    val skin = remember { FirstRun.skin(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty()) }
    val status = FirstRun.notificationsStep(facts)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Permissions.open(context, PermissionKey.NOTIFICATIONS)
        reread()
    }
    // GOLOS K44: two separate permissions, two statuses. 1) Showing notifications.
    Body(tr("Lucirion Voice tells you the result even when it is closed, and shows Stop while it works in another app.", "Lucirion Voice를 닫아도 결과를 알려 주고, 다른 앱에서 작업하는 동안 중단 버튼을 보여 줘요."))
    StatusLine(status.showing, FirstRun.showingLine(status.showing))
    val allowShowing: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }.onFailure { Permissions.open(context, PermissionKey.NOTIFICATIONS) }
        } else {
            Permissions.open(context, PermissionKey.NOTIFICATIONS)
        }
    }
    val showingLabel = tr("Allow showing notifications", "알림 표시 허용")
    val readingLabel = tr("Open the screen: notification access", "해당 화면 열기: 알림 읽기")
    // Spoken setup: the one still missing sits in the fixed place, the first of them first.
    if (place.pinned && !status.done) {
        PrimaryAction(place, if (status.showing) readingLabel else showingLabel) {
            if (status.showing) Permissions.open(context, PermissionKey.NOTIFICATION_ACCESS) else allowShowing()
        }
    }
    OpenButton(allowShowing, showingLabel, if (status.showing) ButtonKind.OUTLINE else ButtonKind.PRIMARY)
    // 2) Reading messenger notifications: Notification access, a different system screen. Re-read on return (resumeTick).
    Body(tr("To answer “who wrote to me on WhatsApp”, Lucirion Voice needs Notification access. In the list find Lucirion Voice and turn it on. The text of notifications stays on the phone.", "“WhatsApp에서 누가 메시지 보냈어?”에 답하려면 Lucirion Voice에 알림 읽기 권한이 필요해요. 목록에서 Lucirion Voice를 찾아 켜 주세요. 알림 내용은 휴대폰 안에만 있어요."))
    StatusLine(status.reading, FirstRun.readingLine(status.reading))
    OpenButton(
        { Permissions.open(context, PermissionKey.NOTIFICATION_ACCESS) },
        readingLabel,
        if (status.reading) ButtonKind.OUTLINE else ButtonKind.PRIMARY,
    )
    if (!status.reading) Hint(FirstRun.restrictedHint(skin))
}

@Composable
private fun MicrophoneStep(facts: SetupFacts, place: ActionPlace, reread: () -> Unit) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) openAppInfo(context)
        reread()
    }
    Body(tr("Lucirion Voice listens only while the mic button is on. What you say is recognised on the phone when a voice model is downloaded.", "Lucirion Voice는 마이크 버튼이 켜져 있을 때만 들어요. 음성 모델을 내려받았다면 말은 휴대폰에서 인식돼요."))
    StatusLine(facts.microphone, FirstRun.microphoneLine(facts.microphone))
    PrimaryAction(place, FirstRunText.OPEN_SCREEN) { runCatching { ask.launch(Manifest.permission.RECORD_AUDIO) }.onFailure { openAppInfo(context) } }
}

@Composable
private fun CheckStep(facts: SetupFacts, place: ActionPlace, onHeard: (String) -> Unit, onGoTo: (SetupStep) -> Unit, onRun: (String) -> Unit) {
    val c = pu
    val voice = rememberVoiceInput(onText = { onHeard(it.trim()) })
    Body(tr("Press the mic and say: “Open settings”. Lucirion Voice will open the phone's Settings by itself.", "마이크를 누르고 “설정 열어줘”라고 말해 보세요. Lucirion Voice가 휴대폰 설정을 직접 열어요."))
    if (place.pinned) {
        val heardOk = facts.heard?.takeIf(FirstRun::isCheckPhrase)
        val label = if (voice.state.listening) HomeText.MIC_LISTENING else if (heardOk != null) FirstRunText.RUN else FirstRunText.CHECK_PHRASE
        PrimaryAction(place, label) {
            if (heardOk != null && !voice.state.active) {
                onRun(heardOk)
            } else {
                ReadAloud.stop() // the microphone must not hear the setup's own voice
                voice.toggle()
            }
        }
    }
    val missing = FirstRun.missingForTasks(facts)
    if (missing.isNotEmpty()) {
        Hint(tr("Not set up yet, a task can't work without it:", "아직 설정되지 않았어요. 이게 없으면 작업이 안 돼요:"))
        for (step in missing) OpenButton({ onGoTo(step) }, FirstRun.title(step) + " ›", ButtonKind.OUTLINE)
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BigMic(voice, size = 112, label = FirstRunText.CHECK_PHRASE)
        Text(
            if (voice.state.phase == VoicePhase.IDLE) FirstRunText.CHECK_PHRASE else VoiceCaptionText.line(voice.state),
            Modifier.fillMaxWidth().announced(voice.state.phase),
            fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center,
        )
    }
    val heard = facts.heard
    if (heard != null) {
        val ok = FirstRun.isCheckPhrase(heard)
        StatusLine(ok, if (ok) tr("heard “$heard”", "“$heard” 들었어요") else tr("heard “$heard”, not “open settings”. Try again", "“$heard”라고 들었어요. “설정 열어줘”가 아니에요. 다시 해 보세요"))
        if (ok) OpenButton({ onRun(heard) }, FirstRunText.RUN)
    }
}

@Composable
private fun Hint(text: String) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    Text(
        text,
        Modifier.fillMaxWidth().clip(shape).background(c.surface).border(1.dp, c.line, shape).padding(14.dp),
        fontSize = 16.sp, lineHeight = 23.sp, color = c.text2,
    )
}

/** GOLOS's own app info screen (restricted settings, battery, permissions). */
private fun openAppInfo(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    } catch (e: ActivityNotFoundException) {
        Refusals.tell(context, tr("Couldn't open the settings screen", "설정 화면을 열 수 없어요"))
    }
}
