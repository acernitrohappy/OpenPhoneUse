package com.phoneuse.ui.settings

import com.phoneuse.understand.UnderstandScheduler
import com.phoneuse.understand.UnderstandText
import com.phoneuse.i18n.tr
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.phoneuse.chat.ChatExport
import com.phoneuse.ui.cards.OnlineMap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color
import com.phoneuse.app.AssistAction
import com.phoneuse.app.ControlSpeed
import com.phoneuse.app.FontSize
import com.phoneuse.app.InstructionMode
import com.phoneuse.app.QuietHours
import com.phoneuse.app.ScreenContent
import com.phoneuse.app.UnfoldedLayout
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.BuildConfig
import com.phoneuse.agent.AnswerLength
import com.phoneuse.agent.Personalization
import com.phoneuse.app.AuthMode
import com.phoneuse.app.ReasoningEffort
import com.phoneuse.app.ModelProviders
import com.phoneuse.app.SettingsStore
import com.phoneuse.app.ThemeMode
import com.phoneuse.ui.chat.DeleteDialog
import com.phoneuse.ui.chat.EFFORT_OPTIONS
import com.phoneuse.ui.chat.FAST_MODE_LABEL
import com.phoneuse.ui.chat.REASONING_EFFORT_LABEL
import com.phoneuse.ui.chat.modelDisplayName
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.MonoStyle
import com.phoneuse.ui.theme.PlexSans
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.PuRadio
import com.phoneuse.ui.theme.PuSwitch
import com.phoneuse.ui.theme.Segmented
import com.phoneuse.ui.theme.pu
import com.phoneuse.ui.home.Brain
import com.phoneuse.voice.RecognitionModeStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Who the app talks to the model as. */
data class AccountInfo(
    val mode: AuthMode = AuthMode.CHATGPT,
    val chatGptSignedIn: Boolean = false,
    val email: String? = null,
    val hasApiKey: Boolean = false,
    /** The sign-in was granted the ChatGPT plan's scope; without it it is only an identity. */
    val planEnabled: Boolean = false,
    /** [AuthMode.COMPATIBLE]'s saved server; empty when none. */
    val compatibleBaseUrl: String = "",
    /** A model is chosen (or the server's one listed model is used); a compatible server has no default. */
    val hasModel: Boolean = true,
) {
    /** The drawer's line under 설정. */
    val summary: String
        get() = when (mode) {
            AuthMode.CHATGPT -> if (chatGptSignedIn) tr("Signed in to ChatGPT", "ChatGPT 로그인됨") + (email?.let { " · $it" } ?: "") else tr("Sign-in needed", "로그인이 필요해요")
            AuthMode.API_KEY -> if (hasApiKey) tr("Using API key", "API 키 사용 중") else tr("Enter an API key", "API 키를 넣어 주세요")
            AuthMode.CLAUDE, AuthMode.GROK, AuthMode.GEMINI -> ModelProviders.label(mode) + " · " +
                if (hasApiKey) tr("Using API key", "API 키 사용 중") else tr("Enter an API key", "API 키를 넣어 주세요")
            AuthMode.COMPATIBLE -> ModelProviders.label(mode) + " · " + when {
                compatibleBaseUrl.isBlank() -> tr("Enter the server address", "서버 주소를 넣어 주세요")
                !hasModel -> tr("Choose a model", "모델을 골라 주세요")
                else -> com.phoneuse.app.CompatibleEndpoints.displayHost(compatibleBaseUrl)
            }
            AuthMode.LOCAL -> ModelProviders.localLabel()
        }
}

val THEME_OPTIONS get() = listOf(ThemeMode.SYSTEM to tr("Follow system", "시스템 따라"), ThemeMode.LIGHT to tr("Light", "라이트"), ThemeMode.DARK to tr("Dark", "다크"))

/**
 * The Settings board, limited to what works today: account, AI, phone permissions, phone-control locks,
 * theme, delete all conversations, version. [resumeTick] changes whenever the activity resumes, so
 * permission states are re-read after returning from system settings.
 */
