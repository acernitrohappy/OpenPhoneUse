package com.phoneuse.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.app.InstructionText
import com.phoneuse.ui.theme.pu

/**
 * GOLOS K46: «В очереди: …» above the composer: what the user typed while the agent works is accepted and waits for
 * the model's next step (the overlay's steering queue). Gone once the model took it.
 */
@Composable
internal fun QueuedInstructionChip(texts: List<String>) {
    val label = InstructionText.queued(texts) ?: return
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    Text(
        label,
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.accentSoft)
            .border(1.dp, c.accentBorder, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = "$label. ${InstructionText.QUEUED_SPOKEN}"
            },
        fontSize = 14.sp,
        color = c.accentText,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * GOLOS K46: an instruction that never reached the model before the task ended: said plainly, with a button that sends
 * it as a new task, and one that closes the notice. Never dropped silently.
 */
@Composable
internal fun UndeliveredInstructionNotice(texts: List<String>, onSend: () -> Unit, onClose: () -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(1.dp, c.line, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            InstructionText.undelivered(texts),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            fontSize = 15.sp,
            color = c.text,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            NoticeButton(InstructionText.SEND_AS_TASK, primary = true, onClick = onSend)
            NoticeButton(InstructionText.CLOSE, primary = false, onClick = onClose)
        }
    }
}

@Composable
private fun NoticeButton(label: String, primary: Boolean, onClick: () -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(12.dp)
    Text(
        label,
        Modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (primary) c.primary else c.chip)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (primary) c.onPrimary else c.text,
    )
}
