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
import com.phoneuse.voice.conversation.ConversationPolicy
import com.phoneuse.voice.headset.MicMode

/** GOLOS K40: the words of Settings → Voice → Headphones. */
object HeadsetText {
    val TITLE: String get() = tr("Headphones", "이어폰")
    val ROW_SUB: String get() = tr("Microphone, headphone button, conversation", "마이크, 이어폰 버튼, 대화")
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
        "Your headset's voice command opens Lucirion Voice. On a locked phone it only answers questions; for anything else, unlock the phone",
        "이어폰의 음성 명령으로 Lucirion Voice를 열어요. 잠긴 휴대폰에서는 질문에만 답해요. 다른 일은 잠금을 풀어 주세요",
    )
    val BUTTON_NOTE: String get() = tr(
        "While Lucirion Voice answers or listens, a press of the headphone button stops the answer or ends your phrase.",
        "Lucirion Voice가 답하거나 듣는 동안 이어폰 버튼을 누르면 답을 멈추거나 말을 끝내요.",
    )

    // GOLOS K66: «Непрерывный разговор».
    val CONVERSATION: String get() = tr("Conversation", "대화")
    val CONV_HEADPHONES: String get() = tr("Keep talking in headphones", "이어폰으로 계속 대화")
    val CONV_HEADPHONES_SUB: String get() = tr(
        "After an answer Lucirion Voice beeps and listens again, until you say \"enough\" or \"thanks, that's all\" or stay silent",
        "답한 뒤 신호음이 울리고 다시 들어요. \"그만\", \"고마워, 됐어\"라고 하거나 말이 없으면 끝나요",
    )
    val CONV_SPEAKER: String get() = tr("Keep talking on the speaker", "스피커로 계속 대화")
    val CONV_SPEAKER_SUB: String get() = tr(
        "Off by default: in a room the microphone would also hear other people and the TV",
        "기본은 꺼짐: 방에서는 마이크가 다른 사람이나 TV 소리도 들을 수 있어요",
    )
    val SILENCE: String get() = tr("End after silence", "말이 없으면 끝내기")

    fun seconds(n: Int): String = tr("$n sec", "${n}초")

    val CONV_NOTE: String get() = tr(
        "While Lucirion Voice answers, a press of the headphone button or of Interrupt stops it and listens. During a task, say \"stop\" to stop it; a new request is asked about: finish first, cancel or add.",
        "Lucirion Voice가 답하는 동안 이어폰 버튼이나 '끊고 말하기'를 누르면 멈추고 들어요. 작업 중에는 \"멈춰\"라고 하면 멈춰요. 새 요청은 먼저 끝낼지, 취소할지, 추가할지 물어봐요.",
    )
}

@Composable
fun HeadsetScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val c = pu
    val context = LocalContext.current
    HeadsetSettings.load(context)
    val mode by HeadsetSettings.micMode.collectAsState()
    val button by HeadsetSettings.buttonCall.collectAsState()
    val convHeadphones by HeadsetSettings.conversationHeadphones.collectAsState()
    val convSpeaker by HeadsetSettings.conversationSpeaker.collectAsState()
    val silence by HeadsetSettings.silenceSeconds.collectAsState()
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
            Text(HeadsetText.CONVERSATION, Modifier.padding(top = 8.dp), fontSize = 13.sp, color = c.textSub)
            SwitchRow(HeadsetText.CONV_HEADPHONES, HeadsetText.CONV_HEADPHONES_SUB, convHeadphones) { HeadsetSettings.setConversationHeadphones(context, it) }
            SwitchRow(HeadsetText.CONV_SPEAKER, HeadsetText.CONV_SPEAKER_SUB, convSpeaker) { HeadsetSettings.setConversationSpeaker(context, it) }
            Text(HeadsetText.SILENCE, fontSize = 13.sp, color = c.textSub)
            Row(
                Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (n in ConversationPolicy.SILENCE_OPTIONS_S) {
                    Row(
                        Modifier.weight(1f)
                            .selectable(selected = n == silence, role = Role.RadioButton) { HeadsetSettings.setSilenceSeconds(context, n) }
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text((if (n == silence) "● " else "○ ") + HeadsetText.seconds(n), fontSize = 15.sp, color = c.text)
                    }
                }
            }
            Text(HeadsetText.CONV_NOTE, fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
        }
    }
}

/** GOLOS K66: one switch with its title and a line under it. */
@Composable
private fun SwitchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = c.text)
            Text(sub, fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
        }
        PuSwitch(checked, onChange, title)
    }
}