@Composable
fun SettingsScreen(
    settings: SettingsStore,
    http: OkHttpClient,
    account: AccountInfo,
    model: String,
    fast: Boolean,
    effort: ReasoningEffort,
    theme: ThemeMode,
    resumeTick: Int,
    webSearch: Boolean,
    memory: MemorySettings,
    onAccountChanged: () -> Unit,
    onOpenModelSheet: () -> Unit,
    onOpenUsage: () -> Unit,
    onOpenMemory: () -> Unit,
    /** Wipes everything; returns the line to show (what failed, if anything). */
    onDeleteAll: suspend () -> String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Board Connectors; [connectorsSummary] is its sub line (what is connected). */
    onOpenConnectors: () -> Unit = {},
    connectorsSummary: String = "",
    /** Board Digest (알림 요약). */
    onOpenDigest: () -> Unit = {},
    /** Board NudgeSettings (알아서 챙기기). */
    onOpenNudges: () -> Unit = {},
    /**
     * "대화 내보내기": writes the JSON into the document the user created in the system file picker; throws when it
     * could not. K29 (audit finding 19): a warning comes first, and the user picks the place (no shared Downloads).
     */
    onExport: suspend (Uri) -> Unit = { error("export unavailable") },
    /** How many conversations a retention of this many days would delete right now (asked before shortening). */
    countExpired: suspend (Int) -> Int = { 0 },
    /** GOLOS K36: Settings › Check and log › Setup wizard. */
    onOpenSetup: () -> Unit = {},
) {
    val c = pu
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var permissions by remember { mutableStateOf(Permissions.check(context)) }
    LaunchedEffect(resumeTick) { permissions = Permissions.check(context) }
    var themeDialog by remember { mutableStateOf(false) }
    var deleteAllDialog by remember { mutableStateOf(false) }
    var styleDialog by remember { mutableStateOf(false) }
    var aboutDialog by remember { mutableStateOf(false) }
    var choice by rememberSaveable { mutableStateOf<Choice?>(null) }
    var permissionsOpen by rememberSaveable { mutableStateOf(false) }
    var licensesOpen by rememberSaveable { mutableStateOf(false) }
    var skillsOpen by rememberSaveable { mutableStateOf(false) } // GOLOS K59
    var localModelOpen by rememberSaveable { mutableStateOf(false) }
    var modelManagerOpen by rememberSaveable { mutableStateOf(false) }
    var pcBrainOpen by rememberSaveable { mutableStateOf(false) }
    var cloudOpen by rememberSaveable { mutableStateOf(false) }
    var headsetOpen by rememberSaveable { mutableStateOf(false) }
    var appLanguage by remember { mutableStateOf(AppLanguageChoice.current(context)) }
    var exporting by remember { mutableStateOf(false) }
    var exportWarning by remember { mutableStateOf(false) }
    // The system file picker: the user chooses where the open file goes (Storage Access Framework).
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ChatExport.MIME)) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        exporting = true
        scope.launch {
            val message = try {
                onExport(uri)
                tr("Chats exported", "대화를 내보냈어요")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tr("Couldn't export", "내보내지 못했어요")
            } finally {
                exporting = false
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    // A shorter retention that would delete conversations at once: (days, how many) until confirmed.
    var shorten by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val modelAuto by settings.modelAuto.collectAsState(true)
    val retention by settings.retentionDays.collectAsState(0)
    val journalDays by settings.journalDays.collectAsState(com.phoneuse.app.SettingsStore.DEFAULT_JOURNAL_DAYS)
    val confirmSend by settings.confirmSend.collectAsState(true)
    val riskJudge by settings.riskJudge.collectAsState(true)
    val understand by settings.understandNotifications.collectAsState(true)
    val assistAction by settings.assistAction.collectAsState(AssistAction.SUGGEST)
    val speed by settings.controlSpeed.collectAsState(ControlSpeed.NORMAL)
    val summaryMinute by settings.summaryMinute.collectAsState(SettingsStore.DEFAULT_SUMMARY_MINUTE)
    val quiet by settings.quietHours.collectAsState(QuietHours())
    val fontSize by settings.fontSize.collectAsState(FontSize.DEFAULT)
    val unfolded by settings.unfoldedLayout.collectAsState(UnfoldedLayout.SIDE_BY_SIDE)
    val voice by settings.voiceLanguage.collectAsState(SettingsStore.DEFAULT_VOICE_LANGUAGE)
    val readAloud by settings.readAloud.collectAsState(false)
    val eyesFree by settings.eyesFree.collectAsState(false) // GOLOS K65
    val voiceConfirm by settings.voiceConfirm.collectAsState(true)
    val localVoiceOnly by settings.localVoiceOnly.collectAsState(SettingsStore.LOCAL_VOICE_ONLY_DEFAULT)
    // GOLOS K41: Voice → Recognition, kept in its own small preferences file (voice/RecognitionModeStore).
    val recognitionStore = remember { RecognitionModeStore(context) }
    var recognition by remember { mutableStateOf(recognitionStore.mode) }
    var endPause by remember { mutableStateOf(recognitionStore.endPause) } // GOLOS K73
    val screenContent by settings.screenContent.collectAsState(ScreenContent.ALL)
    val instructionMode by settings.instructionMode.collectAsState(InstructionMode.AUTO)
    val cloudAllowed by settings.cloudAllowed.collectAsState(false)
    val cloudTasks by settings.cloudTasks.collectAsState(0) // GOLOS K42
    val quickCommands by settings.quickCommands.collectAsState(true) // GOLOS K43
    val mapsOnline by settings.mapsOnline.collectAsState(SettingsStore.MAPS_ONLINE_DEFAULT)
    var cloudDialog by remember { mutableStateOf(false) }

    if (permissionsOpen) {
        BackHandler { permissionsOpen = false }
        PermissionsPage(permissions, onBack = { permissionsOpen = false }, modifier = modifier)
        return
    }
    if (licensesOpen) {
        BackHandler { licensesOpen = false }
        LicensesPage(onBack = { licensesOpen = false }, modifier = modifier)
        return
    }
    if (skillsOpen) {
        BackHandler { skillsOpen = false }
        SkillsPage(onBack = { skillsOpen = false }, modifier = modifier)
        return
    }
    if (localModelOpen) {
        BackHandler { localModelOpen = false }
        LocalModelScreen(onBack = { localModelOpen = false }, modifier = modifier)
        return
    }
    if (modelManagerOpen) {
        BackHandler { modelManagerOpen = false }
        ModelManagerScreen(onBack = { modelManagerOpen = false }, modifier = modifier)
        return
    }
    if (pcBrainOpen) {
        BackHandler { pcBrainOpen = false }
        PcBrainScreen(onBack = { pcBrainOpen = false }, modifier = modifier) // GOLOS K37
        return
    }
    if (headsetOpen) {
        BackHandler { headsetOpen = false }
        HeadsetScreen(onBack = { headsetOpen = false }, modifier = modifier) // GOLOS K40
        return
    }
    if (cloudOpen) {
        BackHandler { cloudOpen = false }
        CloudPage(
            settings, http, account, cloudAllowed, scope = scope, onAccountChanged = onAccountChanged, onOpenUsage = onOpenUsage,
            onBack = { cloudOpen = false }, modifier = modifier,
        )
        return
    }
    // Read again whenever the screen comes back (after the local model screen, or from the background).
    val localModel = remember(resumeTick, localModelOpen, modelManagerOpen) { com.phoneuse.model.local.LocalModel.files(context).installed() }

    Column(
        modifier
            .fillMaxSize()
            .background(c.bg)
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)),
    ) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(PuIcons.Back, tr("Back", "뒤로"), onBack)
            Text(tr("Settings", "설정"), Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center)
            Spacer(Modifier.width(44.dp))
        }

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
        ) {
            // GOLOS K36: where GOLOS thinks comes first: the phone, the owner's computer, or the cloud (by permission).
            // The cloud providers (ChatGPT, OpenAI key, Claude, Grok, Gemini) are on their own page, CloudPage.
            Section(Brain.SECTION)
            BrainCard(
                settings, account, scope = scope, onAccountChanged = onAccountChanged, cloudAllowed = cloudAllowed,
                localModel = localModel?.name, onOpenLocalModel = { localModelOpen = true }, onOpenCloud = { cloudOpen = true },
            )
            Spacer(Modifier.height(10.dp))
            Group {
                // An OpenAI-compatible server has no default to follow: until one is picked there is nothing to show.
                val modelValue = when {
                    model.isBlank() -> tr("Choose", "골라 주세요")
                    modelAuto && account.mode != AuthMode.COMPATIBLE -> tr("Auto · ", "자동 · ") + modelDisplayName(model)
                    else -> modelDisplayName(model)
                }
                ValueRow(tr("Default model", "기본 모델"), modelValue, onClick = onOpenModelSheet, first = true)
                // OpenAI's fast mode is a cloud setting: shown only while the cloud is allowed.
                if (cloudAllowed && ModelProviders.supportsFast(account.mode)) SwitchRow(FAST_MODE_LABEL, tr("Faster answers, uses your plan or credits faster", "답이 빨라지고 요금제나 크레딧을 더 빨리 써요"), fast) { v -> scope.launch { settings.setFastMode(v) } }
                ValueRow(REASONING_EFFORT_LABEL, EFFORT_OPTIONS.first { it.first == effort }.second, onClick = onOpenModelSheet)
                // The model file on this phone (K07).
                ValueRow(ModelProviders.localLabel(), localModel?.name ?: tr("Not set", "없음"), onClick = { localModelOpen = true })
                // The model manager (K11): suggests a model for this phone, downloads it on the user's yes.
                SubRow(tr("Download a model", "모델 다운로드"), tr("Gemma 4 for this phone, from Hugging Face", "이 휴대폰에 맞는 Gemma 4, Hugging Face에서"), onClick = { modelManagerOpen = true })
                // GOLOS K37: the owner's computer as the model (pc/README.md); the phone's model when it is away.
                SubRow(com.phoneuse.app.PcBrain.LABEL, tr("Lucirion Voice PC on your Wi-Fi: a faster brain", "집 Wi-Fi의 Lucirion Voice PC: 더 빠른 두뇌"), onClick = { pcBrainOpen = true })
                // GOLOS K31: the agent prompt (compact for local models by default).
                ValueRow(tr("Instruction", "지시문"), label(INSTRUCTION_LABELS, instructionMode), onClick = { choice = Choice.INSTRUCTION })
                SwitchRow(tr("Web search", "웹 검색"), tr("Looks things up on the web when needed and shows sources", "필요하면 웹에서 찾아보고 출처를 보여줘요"), webSearch) { v -> scope.launch { settings.setWebSearch(v) } }
                // GOLOS K43: simple requests are done by the code at once, without the model and the network.
                SwitchRow(
                    tr("Quick commands without the neural network", "신경망 없이 빠른 명령"),
                    tr(
                        "Open an app, an alarm, a timer, new messages, a call (with its card), the time and the date are done at once on the phone, without the model and without the internet",
                        "앱 열기, 알람, 타이머, 새 메시지, 전화(확인 카드와 함께), 시간과 날짜는 모델과 인터넷 없이 휴대폰에서 바로 해요",
                    ),
                    quickCommands,
                ) { v -> scope.launch { settings.setQuickCommands(v) } }
                // GOLOS K59: the skills (built-in and the user's own), each saved one with its delete button.
                SubRow(tr("Skills", "스킬"), tr("Known paths done without the model; yours can be deleted", "모델 없이 하는 알려진 경로; 내 스킬은 지울 수 있어요"), onClick = { skillsOpen = true })
                SubRow(Brain.CLOUD.title, CloudText.rowSub(account.mode, cloudAllowed), onClick = { cloudOpen = true })
            }

            Section(tr("Voice", "음성"))
            Group {
                ValueRow(tr("Speak by voice", "음성으로 말하기"), label(VOICE_LABELS, voice), onClick = { choice = Choice.VOICE }, first = true)
                SwitchRow(tr("Read answers aloud", "답 소리 내어 읽기"), tr("Reads the answer when a task finishes", "작업이 끝나면 답을 읽어 줘요"), readAloud) { v -> scope.launch { settings.setReadAloud(v) } }
                // GOLOS K65: for using the phone without looking at it.
                SwitchRow(
                    tr("Without the screen", "화면 없이"),
                    tr(
                        "For using the phone without looking: every answer is read aloud, short and without emoji, and after an action the new screen is described briefly. Say «what is on the screen», «read all», «tap …», «open the third», «back»",
                        "화면을 보지 않고 쓰기: 모든 답을 짧게, 이모지 없이 읽어 주고, 동작 뒤에는 새 화면을 짧게 설명해요. «화면에 뭐가 있어», «전부 읽어», «… 눌러», «세 번째 열어», «뒤로»라고 말하세요",
                    ),
                    eyesFree,
                ) { v -> scope.launch { settings.setEyesFree(v) } }
                // On by default and apart from "Read answers aloud": the user may not see the screen.
                SwitchRow(
                    tr("Voice confirmation", "음성으로 확인"),
                    tr("Reads out what needs your OK and listens for yes, no or stop. The buttons still work. Routines speak only while the screen is on or headphones are connected", "확인이 필요한 일을 소리 내어 읽고 네, 아니요, 멈춰를 들어요. 버튼도 그대로 쓸 수 있어요. 루틴은 화면이 켜져 있거나 이어폰이 연결됐을 때만 말해요"),
                    voiceConfirm,
                ) { v -> scope.launch { settings.setVoiceConfirm(v) } }
                // GOLOS K12: off by default. On: the system recognizer and voice are never used, only downloaded models.
                SwitchRow(
                    tr("Only local voice", "휴대폰 음성만 사용"),
                    tr(
                        "Speech is recognised and read only by the voice models downloaded to this phone, never by the system's voice services. Without a voice model, voice input is off until you download one",
                        "이 휴대폰에 내려받은 음성 모델로만 말을 알아듣고 읽어요. 시스템 음성 서비스는 쓰지 않아요. 음성 모델이 없으면 내려받을 때까지 음성 입력을 쓸 수 없어요",
                    ),
                    localVoiceOnly,
                ) { v -> scope.launch { settings.setLocalVoiceOnly(v) } }
                ValueRow(tr("Recognition", "음성 인식"), label(RECOGNITION_LABELS, recognition), onClick = { choice = Choice.RECOGNITION })
                ValueRow(tr("Pause at the end of a phrase", "말 끝의 멈춤"), label(END_PAUSE_LABELS, endPause), onClick = { choice = Choice.END_PAUSE })
                // GOLOS K36: the voice models (Vosk, T-one, GigaAM, Supertonic) in the same model manager.
                SubRow(tr("Voice models", "음성 모델"), tr("Vosk, T-one, GigaAM, Supertonic: on this phone", "Vosk, T-one, GigaAM, Supertonic: 이 휴대폰에서"), onClick = { modelManagerOpen = true })
                // GOLOS K40: the headset's microphone and button.
                SubRow(HeadsetText.TITLE, HeadsetText.ROW_SUB, onClick = { headsetOpen = true })
            }

            Section(tr("Security and privacy", "보안과 개인정보"))
            Group {
                // Money, security and deletion are the user's always-confirm scope.
                LockRow(tr("Confirm before payments and transfers", "결제 · 송금 전 확인"), first = true)
                LockRow(tr("You enter passwords yourself", "비밀번호 입력은 직접"))
                LockRow(tr("Confirm before deleting", "삭제 전 확인"))
                // Sending is always confirmed (messages, mail, posts); the switch below covers phone changes only.
                LockRow(tr("Confirm before sending messages and mail", "메시지 · 메일 보내기 전 확인"))
                SwitchRow(
                    tr("Confirm before changing alarms and reminders", "알람 · 알림 예약 바꾸기 전 확인"),
                    tr("Asks before changing alarms, reminders or contacts. An alarm or timer you asked for yourself goes ahead without asking. Off: still confirms in tasks that read SMS or outside content. Sending always asks", "알람·알림 예약·연락처를 바꾸기 전에 물어봐요. 직접 요청한 알람·타이머는 묻지 않고 진행해요. 꺼도 문자(SMS)나 외부 내용을 읽은 작업에서는 확인해요. 보내기는 항상 확인해요"),
                    confirmSend,
                ) { v -> scope.launch { settings.setConfirmSend(v) } }
                SwitchRow(
                    tr("AI safety check", "AI 안전 검사"),
                    tr("The AI judges from the screen whether a step pays, sends or deletes, and asks you then. Off: keyword checks only", "AI가 조작하면서 화면을 보고 결제·전송·삭제인지 직접 판단해 그때 확인을 받아요. 끄면 키워드 검사만 해요"),
                    riskJudge,
                ) { v -> scope.launch { settings.setRiskJudge(v) } }
                ValueRow(tr("Press and hold side button", "측면 버튼 길게 누르기"), label(ASSIST_LABELS, assistAction), onClick = { choice = Choice.ASSIST })
                ValueRow(tr("Control speed", "조작 속도"), label(SPEED_LABELS, speed), onClick = { choice = Choice.SPEED })
                // K08: off by default; turning it on shows what goes to the provider first.
                SwitchRow(CloudPrivacyText.TITLE, CloudPrivacyText.SUBTITLE, cloudAllowed) { v ->
                    if (v) {
                        cloudDialog = true
                    } else {
                        scope.launch { settings.setCloudAllowed(false) }
                    }
                }
                // GOLOS K42: every task that went to a cloud model, the hybrid brain's included.
                ValueRow(com.phoneuse.privacy.HybridBrain.COUNTER_TITLE, cloudTasks.toString(), onClick = { cloudOpen = true })
                ValueRow(tr("Screen content sent to the model", "모델에 보내는 화면 내용"), label(SCREEN_LABELS, screenContent), onClick = { choice = Choice.SCREEN })
                // K29 (audit finding 11): off by default; maps load only after a tap on "Show map".
                SwitchRow(OnlineMap.SETTING_TITLE, OnlineMap.SETTING_SUBTITLE, mapsOnline) { v -> scope.launch { settings.setMapsOnline(v) } }
                // K08: the analysis runs only on the local model; a cloud provider gets no notification text.
                SwitchRow(UnderstandText.TITLE, if (account.mode == AuthMode.LOCAL) UnderstandText.subtitle(account.mode) else CloudPrivacyText.UNDERSTAND_LOCAL_ONLY, understand) { v ->
                    scope.launch { UnderstandScheduler.setEnabled(context, v) }
                }
                val missing = permissions.count { !it.granted }
                ValueRow(
                    tr("Phone permissions", "폰 권한"),
                    if (missing == 0) tr("All allowed", "모두 허용") else tr("$missing needed", "${missing}개 필요"),
                    onClick = { permissionsOpen = true },
                    sub = tr("Accessibility, files, notifications, location", "접근성, 파일, 알림, 위치"),
                    dot = if (missing == 0) c.success else c.accentText,
                )
                RowDivider(false)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        // The warning first; the picker opens only after "Choose where to save".
                        .clickable(role = Role.Button, enabled = !exporting) { exportWarning = true }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tr("Export chats", "대화 내보내기"), Modifier.weight(1f), fontSize = 15.sp, color = c.text)
                    Text(if (exporting) tr("Saving…", "저장 중…") else "JSON ›", fontSize = 13.5.sp, color = c.textSub)
                }
                RowDivider(false)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable(role = Role.Button) { deleteAllDialog = true }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tr("Delete all chats and memory", "모든 대화와 기억 삭제"), fontSize = 15.sp, color = c.danger)
                }
            }

            Section(tr("Memory", "기억"))
            Group {
                SubRow(
                    tr("Manage memory", "메모리 관리"),
                    if (memory.enabled) tr("${memory.count} things remembered", "기억하고 있는 것 ${memory.count}개") else tr("Off · ${memory.count} things remembered", "꺼짐 · 기억하고 있는 것 ${memory.count}개"),
                    onClick = onOpenMemory,
                    first = true,
                )
                SwitchRow(tr("Use memory", "기억 사용"), tr("Uses what it remembered when answering", "답할 때 기억해 둔 것을 참고해요"), memory.enabled) { v -> scope.launch { settings.setMemoryEnabled(v) } }
                SwitchRow(
                    tr("Remember from chats automatically", "대화에서 자동으로 기억"),
                    tr("Saves new things you share, like family, places and tastes", "가족, 장소, 취향처럼 새로 알려준 것을 저장해요"),
                    memory.autoRemember,
                    enabled = memory.enabled,
                ) { v -> scope.launch { settings.setAutoRemember(v) } }
                ValueRow(tr("Keep chat history", "대화 기록 보관"), label(RETENTION_LABELS, retention), onClick = { choice = Choice.RETENTION })
                ValueRow(tr("Keep message journal", "메시지 기록 보관"), label(JOURNAL_LABELS, journalDays), onClick = { choice = Choice.JOURNAL })
                SubRow(tr("Tone and name", "말투와 호칭"), styleSummary(memory.personalization), onClick = { styleDialog = true })
                SubRow(
                    tr("Tell me about you", "나에 대해 알려주기"),
                    memory.personalization.about.trim().ifEmpty { tr("Job, where you live, interests", "직업, 사는 곳, 관심사") },
                    onClick = { aboutDialog = true },
                )
            }

            Section(tr("Check and log", "확인과 기록"))
            Group {
                // GOLOS K36: the first-run setup again, step by step.
                SubRow(tr("Setup wizard", "설정 마법사"), tr("Model, voice, accessibility service, permissions, a spoken check", "모델, 음성, 접근성 서비스, 권한, 음성 확인"), onClick = onOpenSetup, first = true)
                DiagnosticsEntry() // GOLOS K23: "Check model and voice"
                SelfCheckEntry() // GOLOS K49: "Self-check"
                SpeedEntry() // GOLOS K62: "Speed"
                SubRow(tr("Usage", "사용량"), tr("Requests and tokens of the cloud providers", "클라우드 제공자의 요청과 토큰"), onClick = onOpenUsage)
            }

            Section(tr("Connections", "연결"))
            Group {
                SubRow(tr("Connectors", "커넥터"), connectorsSummary.ifEmpty { tr("Google, Notion, MCP servers", "Google, Notion, MCP 서버") }, onClick = onOpenConnectors, first = true)
            }

            Section(tr("Notifications and routines", "알림과 루틴"))
            Group {
                SubRow(tr("Notification summary", "알림 요약"), tr("Sorts incoming notifications into replies, money and parcels", "받은 알림을 답장 필요 · 돈 · 택배로 묶어 봐요"), onClick = onOpenDigest, first = true)
                SubRow(tr("Proactive help", "알아서 챙기기"), tr("Tells you before you ask · briefing, leaving, replies, anniversaries", "물어보기 전에 먼저 알려줘요 · 브리핑, 출발, 답장, 기념일"), onClick = onOpenNudges)
                ValueRow(tr("Daily summary", "오늘 요약 받기"), summaryLabel(summaryMinute), onClick = { choice = Choice.SUMMARY }, mono = summaryMinute >= 0)
                ValueRow(tr("Quiet hours", "방해하지 않는 시간"), quietLabel(quiet), onClick = { choice = Choice.QUIET }, mono = quiet.on)
            }

            Section(tr("Display", "화면"))
            Group {
                ValueRow(tr("Theme", "테마"), THEME_OPTIONS.first { it.first == theme }.second, onClick = { themeDialog = true }, first = true)
                ValueRow(tr("App language", "앱 언어"), label(AppLanguageChoice.OPTIONS, appLanguage), onClick = { choice = Choice.LANGUAGE })
                ValueRow(tr("Text size", "글자 크기"), label(FONT_LABELS, fontSize), onClick = { choice = Choice.FONT })
                ValueRow(tr("On the unfolded screen", "펼친 화면에서"), label(UNFOLDED_LABELS, unfolded), onClick = { choice = Choice.UNFOLDED })
            }

            Section(tr("About", "정보"))
            Group {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tr("Version", "버전"), Modifier.weight(1f), fontSize = 15.sp, color = c.text)
                    Text(BuildConfig.VERSION_NAME, style = MonoStyle, fontSize = 13.5.sp, color = c.textSub)
                }
                SubRow(tr("Open-source licenses", "오픈소스 라이선스"), tr("Libraries bundled in this app", "이 앱에 들어 있는 라이브러리"), onClick = { licensesOpen = true })
            }
        }
    }

    if (themeDialog) {
        AlertDialog(
            onDismissRequest = { themeDialog = false },
            containerColor = c.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text(tr("Theme", "테마"), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.text) },
            text = {
                Column {
                    for ((mode, label) in THEME_OPTIONS) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .selectable(selected = mode == theme, role = Role.RadioButton) {
                                    scope.launch { settings.setThemeMode(mode) }
                                    themeDialog = false
                                }
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PuRadio(mode == theme)
                            Spacer(Modifier.width(12.dp))
                            Text(label, fontSize = 15.sp, color = c.text)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { themeDialog = false }) { Text(tr("Close", "닫기"), color = c.text) }
            },
        )
    }
    choice?.let { open ->
        val close = { choice = null }
        when (open) {
            Choice.RETENTION -> ChoiceDialog(
                tr("Keep chat history", "대화 기록 보관"), RETENTION_LABELS, retention, close,
                note = tr("Chats older than this, counted from the last message, are cleared every day. Deleted chats can't be restored.", "마지막 대화 뒤로 이 기간이 지난 대화는 매일 정리돼요. 지운 대화는 되돌릴 수 없어요."),
            ) { v ->
                scope.launch {
                    val shorter = v > 0 && (retention <= 0 || v < retention)
                    val count = if (shorter) countExpired(v) else 0
                    if (count > 0) shorten = v to count else settings.setRetentionDays(v)
                }
            }
            Choice.JOURNAL -> ChoiceDialog(
                tr("Keep message journal", "메시지 기록 보관"), JOURNAL_LABELS, journalDays, close,
                note = tr(
                    "Messages from notifications (WhatsApp, Telegram, SMS, mail) stay on this phone, encrypted, for this long. One-time codes, passwords and bank notices are never kept.",
                    "알림으로 받은 메시지(WhatsApp, 텔레그램, 문자, 메일)는 이 기간 동안 휴대폰 안에 암호화되어 보관돼요. 인증번호, 비밀번호, 은행 알림은 보관하지 않아요.",
                ),
            ) { v -> scope.launch { settings.setJournalDays(v) } }
            Choice.ASSIST -> ChoiceDialog(
                tr("Press and hold side button", "측면 버튼 길게 누르기"), ASSIST_LABELS, assistAction, close,
                note = tr("‘Ideas for this screen’ sends the text on screen to a light model, which suggests things to do. Nothing happens before you press.", "‘이 화면으로 할 일’은 지금 화면의 글자를 가벼운 모델에 보내 할 만한 일을 골라 줘요. 누르기 전에는 아무것도 하지 않아요."),
            ) { v -> scope.launch { settings.setAssistAction(v) } }
            Choice.SPEED -> ChoiceDialog(
                tr("Control speed", "조작 속도"), SPEED_LABELS, speed, close,
                note = tr("How long it waits for the screen to change. If it keeps mis-tapping on a slow phone or app, try ‘Slow’.", "화면이 바뀌기를 기다리는 시간이에요. 느린 폰이나 앱에서 자꾸 헛누르면 ‘천천히’로 바꿔 보세요."),
            ) { v -> scope.launch { settings.setControlSpeed(v) } }
            Choice.SUMMARY -> ChoiceDialog(
                tr("Daily summary", "오늘 요약 받기"), SUMMARY_OPTIONS.map { it to summaryLabel(it) }, summaryMinute, close,
                note = tr("Counts the day's notifications as replies, money and parcels.", "하루 동안 온 알림을 답장 필요 · 돈 · 택배로 세어 알려줘요."),
            ) { v -> scope.launch { settings.setSummaryMinute(v) } }
            Choice.QUIET -> ChoiceDialog(
                tr("Quiet hours", "방해하지 않는 시간"), QUIET_OPTIONS.map { it to quietLabel(it) }, if (quiet.on) quiet else QUIET_OPTIONS.first(), close,
                note = tr("During this time, Lucirion Voice notifications arrive without sound or vibration.", "이 시간에는 Lucirion Voice 알림이 소리와 진동 없이 와요."),
            ) { v -> scope.launch { settings.setQuietHours(v) } }
            Choice.FONT -> ChoiceDialog(tr("Text size", "글자 크기"), FONT_LABELS, fontSize, close) { v -> scope.launch { settings.setFontSize(v) } }
            Choice.UNFOLDED -> ChoiceDialog(tr("On the unfolded screen", "펼친 화면에서"), UNFOLDED_LABELS, unfolded, close) { v -> scope.launch { settings.setUnfoldedLayout(v) } }
            Choice.VOICE -> ChoiceDialog(tr("Speak by voice", "음성으로 말하기"), VOICE_LABELS, voice, close) { v -> scope.launch { settings.setVoiceLanguage(v) } }
            Choice.RECOGNITION -> ChoiceDialog(
                tr("Recognition", "음성 인식"), RECOGNITION_LABELS, recognition, close,
                note = tr(
                    "Fast: Vosk writes the words as you speak. Accurate: Vosk shows the words, then GigaAM hears the whole phrase again, with about half the mistakes; if it is not done in 2.5 seconds, Vosk's text is used. GigaAM is downloaded in Voice models. Auto: accurate on phones with 8 GB of memory or more.",
                    "빠르게: 말하는 동안 Vosk가 글자를 적어요. 정확하게: Vosk가 글자를 보여 준 뒤 GigaAM이 문장 전체를 다시 들어 실수가 절반쯤으로 줄어요. 2.5초 안에 끝나지 않으면 Vosk의 글자를 써요. GigaAM은 음성 모델에서 내려받아요. 자동: 메모리 8GB 이상인 휴대폰에서 정확하게.",
                ),
            ) { v ->
                recognition = v
                recognitionStore.mode = v
            }
            Choice.END_PAUSE -> ChoiceDialog(
                tr("Pause at the end of a phrase", "말 끝의 멈춤"), END_PAUSE_LABELS, endPause, close,
                note = tr(
                    "How long a silence ends what you say. Longer: a pause between words does not cut the phrase. You can also press and hold the mic and let go when you are done. Some system recognizers decide this themselves.",
                    "얼마나 조용하면 말이 끝난 것으로 볼지예요. 길게 하면 단어 사이에 쉬어도 끊기지 않아요. 마이크를 길게 누른 채 말하고 다 말하면 손을 떼도 돼요. 일부 시스템 음성 인식은 스스로 정해요.",
                ),
            ) { v ->
                endPause = v
                recognitionStore.endPause = v
            }
            Choice.LANGUAGE -> ChoiceDialog(tr("App language", "앱 언어"), AppLanguageChoice.OPTIONS, appLanguage, close) { v ->
                appLanguage = v
                scope.launch { settings.setAppLanguage(v) }
                AppLanguageChoice.apply(context, v)
            }
            Choice.INSTRUCTION -> ChoiceDialog(
                tr("Instruction", "지시문"), INSTRUCTION_LABELS, instructionMode, close,
                note = tr(
                    "How much the assistant is told before each task. Compact: a short instruction and only the phone-control tools, for models on this phone or your own computer (faster). Full: every rule and tool, as for cloud models. Auto picks compact for local models. Safety checks work the same in every mode.",
                    "작업마다 비서에게 주는 지시의 양이에요. 간단히: 짧은 지시와 폰 조작 도구만, 이 휴대폰이나 내 컴퓨터의 모델용(더 빨라요). 전체: 모든 규칙과 도구, 클라우드 모델처럼. 자동은 로컬 모델에 간단히를 골라요. 안전 확인은 어느 쪽이든 똑같이 해요.",
                ),
            ) { v -> scope.launch { settings.setInstructionMode(v) } }
            Choice.SCREEN -> ChoiceDialog(
                tr("Screen content sent to the model", "모델에 보내는 화면 내용"), SCREEN_LABELS, screenContent, close,
                // K80: the paired computer has its own line (trusted: no card; banks, passwords and codes never).
                note = tr("With ‘Text only’, no screenshots are sent, just the text and structure of the screen. Screens made only of images get harder to handle.", "‘글자만’이면 화면 캡처는 보내지 않고 화면의 글자와 구조만 보내요. 그림으로만 된 화면은 다루기 어려워져요.") +
                    "\n\n" + PcBrainText.SCREEN_NOTE_PC,
            ) { v -> scope.launch { settings.setScreenContent(v) } }
        }
    }
    shorten?.let { (days, count) ->
        AlertDialog(
            onDismissRequest = { shorten = null },
            containerColor = c.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text(tr("Delete $count chats?", "대화 ${count}개를 지울까요?"), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.text) },
            text = {
                Text(
                    tr("Shortening the retention to ‘${label(RETENTION_LABELS, days)}’ deletes $count older chats right away. This can't be undone.", "보관 기간을 ‘${label(RETENTION_LABELS, days)}’로 줄이면 그보다 오래된 대화 ${count}개가 바로 지워져요. 되돌릴 수 없어요."),
                    fontSize = 14.sp, lineHeight = 20.sp, color = c.textSub,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    shorten = null
                    scope.launch { settings.setRetentionDays(days) }
                }) { Text(tr("Delete and change", "지우고 바꾸기"), color = c.danger, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
            },
            dismissButton = {
                TextButton(onClick = { shorten = null }) { Text(tr("Cancel", "취소"), color = c.text, fontSize = 15.sp) }
            },
        )
    }
    if (cloudDialog) {
        CloudConsentDialog(
            onAllow = {
                cloudDialog = false
                scope.launch { settings.setCloudAllowed(true) }
            },
            onDismiss = { cloudDialog = false },
        )
    }
    if (exportWarning) {
        AlertDialog(
            onDismissRequest = { exportWarning = false },
            containerColor = c.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text(tr("Export chats as an open file?", "대화를 열린 파일로 내보낼까요?"), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.text) },
            text = { Text(ChatExport.WARNING, fontSize = 14.5.sp, lineHeight = 21.sp, color = c.text2) },
            confirmButton = {
                TextButton(onClick = {
                    exportWarning = false
                    try {
                        exportPicker.launch(ChatExport.fileName(System.currentTimeMillis()))
                    } catch (e: ActivityNotFoundException) {
                        Toast.makeText(context, tr("Couldn't export", "내보내지 못했어요"), Toast.LENGTH_LONG).show()
                    }
                }) { Text(tr("Choose where to save", "저장할 곳 고르기"), color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
            },
            dismissButton = {
                TextButton(onClick = { exportWarning = false }) { Text(tr("Cancel", "취소"), color = c.text, fontSize = 15.sp) }
            },
        )
    }
    if (deleteAllDialog) {
        DeleteDialog(
            title = tr("Delete all chats and memory?", "모든 대화와 기억을 지울까요?"),
            body = tr("Saved chats and messages, memories, app tips, 'About me', notification history, routines and usage will all be deleted. ", "저장된 대화와 메시지, 기억, 앱 조작 요령, '나에 대해', 알림 기록, 루틴과 사용량이 전부 지워져요. ") +
                tr("This can't be undone. Sign-ins for connected services stay (you can disconnect them on the Connections screen).", "되돌릴 수 없어요. 연결한 서비스의 로그인은 남아요(연결 화면에서 끊을 수 있어요)."),
            confirm = tr("Delete all", "모두 삭제"),
            onConfirm = {
                deleteAllDialog = false
                scope.launch {
                    val line = onDeleteAll()
                    Toast.makeText(context, line, Toast.LENGTH_SHORT).show()
                }
            },
            onDismiss = { deleteAllDialog = false },
        )
    }
    if (styleDialog) {
        StyleDialog(memory.personalization, onSave = { p -> scope.launch { settings.setPersonalization(p) } }, onDismiss = { styleDialog = false })
    }
    if (aboutDialog) {
        AboutDialog(memory.personalization.about, onSave = { text ->
            scope.launch { settings.setPersonalization(memory.personalization.copy(about = text)) }
        }, onDismiss = { aboutDialog = false })
    }
}

