package com.phoneuse.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.i18n.tr
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.PuSwitch
import com.phoneuse.ui.theme.pu
import com.phoneuse.voice.headset.HeadsetSettings
import com.phoneuse.voice.headset.MicMode

/** GOLOS K40: the words of Settings → Voice → Headphones. */
object HeadsetText {
    val TITLE: String get() = tr("Headphones", "이어폰")
    val ROW_SUB: String get() = tr("Microphone, headphone button", "마이크, 이어폰 버튼")
    val MIC: String get() = tr("Microphone", "마이크")

    fun mode(m: MicMode): String = when (m) {
        MicMode.AUTO -> tr("Auto", "자동")
        MicMode.PHONE -> tr("Phone", "휴대폰")
        MicMode.HEADSET -> tr("Headset", "이어폰")
    }

    fun modeSub(m: MicMode): String = when (m) {
        MicMode.AUTO -> tr("The headset's microphone when one is connected, else the phone's", "이어폰이 연결되면 이어폰 마이크, 아니면 휴대폰 마이크")
        MicMode.PHONE -> tr("Always the phone's own microphone", "항상 휴대폰 마이크")
        MicMode.HEADSET -> tr("The headset's microphone, waiting longer for it to come up", "이어폰 마이크, 연결될 때까지 조금 더 기다려요")
    }

    val FALLBACK_NOTE: String get() = tr(
        "If the headset gives no sound, the phone's microphone listens instead. While it listens through a Bluetooth headset, music in it pauses.",
        "이어폰에서 소리가 안 들어오면 휴대폰 마이크로 들어요. 블루투스 이어폰으로 듣는 동안 음악은 잠시 멈춰요.",
    )
    val BUTTON: String get() = tr("Call with the headphone button", "이어폰 버튼으로 부르기")
    val BUTTON_SUB: String get() = tr(
        "Your headset's voice command opens GOLOS. On a locked phone it only answers questions; for anything else, unlock the phone",
        "이어폰의 음성 명령으로 GOLOS를 열어요. 잠긴 휴대폰에서는 질문에만 답해요. 다른 일은 잠금을 풀어 주세요",
    )
    val BUTTON_NOTE: String get() = tr(
        "While GOLOS answers or listens, a press of the headphone button stops the answer or ends your phrase.",
        "GOLOS가 답하거나 듣는 동안 이어폰 버튼을 누르면 답을 멈추거나 말을 끝내요.",
    )
}

@Composable
fun HeadsetScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val c = pu
    val context = LocalContext.current
    HeadsetSettings.load(context)
    val mode by HeadsetSettings.micMode.collectAsState()
    val button by HeadsetSettings.buttonCall.collectAsState()
    Column(
        modifier.fillMaxSize().background(c.bg).windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
    ) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(PuIcons.Back, tr("Back", "뒤로"), onBack)
            Text(HeadsetText.TITLE, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center)
            Spacer(Modifier.width(44.dp))
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val shape = RoundedCornerShape(14.dp)
            Text(HeadsetText.MIC, fontSize = 13.sp, color = c.textSub)
            Column(Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(vertical = 4.dp)) {
                for (m in MicMode.entries) {
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(selected = m == mode, role = Role.RadioButton) { HeadsetSettings.setMicMode(context, m) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (m == mode) "● " else "○ ", fontSize = 15.sp, color = c.text)
                        Column(Modifier.weight(1f)) {
                            Text(HeadsetText.mode(m), fontSize = 15.sp, color = c.text)
                            Text(HeadsetText.modeSub(m), fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
                        }
                    }
                }
            }
            Text(HeadsetText.FALLBACK_NOTE, fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
            Row(
                Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(HeadsetText.BUTTON, fontSize = 15.sp, color = c.text)
                    Text(HeadsetText.BUTTON_SUB, fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
                }
                PuSwitch(button, { v -> HeadsetSettings.setButtonCall(context, v) }, HeadsetText.BUTTON)
            }
            Text(HeadsetText.BUTTON_NOTE, fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
        }
    }
}
