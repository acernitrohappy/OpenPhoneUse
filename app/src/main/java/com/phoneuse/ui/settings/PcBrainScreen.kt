package com.phoneuse.ui.settings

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
import com.phoneuse.i18n.tr
import com.phoneuse.pc.PcAddress
import com.phoneuse.pc.PcCheck
import com.phoneuse.pc.PcLink
import com.phoneuse.pc.PcPairResult
import com.phoneuse.pc.PcPairing
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.PuSwitch
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.launch

/**
 * GOLOS K37: Settings → AI → "My computer" ("ГОЛОС ПК", pc/README.md). The address and the pairing code the computer's
 * window shows, typed in (the app has no camera library for a QR code); "Check connection" sends one real request
 * with one tool; the switch turns the computer on or off. Without the computer every task runs as before.
 */
@Composable
fun PcBrainScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val c = pu
    val scope = rememberCoroutineScope()
    val settings = AppGraph.settings
    val link = remember { PcLink(AppGraph.http) }
    var pairing by remember { mutableStateOf<PcPairing?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val cloudAllowed by settings.cloudAllowed.collectAsState(false)

    LaunchedEffect(Unit) {
        pairing = PcBrain.load(settings)
        pairing?.let { address = PcAddress.shown(it.base) }
        loaded = true
    }

    fun store(p: PcPairing?) {
        pairing = p
        scope.launch { PcBrain.save(settings, p) }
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
                    "A computer with a graphics card thinks much faster than the phone. Install GOLOS PC on it (golos-pc.bat), " +
                        "then type the address and the code its window shows. It works only on your home Wi-Fi; " +
                        "without the computer the phone's model does the work.",
                    "그래픽카드가 있는 컴퓨터는 휴대폰보다 훨씬 빨리 생각해요. 컴퓨터에 GOLOS PC(golos-pc.bat)를 설치하고 " +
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
                PuButton(
                    tr("Check connection", "연결 확인"),
                    {
                        busy = true
                        status = tr("Asking the computer's model…", "컴퓨터의 모델에 물어보는 중…")
                        scope.launch {
                            val r = link.check(p)
                            r.health?.models?.takeIf { it.isNotEmpty() && it != p.models }?.let { store(p.copy(models = it)) }
                            status = PcBrainText.check(r)
                            busy = false
                        }
                    },
                    Modifier.fillMaxWidth(), enabled = !busy, loading = busy,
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
                                val r = link.pair(a, code)
                                if (r is PcPairResult.Paired) {
                                    store(r.pairing)
                                    code = ""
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

/** The screen's result lines (plain functions, so the unit tests read them). */
internal object PcBrainText {
    val BAD_ADDRESS: String
        get() = tr("Type the address the computer shows, like 192.168.1.20:11500", "컴퓨터에 나온 주소를 입력하세요. 예: 192.168.1.20:11500")

    val PUBLIC_ADDRESS: String
        get() = tr(
            "This is not a home network address. GOLOS talks to the computer only on your Wi-Fi (192.168.…, 10.…, 172.16–31.…).",
            "집 네트워크 주소가 아니에요. GOLOS는 Wi-Fi 안에서만 컴퓨터와 연결해요(192.168.…, 10.…, 172.16–31.…).",
        )

    val CLOUD_OFF_HINT: String
        get() = tr(
            "For privacy the computer counts as a server: tasks use it only with \"Allow the cloud model\" on (Settings → Privacy). Personal data is still asked for card by card.",
            "개인정보 보호를 위해 컴퓨터는 서버로 취급돼요. 설정 → 개인정보에서 '클라우드 모델 허용'을 켜야 작업에 써요. 개인 데이터는 여전히 카드로 하나씩 물어봐요.",
        )

    fun pair(r: PcPairResult): String = when (r) {
        is PcPairResult.Paired -> tr("Connected: ", "연결됨: ") + PcAddress.shown(r.pairing.base) + " · " + r.pairing.model +
            (if (r.health?.ollamaUp == false) "\n" + tr("Ollama is not running on the computer", "컴퓨터에서 Ollama가 실행 중이 아니에요") else "")
        PcPairResult.BadCode -> tr("The code has 20 letters and digits, like ABCD-EFGH-JKMN-PQRS-TUVW", "코드는 글자와 숫자 20자예요. 예: ABCD-EFGH-JKMN-PQRS-TUVW")
        PcPairResult.WrongCode -> tr("Wrong code: check it against the computer's window", "코드가 맞지 않아요. 컴퓨터 창의 코드와 비교해 주세요")
        PcPairResult.NotGolos -> tr("Something answered at this address, but not GOLOS PC", "이 주소에서 응답이 왔지만 GOLOS PC가 아니에요")
        is PcPairResult.Unreachable -> NO_ANSWER
    }

    fun check(r: PcCheck): String = when {
        r.wrongCode -> tr("The computer has a new code: connect again", "컴퓨터의 코드가 바뀌었어요. 다시 연결해 주세요")
        !r.reachable -> NO_ANSWER
        r.error != null && !r.answered -> tr("The model did not answer: ", "모델이 답하지 않았어요: ") + r.error.take(200)
        else -> listOfNotNull(
            tr("Model answered", "모델이 답했어요") + (r.millis?.let { " (" + "%.1f".format(it / 1000.0) + " " + tr("s", "초") + ")" } ?: ""),
            when {
                r.toolCalled -> tr("Tools: supported", "도구: 지원")
                r.toolsDeclared == false -> tr("Tools: not supported by this model — choose another (qwen3:8b)", "도구: 이 모델은 지원하지 않아요. 다른 모델(qwen3:8b)을 고르세요")
                else -> tr("Tools: the model did not call the test tool", "도구: 모델이 시험 도구를 부르지 않았어요")
            },
            r.health?.ollama?.let { "Ollama $it" },
        ).joinToString("\n")
    }

    private val NO_ANSWER: String
        get() = tr(
            "The computer does not answer. Is the GOLOS PC window open, and are the phone and the computer on the same Wi-Fi?",
            "컴퓨터가 응답하지 않아요. GOLOS PC 창이 열려 있고, 휴대폰과 컴퓨터가 같은 Wi-Fi에 있나요?",
        )
}