/** What the settings screen shows and changes about memory and personalization. */
data class MemorySettings(
    val enabled: Boolean = true,
    val autoRemember: Boolean = true,
    val count: Int = 0,
    val personalization: Personalization = Personalization(),
)

/** Board Settings' sub line, e.g. "‘지민님’ · 존댓말 · 짧게". */
fun styleSummary(p: Personalization): String =
    listOfNotNull(
        p.callName.trim().takeIf { it.isNotEmpty() }?.let { "‘$it’" },
        if (p.polite) tr("Formal", "존댓말") else tr("Casual", "반말"),
        p.length.label,
    ).joinToString(" · ")

@Composable
private fun SubRow(title: String, sub: String, onClick: () -> Unit, first: Boolean = false) {
    val c = pu
    RowDivider(first)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = c.text)
            Text(sub, fontSize = 12.5.sp, color = c.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text("›", fontSize = 13.5.sp, color = c.textSub)
    }
}

@Composable
private fun DialogField(value: String, onChange: (String) -> Unit, placeholder: String, minHeight: Dp, singleLine: Boolean, label: String) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(shape)
            .border(1.dp, c.inputBorder, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        if (value.isEmpty()) Text(placeholder, fontSize = 15.sp, color = c.textSub)
        BasicTextField(
            value,
            onChange,
            singleLine = singleLine,
            textStyle = TextStyle(fontFamily = PlexSans, fontSize = 15.sp, lineHeight = 22.sp, color = c.text),
            cursorBrush = SolidColor(c.accent),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        )
    }
}

