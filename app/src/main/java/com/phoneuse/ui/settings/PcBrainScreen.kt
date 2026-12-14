package com.phoneuse.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.app.AppGraph
import com.phoneuse.app.PcBrain
import com.phoneuse.app.SettingsStore
import com.phoneuse.i18n.tr
import com.phoneuse.pc.PcAddress
import com.phoneuse.pc.PcLink
import com.phoneuse.pc.PcPairLink
import com.phoneuse.pc.PcPairResult
import com.phoneuse.pc.PcPairing
import com.phoneuse.pc.PcTrust
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.PuSwitch
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.launch

/**
 * GOLOS K37: Settings → AI → "My computer" ("ГОЛОС ПК", pc/README.md). The address and the pairing code the computer's
 * window shows; "Check connection" sends one real request with one tool; the switch turns the computer on or off.
 * Without the computer every task runs as before.
 *
 * GOLOS K79: no retyping. "Scan QR" reads the computer's pairing QR code (the camera is asked for only then) and
 * "Paste the pairing link" takes the same golos-pc:// link from the clipboard: the address and the code fill in and
 * the phone connects, requiring the certificate the link names ([PcLink.pair] with a [PcPairLink.Link]).
 */
@Composable
fun PcBrainScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val c = pu
    val scope = rememberCoroutineScope()
    val settings = AppGraph.settings
    val pcLink = remember { PcLink(AppGraph.http) }
    var pairing by remember { mutableStateOf<PcPairing?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf("") }
    // K80: the one question "Trust this computer?" after a pairing, or before the switch goes on.
    var askTrust by remember { mutableStateOf(false) }
    val cloudAllowed by settings.cloudAllowed.collectAsState(false)
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        pairing = PcBrain.load(settings)
        pairing?.let { address = PcAddress.shown(it.base) }
        loaded = true
    }

    fun store(p: PcPairing?) {
        pairing = p
        scope.launch { PcBrain.save(settings, p) }
    }

    // K79: a link from the QR code or the clipboard fills the fields and connects at once (the owner's own tap).
    fun connect(link: PcPairLink.Link) {
        val f = PcPairLink.fields(link)
        address = f.address
        code = f.code
        pasted = ""
        busy = true
        status = PcBrainText.connectingTo(link)
        scope.launch {
            val r = pairFromLink(link, pcLink, settings)
            if (r is PcPairResult.Paired) {
                pairing = r.pairing
                code = ""
                askTrust = true
            }
            status = PcBrainText.pair(r)
            busy = false
        }
    }

    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanning = true else status = PcBrainText.NO_CAMERA
    }

    Column(
        modifier.fillMaxSize().background(c.bg)
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)),
    ) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(PuIcons.Back, tr("Back", "뒤로"), onBack)
            Text(PcBrain.LABEL, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center)
            Spacer(Modifier.width(44.dp))
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                tr(
                    "A computer with a graphics card thinks much faster than the phone. Install Lucirion Voice PC on it (golos-pc.bat), " +
                        "then type the address and the code its window shows. It works only on your home Wi-Fi; " +
                        "without the computer the phone's model does the work.",
                    "그래픽카드가 있는 컴퓨터는 휴대폰보다 훨씬 빨리 생각해요. 컴퓨터에 Lucirion Voice PC(golos-pc.bat)를 설치하고 " +
                        "창에 나온 주소와 코드를 입력하세요. 집 Wi-Fi에서만 작동하고, 컴퓨터가 없으면 휴대폰 모델이 일해요.",
                ),
                fontSize = 13.sp, lineHeight = 19.5.sp, color = c.textSub,
            )
            val shape = RoundedCornerShape(14.dp)
            pairing?.let { p ->
                Column(
                    Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Use the computer", "컴퓨터 사용"), fontSize = 15.sp, color = c.text)
                            Text(PcAddress.shown(p.base) + " · " + p.model, fontSize = 12.sp, color = c.textSub)
                        }
                        PuSwitch(p.enabled, { v -> store(p.copy(enabled = v)) }, tr("Use the computer", "컴퓨터 사용"))
                    }
                    if (!cloudAllowed) {
                        Text(PcBrainText.CLOUD_OFF_HINT, fontSize = 12.sp, lineHeight = 17.sp, color = c.accentText)
                    }
                    // K80: off any time at once; on only through the question, which says what it means.
                    val trusted = PcTrust.trusted(p)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(PcBrainText.TRUST_SWITCH, fontSize = 15.sp, color = c.text)
                            Text(PcBrainText.trustSubtitle(trusted), fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
                        }
                        PuSwitch(
                            trusted,
                            { v ->
                                if (v) {
                                    askTrust = true
                                } else {
                                    askTrust = false
                                    store(PcTrust.set(p, false))
                                }
                            },
                            PcBrainText.TRUST_SWITCH,
                        )
                    }
                    if (p.models.size > 1) {
                        Text(tr("Model on the computer", "컴퓨터의 모델"), fontSize = 13.sp, color = c.textSub)
                        for (m in p.models) {
                            Text(
                                (if (m == p.model) "● " else "○ ") + m,
                                Modifier.fillMaxWidth().clickable(enabled = !busy) { store(p.copy(model = m)) }.padding(vertical = 6.dp),
                                fontSize = 14.sp, color = c.text,
                            )
                        }
                    }
                }
                if (askTrust && !PcTrust.trusted(p)) {
                    PcTrustQuestion { yes ->
                        askTrust = false
                        if (yes) store(PcTrust.set(p, true))
                        status = PcBrainText.trustAnswered(yes)
                    }
                }
                PuButton(
                    tr("Check connection", "연결 확인"),
                    {
                        busy = true
                        status = tr("Asking the computer's model…", "컴퓨터의 모델에 물어보는 중…")
                        scope.launch {
                            val r = pcLink.check(p)
                            r.health?.models?.takeIf { it.isNotEmpty() && it != p.models }?.let { store(p.copy(models = it)) }
                            status = PcBrainText.check(r)
                            busy = false
                        }
                    },
                    Modifier.fillMaxWidth(), enabled = !busy, loading = busy,
                )
            }

            // K79: the QR code first; the link and the typed fields stay for a phone without a camera.
            if (scanning) {
                QrScanner(
                    accept = { PcPairLink.parse(it) is PcPairLink.Parsed.Ok },
                    onResult = { text ->
                        scanning = false
                        when (val parsed = PcPairLink.parse(text)) {
                            is PcPairLink.Parsed.Ok -> connect(parsed.link)
                            else -> status = PcBrainText.link(parsed)
                        }
                    },
                    onClose = { scanning = false },
                )
            } else {
                PuButton(
                    tr("Scan QR", "QR 스캔"),
                    {
                        status = null
                        if (cameraGranted(context)) scanning = true else askCamera.launch(Manifest.permission.CAMERA)
                    },
                    Modifier.fillMaxWidth(), kind = if (pairing == null) ButtonKind.PRIMARY else ButtonKind.OUTLINE,
                    enabled = loaded && !busy,
                )
            }
            Text(PcBrainText.QR_SECRET, fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
            Text(tr("Paste the pairing link", "페어링 링크 붙여넣기"), fontSize = 13.sp, color = c.textSub)
            Field(pasted, { pasted = it }, "golos-pc://pair?…", KeyboardOptions(keyboardType = KeyboardType.Uri))
            if (pasted.isNotBlank()) {
                PuButton(
                    tr("Connect with the link", "링크로 연결"),
                    {
                        when (val parsed = PcPairLink.parse(pasted)) {
                            is PcPairLink.Parsed.Ok -> connect(parsed.link)
                            else -> status = PcBrainText.link(parsed)
                        }
                    },
                    Modifier.fillMaxWidth(), enabled = loaded && !busy,
                )
            }

            Text(tr("Computer address", "컴퓨터 주소"), fontSize = 13.sp, color = c.textSub)
            Field(address, { address = it }, "192.168.1.20:11500", KeyboardOptions(keyboardType = KeyboardType.Uri))
            Text(tr("Pairing code", "페어링 코드"), fontSize = 13.sp, color = c.textSub)
            Field(code, { code = it.uppercase() }, "ABCD-EFGH-JKMN-PQRS-TUVW", KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii))
            PuButton(
                if (pairing == null) tr("Connect", "연결") else tr("Connect again", "다시 연결"),
                {
                    when (val a = PcAddress.parse(address)) {
                        PcAddress.Parsed.Invalid -> status = PcBrainText.BAD_ADDRESS
                        PcAddress.Parsed.Public -> status = PcBrainText.PUBLIC_ADDRESS
                        is PcAddress.Parsed.Ok -> {
                            busy = true
                            status = tr("Connecting…", "연결하는 중…")
                            scope.launch {
                                val r = pcLink.pair(a, code)
                                if (r is PcPairResult.Paired) {
                                    store(r.pairing)
                                    code = ""
                                    askTrust = true
                                }
                                status = PcBrainText.pair(r)
                                busy = false
                            }
                        }
                    }
                },
                Modifier.fillMaxWidth(), kind = if (pairing == null) ButtonKind.PRIMARY else ButtonKind.OUTLINE,
                enabled = loaded && !busy && address.isNotBlank() && code.isNotBlank(),
            )
            if (pairing != null) {
                PuButton(
                    tr("Forget this computer", "이 컴퓨터 지우기"),
                    {
                        store(null)
                        status = tr("The computer is forgotten. Tasks run on the phone's model.", "컴퓨터를 지웠어요. 작업은 휴대폰 모델로 해요.")
                    },
                    Modifier.fillMaxWidth(), kind = ButtonKind.DANGER, enabled = !busy,
                )
            }
            status?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = c.text2) }
        }
    }
}

