package com.phoneuse.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.assist.ConversationLoop
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.pu
import com.phoneuse.voice.conversation.ConversationPhase
import com.phoneuse.voice.conversation.ConversationText

/**
 * GOLOS K66: the voice conversation's panel, shown only while one is on ([ConversationLoop.ui]): what GOLOS does
 * now (read by TalkBack as it changes), the words being heard, a large button that does what the headset button does
 * (stop the answer and listen, speak during a task, or end the phrase) and «Закончить разговор» ([onEnd]; by default
 * it ends the conversation, a running task goes on).
 */
@Composable
fun ConversationBar(modifier: Modifier = Modifier, onEnd: () -> Unit = { ConversationLoop.close() }) {
    val ui by ConversationLoop.ui.collectAsState()
    if (ui.phase == ConversationPhase.OFF) return
    val c = pu
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.liveBorder, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                ConversationText.status(ui.phase, ui.listening),
                // K92: not while the microphone is open: it would hear TalkBack.
                Modifier.weight(1f).then(if (ui.listening) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite }),
                fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (ui.heard.isNotBlank()) {
            Text(ui.heard, fontSize = 15.sp, lineHeight = 21.sp, color = c.textSub, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PuButton(
                ConversationText.action(ui.phase, ui.listening),
                onClick = { if (ui.listening) ConversationLoop.done() else ConversationLoop.interrupt() },
                modifier = Modifier.weight(1f),
                height = 56.dp,
                fontSize = 17,
                maxLines = 2,
            )
            PuButton(
                ConversationText.END,
                onClick = onEnd,
                modifier = Modifier.weight(1f),
                kind = ButtonKind.OUTLINE,
                height = 56.dp,
                fontSize = 17,
                maxLines = 2,
            )
        }
    }
}