@Composable
private fun StyleDialog(initial: Personalization, onSave: (Personalization) -> Unit, onDismiss: () -> Unit) {
    val c = pu
    var name by rememberSaveable { mutableStateOf(initial.callName) }
    var polite by rememberSaveable { mutableStateOf(initial.polite) }
    var length by rememberSaveable { mutableStateOf(initial.length) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = RoundedCornerShape(22.dp),
        title = { Text(tr("Tone and name", "말투와 호칭"), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tr("Name to call you", "부를 이름"), fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = c.textSub)
                DialogField(name, { name = it.take(30) }, tr("e.g. Alex", "예: 지민님"), 48.dp, singleLine = true, label = tr("Name to call you", "부를 이름"))
                Text(tr("Tone", "말투"), fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = c.textSub)
                Segmented(listOf(true to tr("Formal", "존댓말"), false to tr("Casual", "반말")), polite, { polite = it })
                Text(tr("Answer length", "답 길이"), fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = c.textSub)
                Segmented(AnswerLength.entries.map { it to it.label }, length, { length = it })
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(initial.copy(callName = name.trim(), polite = polite, length = length))
                onDismiss()
            }) { Text(tr("Save", "저장"), color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr("Cancel", "취소"), color = c.text, fontSize = 15.sp) }
        },
    )
}