/** GOLOS K80: "Trust this computer?" with what it means; [onAnswer] gets the owner's yes or no. */
@Composable
internal fun PcTrustQuestion(onAnswer: (Boolean) -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(PcBrainText.TRUST_QUESTION, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text)
        Text(PcBrainText.TRUST_DETAILS, fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
        PuButton(PcBrainText.TRUST_YES, { onAnswer(true) }, Modifier.fillMaxWidth())
        PuButton(PcBrainText.TRUST_NO, { onAnswer(false) }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, keyboard: KeyboardOptions) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    BasicTextField(
        value, onChange,
        Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.inputBorder, shape).padding(12.dp),
        singleLine = true,
        keyboardOptions = keyboard,
        textStyle = TextStyle(fontSize = 15.sp, color = c.text),
        cursorBrush = SolidColor(c.text),
        decorationBox = { inner ->
            if (value.isEmpty()) Text(hint, fontSize = 15.sp, color = c.textSub)
            inner()
        },
    )
}

/**
 * K79: pairs from [link] and keeps the pairing (the screen and the golos-pc:// link's confirmation both use this).
 * Nothing about the link or its code is logged.
 */
internal suspend fun pairFromLink(link: PcPairLink.Link, pcLink: PcLink, settings: SettingsStore): PcPairResult {
    val r = pcLink.pair(link)
    if (r is PcPairResult.Paired) PcBrain.save(settings, r.pairing)
    return r
}