@Composable
private fun AboutDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val c = pu
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = RoundedCornerShape(22.dp),
        title = { Text(tr("Tell me about you", "나에 대해 알려주기"), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Always used when answering. Write only what you want me to know, like your job, where you live or your interests.", "답할 때 늘 참고해요. 직업, 사는 곳, 관심사처럼 알려주고 싶은 것만 써 주세요."), fontSize = 12.5.sp, lineHeight = 18.sp, color = c.textSub)
                DialogField(
                    text,
                    { text = it.take(Personalization.ABOUT_MAX) },
                    tr("e.g. I work as a developer in Seattle. I hike on weekends.", "예: 판교에서 개발자로 일해요. 주말엔 등산을 다녀요."),
                    140.dp,
                    singleLine = false,
                    label = tr("About you", "나에 대해"),
                )
                Text(
                    "${text.length} / ${Personalization.ABOUT_MAX}",
                    Modifier.fillMaxWidth(),
                    style = MonoStyle,
                    fontSize = 12.sp,
                    color = c.textSub,
                    textAlign = TextAlign.End,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(text.trim())
                onDismiss()
            }) { Text(tr("Save", "저장"), color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr("Cancel", "취소"), color = c.text, fontSize = 15.sp) }
        },
    )
}


@Composable
private fun AccountCard(
    settings: SettingsStore,
    http: OkHttpClient,
    account: AccountInfo,
    scope: CoroutineScope,
    onAccountChanged: () -> Unit,
    onOpenUsage: () -> Unit,
    /** The local model's file name, or null when none is in place. */
    localModel: String? = null,
    onOpenLocalModel: () -> Unit = {},
) {
    val c = pu
    val context = LocalContext.current
    var loginJob by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var keyText by rememberSaveable { mutableStateOf("") }
    var keySaved by remember { mutableStateOf(false) }
    var signingOut by remember { mutableStateOf(false) }
    var planWelcome by rememberSaveable { mutableStateOf(false) }
    val planStore = remember(settings) { com.phoneuse.auth.SettingsPlanStore(settings) }
    val savedAccounts by androidx.compose.runtime.produceState(emptyList<com.phoneuse.auth.PlanRegistration>(), account, loginJob) {
        // Off the main thread: reading them decrypts with the Keystore.
        value = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { planStore.registrations() } }.getOrDefault(value)
    }
    LaunchedEffect(account.mode) {
        keyText = settings.providerKey(account.mode).first()
        keySaved = false
    }
    val openUsage = {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(com.phoneuse.auth.PlanConfig.MANAGE_USAGE_URL))) }
        Unit
    }
    // [chosen] null registers a new account; [consent] asks the signed-in account for the plan permission again.
    val startSignIn: (com.phoneuse.auth.PlanRegistration?, Boolean) -> Unit = { chosen, consent ->
        error = null
        loginJob = scope.launch {
            try {
                val current = if (consent) planStore.load() else null
                val selected = current?.let { com.phoneuse.auth.PlanRegistration(it.clientId, it.subject, it.email) } ?: chosen
                val signed = com.phoneuse.auth.PlanLogin(http, planStore).login(selected, consent, current?.idToken) { url ->
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (e: ActivityNotFoundException) {
                        // Ends the sign-in now; otherwise it waits for a callback that can't come until the loopback times out.
                        throw com.phoneuse.auth.AuthException(tr("Couldn't open the browser", "브라우저를 열 수 없어요"))
                    }
                }
                // A run that started while the browser was up (a routine) doesn't go on under the new sign-in.
                if (account.chatGptSignedIn) com.phoneuse.app.AppGraph.runner.stop()
                onAccountChanged()
                if (signed.canUsePlan && settings.claimPlanWelcome()) planWelcome = true
                Toast.makeText(context, tr("Signed in", "로그인했어요"), Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: com.phoneuse.auth.AuthException) {
                error = e.message ?: tr("Couldn't sign in. Please try again.", "로그인하지 못했어요. 다시 시도해 주세요.")
            } catch (e: Exception) {
                error = tr("Couldn't sign in. Please try again.", "로그인하지 못했어요. 다시 시도해 주세요.")
            } finally {
                loginJob = null
            }
        }
    }

    if (planWelcome) {
        AlertDialog(
            onDismissRequest = { planWelcome = false },
            containerColor = c.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text(tr("You're using your ChatGPT plan", "ChatGPT 요금제를 사용하고 있어요"), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.text) },
            text = {
                Text(
                    tr("Eligible AI requests in this app use your ChatGPT plan. You can manage usage in ChatGPT settings. ", "이 앱의 AI 요청은 ChatGPT 요금제를 사용해요. 사용량은 ChatGPT 설정에서 관리할 수 있어요. ") + backgroundUseNote(),
                    fontSize = 14.sp, lineHeight = 20.sp, color = c.text2,
                )
            },
            confirmButton = { TextButton(onClick = { planWelcome = false }) { Text(tr("Got it", "확인"), color = c.text, fontSize = 15.sp) } },
            dismissButton = { TextButton(onClick = openUsage) { Text(tr("Manage usage", "사용량 관리"), color = c.textSub, fontSize = 15.sp) } },
        )
    }

    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.line, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val choose: (AuthMode) -> Unit = { mode ->
            scope.launch {
                settings.setAuthMode(mode)
                onAccountChanged()
            }
        }
        // GOLOS K36: only the cloud providers here (Settings › Brain › Cloud); the phone and the owner's computer are
        // chosen in BrainCard. OpenAI on the first row, the other providers (each with its own API key) on the second.
        Segmented(
            listOf(AuthMode.CHATGPT to tr("ChatGPT subscription", "ChatGPT 구독"), AuthMode.API_KEY to tr("OpenAI API key", "OpenAI API 키")),
            account.mode,
            choose,
        )
        Segmented(
            listOf(AuthMode.CLAUDE, AuthMode.GROK, AuthMode.GEMINI).map { it to ModelProviders.label(it) },
            account.mode,
            choose,
        )
        when (account.mode) {
            AuthMode.CHATGPT -> {
                if (loginJob != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = c.text, strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(tr("Finish signing in in your browser", "브라우저에서 로그인을 마쳐 주세요"), Modifier.weight(1f), fontSize = 14.sp, color = c.text2)
                        PuButton(tr("Cancel", "취소"), { loginJob?.cancel() }, kind = ButtonKind.OUTLINE, height = 40.dp, radius = 12.dp, fontSize = 14)
                    }
                } else if (account.chatGptSignedIn) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("ChatGPT account", "ChatGPT 계정"), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = c.text)
                            Text(account.email ?: tr("Signed in", "로그인됨"), fontSize = 12.5.sp, color = c.textSub)
                            if (account.planEnabled) {
                                Text(
                                    tr("Using ChatGPT plan · Manage usage", "ChatGPT 요금제 사용 중 · 사용량 관리"),
                                    Modifier.clickable { openUsage() },
                                    fontSize = 12.5.sp, color = c.textSub, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                                )
                            }
                            Text(
                                tr("Use a different account", "다른 계정 사용"),
                                Modifier
                                    .clickable(enabled = !signingOut, role = Role.Button) {
                                        // Like Sign out, a run holding this sign-in stops. The sign-in itself stays
                                        // until the new one is done, and if that fails or is cancelled (PlanLogin).
                                        com.phoneuse.app.AppGraph.runner.stop()
                                        startSignIn(null, false)
                                    }
                                    .padding(vertical = 6.dp),
                                fontSize = 12.5.sp, color = c.textSub, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                            )
                        }
                        PuButton(tr("Sign out", "로그아웃"), {
                            signingOut = true
                            // Not tied to this screen: the revocation ends in bounded time and its outcome must reach the user.
                            scope.launch(NonCancellable) {
                                // A run still holding the old sign-in stops; its refresh no longer saves back
                                // over an emptied store either (PlanAuth).
                                com.phoneuse.app.AppGraph.runner.stop()
                                // The account's registration stays, so signing in again does not register it again.
                                val confirmed = com.phoneuse.auth.PlanAuth(planStore, com.phoneuse.auth.PlanTokenClient(http)).signOut()
                                signingOut = false
                                onAccountChanged()
                                if (!confirmed) {
                                    val notice = tr(
                                        "Signed out on this phone, but OpenAI didn't confirm it ended the session. You can disconnect the app in ChatGPT Settings.",
                                        "이 폰에서는 로그아웃했지만 OpenAI에서 세션 종료를 확인하지 못했어요. ChatGPT 설정에서 앱 연결을 해제할 수 있어요.",
                                    )
                                    error = notice
                                    Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
                                }
                            }
                        }, kind = ButtonKind.OUTLINE, height = 40.dp, radius = 12.dp, enabled = !signingOut, loading = signingOut, fontSize = 14)
                    }
                    if (!account.planEnabled) {
                        // Declined or not granted: the sign-in stays, and the choice is this or an API key above.
                        Text(
                            tr("ChatGPT plan use isn't allowed for this sign-in. Allow it, or choose an API key above.", "이 로그인은 ChatGPT 요금제 사용이 허용되지 않았어요. 허용하거나 위에서 API 키를 선택해 주세요."),
                            fontSize = 12.5.sp, lineHeight = 18.sp, color = c.textSub,
                        )
                        PuButton(tr("Allow ChatGPT plan use", "ChatGPT 요금제 사용 허용"), { startSignIn(null, true) }, Modifier.fillMaxWidth(), enabled = !signingOut)
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(tr("ChatGPT account", "ChatGPT 계정"), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = c.text)
                        Text(tr("Use your ChatGPT plan: the AI requests of this app use the usage included in your ChatGPT plan, managed in ChatGPT settings. You sign in in the browser.", "ChatGPT 요금제 사용: 이 앱의 AI 요청은 ChatGPT 요금제에 포함된 사용량을 쓰고, ChatGPT 설정에서 관리해요. 브라우저에서 로그인해요.") + " " + backgroundUseNote(), fontSize = 12.5.sp, lineHeight = 18.sp, color = c.textSub)
                    }
                    // A saved account signs in under its own registration; any other account registers its own.
                    for (saved in savedAccounts) {
                        PuButton(tr("Continue with ChatGPT", "ChatGPT로 계속하기") + " · " + saved.label(savedAccounts), { startSignIn(saved, false) }, Modifier.fillMaxWidth())
                    }
                    if (savedAccounts.isEmpty()) {
                        PuButton(tr("Continue with ChatGPT", "ChatGPT로 계속하기"), { startSignIn(null, false) }, Modifier.fillMaxWidth())
                    } else {
                        PuButton(tr("Use a different ChatGPT account", "다른 ChatGPT 계정 사용"), { startSignIn(null, false) }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
                    }
                    // The consent page says this for every app registered through the open-source flow.
                    Text(
                        tr("This app registers itself with OpenAI the first time you sign in, so OpenAI's consent page may say it hasn't verified this app. Continue only if you trust it.", "이 앱은 처음 로그인할 때 OpenAI에 직접 등록해서, OpenAI 동의 화면에 이 앱이 검증되지 않았다고 나올 수 있어요. 믿을 수 있는 경우에만 계속해 주세요."),
                        fontSize = 12.5.sp, lineHeight = 18.sp, color = c.textSub,
                    )
                }
                error?.let { Text(it, fontSize = 12.5.sp, color = c.danger) }
            }
            // Not a cloud provider: GOLOS thinks on the phone or the owner's computer until one is chosen above.
            AuthMode.COMPATIBLE, AuthMode.LOCAL -> Text(
                CloudText.notChosen(Brain.of(account.mode)),
                fontSize = 14.sp, lineHeight = 20.sp, color = c.textSub,
            )
            AuthMode.API_KEY, AuthMode.CLAUDE, AuthMode.GROK, AuthMode.GEMINI -> {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val title = if (account.mode == AuthMode.API_KEY) tr("OpenAI API key", "OpenAI API 키") else ModelProviders.label(account.mode) + tr(" API key", " API 키")
                    Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = c.text)
                    Text(tr("The key is stored encrypted on this device.", "키는 기기 안에 암호화해서 저장해요."), fontSize = 12.5.sp, color = c.textSub)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val fieldShape = RoundedCornerShape(14.dp)
                    Box(
                        Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(fieldShape)
                            .border(1.dp, c.inputBorder, fieldShape)
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (keyText.isEmpty()) Text(ModelProviders.keyHint(account.mode), fontSize = 15.sp, color = c.textSub)
                        BasicTextField(
                            keyText,
                            { keyText = it; keySaved = false },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                            textStyle = TextStyle(fontFamily = PlexSans, fontSize = 15.sp, color = c.text),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    PuButton(if (keySaved) tr("Saved", "저장됨") else tr("Save", "저장"), {
                        scope.launch {
                            settings.setProviderKey(account.mode, keyText)
                            keySaved = true
                            onAccountChanged()
                        }
                    }, height = 44.dp, radius = 12.dp, fontSize = 14)
                }
                if (account.mode == AuthMode.GEMINI) GeminiExtras(settings, http, scope)
            }
        }
        // Board Settings: the way to the Usage screen.
        UsageSummary(onOpenUsage)
    }
}

/**
 * GOLOS K55, Settings › Cloud › Gemini: «Отправлять в облако картинку экрана» (off by default: the agent works from the
 * list of screen elements, less traffic and faster on the free tier) and «Проверить Gemini» ([CloudCheck]).
 */
@Composable
private fun GeminiExtras(settings: SettingsStore, http: OkHttpClient, scope: CoroutineScope) {
    val c = pu
    val image by settings.geminiScreenImage.collectAsState(SettingsStore.GEMINI_SCREEN_IMAGE_DEFAULT)
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr("Send the screen image to the cloud", "화면 이미지를 클라우드로 보내기"), fontSize = 15.sp, color = c.text)
            Text(
                tr(
                    "Off: Gemini works from the list of screen elements — less traffic, faster on the free tier.",
                    "끄면 Gemini가 화면 요소 목록으로 일해요. 데이터가 적고 무료 등급에서 더 빨라요.",
                ),
                fontSize = 12.5.sp, lineHeight = 18.sp, color = c.textSub,
            )
        }
        PuSwitch(image, { v -> scope.launch { settings.setGeminiScreenImage(v) } }, tr("Send the screen image to the cloud", "화면 이미지를 클라우드로 보내기"))
    }
    PuButton(if (checking) tr("Checking…", "확인 중…") else tr("Check Gemini", "Gemini 확인"), {
        if (checking) return@PuButton
        checking = true
        result = null
        scope.launch {
            try {
                val key = settings.providerKey(AuthMode.GEMINI).first()
                val model = settings.modelOf(AuthMode.GEMINI).first()
                val endpoint = ModelProviders.endpoint(AuthMode.GEMINI)!!
                val client = com.phoneuse.model.ChatCompletionsClient(endpoint, key, com.phoneuse.model.ModelOptions(model, fast = false, effort = "low"), http)
                val r = com.phoneuse.model.CloudCheck.run(client, model) { failed ->
                    val listed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.phoneuse.model.ChatCompletionsClient.listModels(endpoint, key, http)
                    }.filter(ModelProviders::chatCapable)
                    com.phoneuse.model.CloudWait.pickModel(failed, listed)
                }
                result = com.phoneuse.model.CloudCheck.describe(r, "Gemini")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                result = tr("✗ Check failed: ${e.javaClass.simpleName}", "✗ 확인 실패: ${e.javaClass.simpleName}")
            } finally {
                checking = false
            }
        }
    }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE, height = 44.dp, radius = 12.dp, fontSize = 14)
    result?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = if (it.startsWith("✓")) c.text else c.danger) }
}

/** Settings for [AuthMode.COMPATIBLE]: a known server or any address, and its key (none for a local server). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CompatibleServerFields(settings: SettingsStore, account: AccountInfo, scope: CoroutineScope, onAccountChanged: () -> Unit) {
    val c = pu
    var urlText by rememberSaveable { mutableStateOf(account.compatibleBaseUrl) }
    var keyText by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    var urlError by remember { mutableStateOf<String?>(null) }
    var checkingNvidia by remember { mutableStateOf(false) }
    var nvidiaResult by remember { mutableStateOf<String?>(null) }
    val cloudAllowed by settings.cloudAllowed.collectAsState(false)
    LaunchedEffect(Unit) {
        urlText = settings.compatibleBaseUrl.first()
        keyText = settings.providerKey(AuthMode.COMPATIBLE).first()
    }
    fun updateUrl(value: String) {
        if (value != urlText && !com.phoneuse.app.CompatibleEndpoints.sameServer(urlText, value)) keyText = ""
        urlText = value
        saved = false
        urlError = null
        nvidiaResult = null
    }
    val preset = com.phoneuse.app.CompatibleEndpoints.PRESETS.firstOrNull { it.baseUrl == urlText.trim() }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(tr("OpenAI-compatible API", "OpenAI 호환 API"), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = c.text)
        Text(
            tr(
                "Any server with an OpenAI-style API: OpenRouter, Groq, Ollama on this phone and more. The model must support tool calling. If it can't read images, set what is sent to the model to text only.",
                "OpenRouter, Groq, 이 폰의 Ollama처럼 OpenAI 방식 API를 쓰는 곳이면 연결할 수 있어요. 모델이 도구 호출을 지원해야 해요. 이미지를 못 읽는 모델이면 '모델에 보내는 화면 내용'을 텍스트만으로 바꿔 주세요.",
            ),
            fontSize = 12.5.sp, lineHeight = 18.sp, color = c.textSub,
        )
    }
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (p in com.phoneuse.app.CompatibleEndpoints.PRESETS) {
            val on = p == preset
            val chipShape = RoundedCornerShape(10.dp)
            Text(
                p.name,
                Modifier
                    .clip(chipShape)
                    .background(if (on) c.accentSoft else androidx.compose.ui.graphics.Color.Transparent)
                    .border(1.dp, if (on) c.accentBorder else c.inputBorder, chipShape)
                    .clickable(role = Role.Button) {
                        updateUrl(p.baseUrl)
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                fontSize = 13.5.sp, color = if (on) c.accentText else c.text2,
            )
        }
    }
    if (preset?.baseUrl == com.phoneuse.app.CompatibleEndpoints.NVIDIA_BASE_URL) {
        Text("NVIDIA NIM · " + Brain.CLOUD.title, fontWeight = FontWeight.Bold, color = c.text)
        Text(CloudText.INTRO, fontSize = 12.5.sp, lineHeight = 18.sp, color = c.textSub)
    }
    CompatibleField(urlText, { updateUrl(it) }, "https://…/v1", secret = false)
    CompatibleField(
        keyText, { keyText = it; saved = false; nvidiaResult = null },
        if (preset?.needsKey == false) tr("API key (leave empty for a local server)", "API 키 (로컬 서버는 비워 두세요)") else tr("API key", "API 키"),
        secret = true,
    )
    urlError?.let { Text(it, fontSize = 12.5.sp, color = c.danger) }
    PuButton(if (saved) tr("Saved", "저장됨") else tr("Save", "저장"), {
        when (val parsed = com.phoneuse.app.CompatibleEndpoints.parse(urlText)) {
            is com.phoneuse.app.CompatibleEndpoints.Parsed.Ok -> scope.launch {
                // Drop the previous provider key before publishing a different endpoint.
                val newKey = keyText
                if (!com.phoneuse.app.CompatibleEndpoints.sameServer(settings.compatibleBaseUrl.first(), parsed.baseUrl)) {
                    settings.setProviderKey(AuthMode.COMPATIBLE, "")
                }
                settings.setCompatibleBaseUrl(parsed.baseUrl)
                settings.setProviderKey(AuthMode.COMPATIBLE, newKey)
                urlText = parsed.baseUrl
                saved = true
                onAccountChanged()
            }
            com.phoneuse.app.CompatibleEndpoints.Parsed.NeedsHttps -> urlError = tr(
                "Plain http works only for a server on this phone (localhost). Use https for other servers.",
                "http 주소는 이 폰 안의 서버(localhost)만 쓸 수 있어요. 다른 서버는 https 주소를 넣어 주세요.",
            )
            com.phoneuse.app.CompatibleEndpoints.Parsed.Invalid -> urlError =
                tr("Enter the server address, e.g. https://openrouter.ai/api/v1", "서버 주소를 넣어 주세요. 예: https://openrouter.ai/api/v1")
        }
    }, Modifier.fillMaxWidth(), height = 44.dp, radius = 12.dp, fontSize = 14)
    if (preset?.baseUrl == com.phoneuse.app.CompatibleEndpoints.NVIDIA_BASE_URL &&
        account.compatibleBaseUrl == com.phoneuse.app.CompatibleEndpoints.NVIDIA_BASE_URL) {
        PuButton(if (checkingNvidia) tr("Checking…", "확인 중…") else tr("Check connection", "연결 확인"), {
            if (checkingNvidia) return@PuButton
            checkingNvidia = true
            nvidiaResult = null
            scope.launch {
                try {
                    // A synthetic ping only; never reads the screen or the conversation. Recheck opt-in at send time.
                    if (!settings.cloudAllowed.first() || settings.compatibleBaseUrl.first() != com.phoneuse.app.CompatibleEndpoints.NVIDIA_BASE_URL) {
                        nvidiaResult = com.phoneuse.privacy.PrivacyPolicy.CLOUD_OFF
                    } else {
                        val model = settings.modelOf(AuthMode.COMPATIBLE).first().ifBlank { "nvidia/nemotron-3.5-super-vl-120b-a12b" }
                        val client = com.phoneuse.model.ChatCompletionsClient(
                            ModelProviders.compatibleEndpoint(com.phoneuse.app.CompatibleEndpoints.NVIDIA_BASE_URL),
                            settings.providerKey(AuthMode.COMPATIBLE).first(),
                            com.phoneuse.model.ModelOptions(model, fast = false, effort = "low"), com.phoneuse.app.AppGraph.http,
                        )
                        nvidiaResult = com.phoneuse.model.CloudCheck.describe(com.phoneuse.model.CloudCheck.run(client, model), "NVIDIA NIM")
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    nvidiaResult = tr("✗ Check failed: ${e.javaClass.simpleName}", "✗ 확인 실패: ${e.javaClass.simpleName}")
                } finally {
                    checkingNvidia = false
                }
            }
        }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE, enabled = cloudAllowed && !checkingNvidia && keyText.isNotBlank(), height = 44.dp, radius = 12.dp, fontSize = 14)
        if (!cloudAllowed) Text(com.phoneuse.privacy.PrivacyPolicy.CLOUD_OFF, fontSize = 12.5.sp, color = c.textSub)
        nvidiaResult?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = c.textSub) }
    }
    if (account.compatibleBaseUrl.isNotBlank() && !account.hasModel) {
        Text(
            tr("Next, choose a model from the model menu on the chat screen.", "이제 대화 화면의 모델 메뉴에서 모델을 골라 주세요."),
            fontSize = 12.5.sp, lineHeight = 18.sp, color = c.textSub,
        )
    }
}

@Composable
private fun CompatibleField(value: String, onChange: (String) -> Unit, placeholder: String, secret: Boolean) {
    val c = pu
    val fieldShape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(fieldShape)
            .border(1.dp, c.inputBorder, fieldShape)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) Text(placeholder, fontSize = 15.sp, color = c.textSub, maxLines = 1)
        BasicTextField(
            value,
            onChange,
            singleLine = true,
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri, autoCorrectEnabled = false),
            textStyle = TextStyle(fontFamily = PlexSans, fontSize = 15.sp, color = c.text),
            cursorBrush = SolidColor(c.accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun UsageSummary(onOpenUsage: () -> Unit) {
    val c = pu
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = tr("View usage", "사용량 보기"), onClick = onOpenUsage)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(tr("Usage", "사용량"), Modifier.weight(1f), fontSize = 14.sp, color = c.text)
        Text("›", fontSize = 13.5.sp, color = c.textSub)
    }
}

@Composable
private fun Section(title: String) {
    // GOLOS K36: larger, and a heading for TalkBack (swipe by headings jumps between the groups).
    Text(
        title,
        Modifier.padding(start = 6.dp, end = 6.dp, top = 20.dp, bottom = 8.dp).semantics { heading() },
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
        color = pu.textSub,
    )
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(pu.surface).border(1.dp, pu.line, shape),
        content = content,
    )
}

@Composable
private fun RowDivider(first: Boolean) {
    if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(pu.lineSoft))
}

/** A row with its current value on the right; [sub] goes under the title, [dot] before the value, [mono] for times. */
@Composable
private fun ValueRow(
    title: String,
    value: String,
    onClick: () -> Unit,
    first: Boolean = false,
    sub: String? = null,
    dot: Color? = null,
    mono: Boolean = false,
) {
    val c = pu
    RowDivider(first)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = c.text)
            if (sub != null) Text(sub, fontSize = 12.5.sp, color = c.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        if (dot != null) {
            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(dot))
            Spacer(Modifier.width(6.dp))
        }
        Text(value, style = if (mono) MonoStyle else TextStyle.Default, fontSize = 13.5.sp, color = c.textSub)
        Text(" ›", fontSize = 13.5.sp, color = c.textSub)
    }
}

/** Said wherever the ChatGPT plan is offered: a routine runs on its own schedule, with nobody tapping. */
private fun backgroundUseNote(): String =
    tr("Routines can also run in the background and use your plan without you tapping anything.", "루틴은 백그라운드에서도 실행되어 직접 누르지 않아도 요금제를 사용할 수 있어요.")

/** "폰 권한" (board Settings → 연결): each permission with what it is for and the way to grant it. */
@Composable
private fun PermissionsPage(permissions: List<PermissionStatus>, onBack: () -> Unit, modifier: Modifier) {
    val c = pu
    val context = LocalContext.current
    Column(modifier.fillMaxSize().background(c.bg)) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(PuIcons.Back, tr("Back", "뒤로"), onBack)
            Text(tr("Phone permissions", "폰 권한"), Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center)
            Spacer(Modifier.width(44.dp))
        }
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
        ) {
            Group {
                permissions.forEachIndexed { i, p ->
                    PermissionRow(p, first = i == 0) { Permissions.open(context, p.key) }
                }
            }
        }
    }
}

/** A choice list in a dialog: picking one saves it and closes; [note] explains the setting under the title. */
@Composable
private fun <T> ChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onDismiss: () -> Unit,
    note: String? = null,
    onSelect: (T) -> Unit,
) {
    val c = pu
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = RoundedCornerShape(22.dp),
        title = { Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (note != null) {
                    Text(note, Modifier.padding(bottom = 8.dp), fontSize = 12.5.sp, lineHeight = 18.sp, color = c.textSub)
                }
                for ((value, label) in options) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(selected = value == selected, role = Role.RadioButton) {
                                onSelect(value)
                                onDismiss()
                            }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PuRadio(value == selected)
                        Spacer(Modifier.width(12.dp))
                        Text(label, fontSize = 15.sp, color = c.text)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr("Close", "닫기"), color = c.text) }
        },
    )
}

@Composable
private fun SwitchRow(
    title: String,
    sub: String,
    checked: Boolean,
    first: Boolean = false,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val c = pu
    RowDivider(first)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = c.text)
            Text(sub, fontSize = 12.5.sp, color = c.textSub)
        }
        PuSwitch(checked, onChange, title, enabled = enabled)
    }
}

@Composable
private fun LockRow(title: String, first: Boolean = false) {
    val c = pu
    RowDivider(first)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontSize = 15.sp, color = c.text)
        Text(
            tr("Always", "항상"),
            Modifier.clip(RoundedCornerShape(6.dp)).background(c.sunken).padding(horizontal = 7.dp, vertical = 2.dp),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = c.textSub,
        )
    }
}

@Composable
private fun PermissionRow(p: PermissionStatus, first: Boolean, onOpen: () -> Unit) {
    val c = pu
    RowDivider(first)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (p.granted) PuIcons.Check else PuIcons.Alert,
                contentDescription = if (p.granted) tr("Allowed", "허용됨") else tr("Needed", "필요"),
                tint = if (p.granted) c.success else c.accentText,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(p.title, fontSize = 15.sp, color = c.text)
                Text(
                    if (p.granted) tr("Allowed · ${p.purpose}", "허용됨 · ${p.purpose}") else p.purpose,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = c.textSub,
                )
            }
            Spacer(Modifier.width(8.dp))
            PuButton(tr("Open", "열기"), onOpen, kind = if (p.granted) ButtonKind.OUTLINE else ButtonKind.PRIMARY, height = 36.dp, radius = 12.dp, fontSize = 13)
        }
        val hint = p.hint
        if (hint != null && (!p.granted || p.key == PermissionKey.ASSISTANT)) {
            Text(
                hint,
                Modifier
                    .padding(start = 28.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.sunken)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = c.text2,
            )
        }
    }
}

/** GOLOS K36: the words of Settings' brain card and cloud page. */
object CloudText {
    val PAGE_TITLE: String get() = Brain.CLOUD.title

    val INTRO: String
        get() = tr(
            "The cloud is used only with your permission. With it on, what you ask and the screen of the task go to the provider you choose here.",
            "클라우드는 허락했을 때만 써요. 켜면 요청과 작업 중인 화면이 여기서 고른 제공자에게 가요.",
        )

    /** The brain card's Cloud row and Settings' "Cloud" row. */
    fun rowSub(mode: AuthMode, allowed: Boolean): String = when {
        !allowed -> tr("Off · ChatGPT, Claude, Grok, Gemini by permission", "꺼짐 · ChatGPT, Claude, Grok, Gemini는 허락하면")
        Brain.of(mode) == Brain.CLOUD -> tr("On · ", "켜짐 · ") + ModelProviders.label(mode)
        else -> tr("Allowed · not chosen", "허용됨 · 선택 안 함")
    }

    /** The cloud page while the brain is the phone or the computer. */
    fun notChosen(brain: Brain): String =
        tr("Lucirion Voice now thinks: ", "지금 Lucirion Voice가 생각하는 곳: ") + brain.title + tr(". Choose a provider above to think in the cloud.", ". 클라우드에서 생각하려면 위에서 제공자를 고르세요.")

    val PHONE_INTRO: String
        get() = tr("The model works on this phone: nothing leaves it, no account, no internet.", "모델이 이 휴대폰에서 작동해요. 아무것도 밖으로 나가지 않고, 계정도 인터넷도 필요 없어요.")

    val COMPUTER_INTRO: String
        get() = tr(
            "A model on your own computer (Ollama, LM Studio, llama.cpp) over an OpenAI-compatible address in your network.",
            "내 컴퓨터의 모델(Ollama, LM Studio, llama.cpp)을 같은 네트워크의 OpenAI 호환 주소로 써요.",
        )

    val CLOUD_INTRO: String get() = tr("A cloud provider: ", "클라우드 제공자: ")

    val OPEN_CLOUD: String get() = tr("Cloud settings", "클라우드 설정")

    /** GOLOS K42: the "Auto (hybrid)" brain. */
    val AUTO_INTRO: String
        get() = tr(
            "Tasks start on the phone (or on your computer when it is paired). When the phone cannot do one, Lucirion Voice asks whether to do that one task in the cloud: each time, only with your yes.",
            "작업은 휴대폰에서(연결된 컴퓨터가 있으면 컴퓨터에서) 시작해요. 휴대폰이 해내지 못하면 그 작업만 클라우드에서 할지 매번 물어보고, 허락할 때만 보내요.",
        )

    /** The provider the Auto brain offers ([name]: its short name), or none set up. */
    fun autoCloud(name: String?): String = if (name.isNullOrBlank()) {
        tr("No cloud connected: tasks stay on the phone. You can connect the cloud in Cloud settings.", "연결된 클라우드가 없어요. 작업은 휴대폰에서만 해요. 클라우드 설정에서 연결할 수 있어요.")
    } else {
        tr("Cloud for help: $name", "도움받을 클라우드: $name")
    }
}

/**
 * GOLOS K36: Settings' first card, where GOLOS thinks: on the phone (AuthMode.LOCAL), on the owner's computer
 * (AuthMode.COMPATIBLE, its server fields here), or in the cloud (the providers are on [CloudPage]).
 */
@Composable
private fun BrainCard(
    settings: SettingsStore,
    account: AccountInfo,
    scope: CoroutineScope,
    onAccountChanged: () -> Unit,
    cloudAllowed: Boolean,
    localModel: String?,
    onOpenLocalModel: () -> Unit,
    onOpenCloud: () -> Unit,
) {
    val c = pu
    val hybrid by settings.brainHybrid.collectAsState(false)
    val brain = Brain.of(account.mode, hybrid)
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.line, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Segmented(Brain.entries.map { it to it.title }, brain, { chosen ->
            when (chosen) {
                Brain.PHONE, Brain.COMPUTER -> scope.launch {
                    settings.setBrainHybrid(false)
                    settings.setAuthMode(if (chosen == Brain.PHONE) AuthMode.LOCAL else AuthMode.COMPATIBLE)
                    onAccountChanged()
                }
                // A cloud provider is chosen on its page, where the permission is too.
                Brain.CLOUD -> onOpenCloud()
                // GOLOS K42: the phone first; a cloud provider chosen before is the one offered.
                Brain.AUTO -> scope.launch {
                    if (account.mode in Brain.CLOUD_MODES) settings.setHybridCloud(account.mode)
                    settings.setAuthMode(AuthMode.LOCAL)
                    settings.setBrainHybrid(true)
                    onAccountChanged()
                }
            }
        })
        when (brain) {
            Brain.PHONE -> {
                Text(CloudText.PHONE_INTRO, fontSize = 14.sp, lineHeight = 20.sp, color = c.textSub)
                Text(localModel ?: tr("No model yet", "아직 모델이 없어요"), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (localModel == null) c.danger else c.text)
                PuButton(tr("Set up the model", "모델 설정"), onOpenLocalModel, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
            }
            Brain.COMPUTER -> {
                Text(CloudText.COMPUTER_INTRO, fontSize = 14.sp, lineHeight = 20.sp, color = c.textSub)
                CompatibleServerFields(settings, account, scope, onAccountChanged)
            }
            Brain.CLOUD -> {
                // The provider and its sign-in only once the cloud is allowed; until then no provider is offered here.
                if (cloudAllowed) Text(CloudText.CLOUD_INTRO + ModelProviders.label(account.mode) + " · " + account.summary, fontSize = 14.sp, lineHeight = 20.sp, color = c.textSub)
                Text(CloudText.rowSub(account.mode, cloudAllowed), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (cloudAllowed) c.text else c.danger)
                PuButton(CloudText.OPEN_CLOUD, onOpenCloud, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
            }
            Brain.AUTO -> {
                val offered by androidx.compose.runtime.produceState<AuthMode?>(null, account) { value = com.phoneuse.app.HybridCloud.configured(settings) }
                Text(CloudText.AUTO_INTRO, fontSize = 14.sp, lineHeight = 20.sp, color = c.textSub)
                Text(localModel ?: tr("No model yet", "아직 모델이 없어요"), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (localModel == null) c.danger else c.text)
                Text(CloudText.autoCloud(offered?.let { Brain.cloudName(it) }), fontSize = 14.sp, lineHeight = 20.sp, color = c.textSub)
                PuButton(CloudText.OPEN_CLOUD, onOpenCloud, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
            }
        }
    }
}

/** GOLOS K36: Settings › Brain › Cloud: the permission first, then the providers and their sign-in or keys. */
@Composable
private fun CloudPage(
    settings: SettingsStore,
    http: OkHttpClient,
    account: AccountInfo,
    cloudAllowed: Boolean,
    scope: CoroutineScope,
    onAccountChanged: () -> Unit,
    onOpenUsage: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val c = pu
    var consent by remember { mutableStateOf(false) }
    val dayLimit by settings.cloudDayLimit.collectAsState(com.phoneuse.privacy.CloudBudget.DAY_DEFAULT)
    val monthLimit by settings.cloudMonthLimit.collectAsState(com.phoneuse.privacy.CloudBudget.MONTH_DEFAULT)
    val usage by settings.cloudUsage.collectAsState(com.phoneuse.privacy.CloudBudget.Usage())
    Column(
        modifier
            .fillMaxSize()
            .background(c.bg)
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(PuIcons.Back, tr("Back", "뒤로"), onBack)
            Text(CloudText.PAGE_TITLE, Modifier.weight(1f).semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center)
            Spacer(Modifier.width(48.dp))
        }
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(CloudText.INTRO, Modifier.padding(horizontal = 4.dp), fontSize = 15.sp, lineHeight = 22.sp, color = c.text2)
            Group {
                SwitchRow(CloudPrivacyText.TITLE, CloudPrivacyText.SUBTITLE, cloudAllowed, first = true) { v ->
                    if (v) consent = true else scope.launch { settings.setCloudAllowed(false) }
                }
            }
            // GOLOS K42: the owner's limit on cloud tasks (the hybrid brain offers the cloud no more once it is reached).
            Group {
                ValueRow(com.phoneuse.privacy.CloudBudget.DAY_TITLE, dayLimit.toString(), first = true, onClick = {
                    scope.launch { settings.setCloudDayLimit(com.phoneuse.privacy.CloudBudget.next(com.phoneuse.privacy.CloudBudget.DAY_OPTIONS, dayLimit)) }
                })
                ValueRow(com.phoneuse.privacy.CloudBudget.MONTH_TITLE, monthLimit.toString(), onClick = {
                    scope.launch { settings.setCloudMonthLimit(com.phoneuse.privacy.CloudBudget.next(com.phoneuse.privacy.CloudBudget.MONTH_OPTIONS, monthLimit)) }
                })
                ValueRow(
                    com.phoneuse.privacy.CloudBudget.USED_TITLE, "",
                    sub = com.phoneuse.privacy.CloudBudget.summary(usage, java.time.LocalDate.now(), dayLimit, monthLimit), onClick = {},
                )
            }
            AccountCard(settings, http, account, scope = scope, onAccountChanged = onAccountChanged, onOpenUsage = onOpenUsage)
        }
    }
    if (consent) {
        CloudConsentDialog(
            onAllow = {
                consent = false
                scope.launch { settings.setCloudAllowed(true) }
            },
            onDismiss = { consent = false },
        )
    }
}
