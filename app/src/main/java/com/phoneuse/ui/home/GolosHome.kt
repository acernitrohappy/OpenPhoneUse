package com.phoneuse.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.chat.Conversation
import com.phoneuse.i18n.tr
import com.phoneuse.proactive.NudgeAction
import com.phoneuse.proactive.NudgeLog
import com.phoneuse.proactive.SentNudge
import com.phoneuse.today.TodayTile
import com.phoneuse.ui.chat.TodayTileActions
import com.phoneuse.ui.chat.TodayTiles
import com.phoneuse.ui.chat.TodayTilesWide
import com.phoneuse.ui.chat.homeDateLine
import com.phoneuse.ui.chat.relativeDay
import com.phoneuse.ui.theme.GolosSizes
import com.phoneuse.ui.theme.MonoStyle
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.pu
import com.phoneuse.ui.voice.VoiceCaption
import com.phoneuse.ui.voice.VoiceCaptionText
import com.phoneuse.ui.voice.VoiceInput
import com.phoneuse.ui.voice.VoiceWave
import com.phoneuse.ui.voice.rememberVoiceInput
import com.phoneuse.ui.voice.tapOrHold
import com.phoneuse.voice.VoicePhase
import kotlinx.coroutines.delay
import java.time.ZoneId

/** From this width "Today" sits in its wide layout. */
private val WIDE_HOME = 520.dp

/** How many of the latest conversations the home screen lists. */
const val RECENT_TASKS = 3

/**
 * GOLOS K36: GOLOS's own home screen. The voice comes first: a large mic ("Say what to do") whose words start the
 * task at once ([onVoiceTask]); the composer under the screen stays for typing. Then the latest tasks, and the
 * "Today" block of OpenPhoneUse (nudge cards and tiles) last. No quick-action cards and no offers of cloud plans
 * on it. Works without sight: the mic, every task row and the status are named for TalkBack.
 */
@Composable
fun GolosHome(
    recent: List<Conversation>,
    onVoiceTask: (String) -> Unit,
    onOpen: (Long) -> Unit,
    modifier: Modifier = Modifier,
    /** GOLOS K91 (V14): what was said when a call took the microphone; kept in the message field. */
    onInterrupted: (String) -> Unit = {},
    tiles: List<TodayTile> = emptyList(),
    tileActions: TodayTileActions = TodayTileActions(),
    nudgeLog: List<SentNudge> = emptyList(),
    onNudgeAction: (SentNudge, NudgeAction) -> Unit = { _, _ -> },
    onNudgeClose: (SentNudge) -> Unit = {},
    /** The setup was skipped and something it sets up is still missing: a way back to it. */
    setupLeft: Boolean = false,
    onSetup: () -> Unit = {},
    /** GOLOS K39: why a task could not start now (null: it could); a banner above the mic says it. */
    brainProblem: com.phoneuse.app.BrainProblem? = null,
    onBrainFix: (com.phoneuse.app.BrainFix) -> Unit = {},
    /** GOLOS K92: Settings "Quick commands without the neural network": they run whatever the brain. */
    quickCommands: Boolean = true,
) {
    val c = pu
    val zone = remember { ZoneId.systemDefault() }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(60_000L - value % 60_000L)
        }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val voice = rememberVoiceInput(
        onText = { text ->
            // K95: «первый» to the task's question and «стоп» are for the running task, not a new one.
            if (text.isNotBlank() && !com.phoneuse.assist.AssistSession.saidToTask(context, text)) {
                // GOLOS K66: in headphones (Settings) the answer is read and GOLOS listens again: a conversation.
                com.phoneuse.assist.ConversationLoop.followAppVoiceTask(context)
                onVoiceTask(text)
            }
        },
        onInterrupted = onInterrupted,
    )
    BoxWithConstraints(modifier) {
        val wide = maxWidth >= WIDE_HOME
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(homeDateLine(now, zone), Modifier.padding(horizontal = 4.dp), style = MonoStyle, fontSize = 13.sp, color = c.textSub)

            // GOLOS K92: the service first: without it nothing is pressed, whatever the setup's state. Its own banner says
            // what to do, so the setup is not offered beside it; the mic stays near the middle of the screen.
            val access = rememberAccessState()
            if (setupLeft && !access.broken) SetupReminder(onSetup)
            ServiceBanner(access)
            val nothingWorks = brainProblem != null && !(quickCommands && brainProblem.simpleWork)
            val micHint = HomeText.micHint(nothingWorks)
            val micTitle = HomeText.micName(nothingWorks)
            if (brainProblem != null && nothingWorks) BrainBanner(brainProblem, onBrainFix, quickWorks = quickCommands)

            Column(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                BigMic(voice, label = micTitle)
                if (voice.state.phase == VoicePhase.IDLE) {
                    Text(
                        HomeText.MIC,
                        Modifier.fillMaxWidth().semantics { heading() },
                        fontSize = GolosSizes.TITLE_SP.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, color = c.text,
                        textAlign = TextAlign.Center,
                    )
                    Text(micHint, Modifier.fillMaxWidth(), fontSize = 16.sp, lineHeight = 22.sp, color = c.textSub, textAlign = TextAlign.Center)
                } else {
                    VoiceCaption(voice.state, HomeText.MIC, micHint, Modifier.fillMaxWidth(), align = TextAlign.Center)
                }
            }

            // Simple commands work: what a neural network would add is an offer, under the mic.
            if (brainProblem != null && !nothingWorks) BrainBanner(brainProblem, onBrainFix, quickWorks = quickCommands)

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(HomeText.RECENT)
                val shown = recent.take(RECENT_TASKS)
                if (shown.isEmpty()) {
                    Text(HomeText.NO_RECENT, Modifier.padding(horizontal = 4.dp), fontSize = 16.sp, lineHeight = 22.sp, color = c.textSub)
                } else {
                    val shape = RoundedCornerShape(16.dp)
                    Column(Modifier.fillMaxWidth().clip(shape).background(c.surface).border(1.dp, c.line, shape)) {
                        shown.forEachIndexed { i, conversation ->
                            if (i > 0) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(c.lineSoft))
                            RecentRow(conversation, relativeDay(conversation.updatedAt, now, zone)) { onOpen(conversation.id) }
                        }
                    }
                }
            }

            val nudges = remember(nudgeLog, now) { NudgeLog.active(nudgeLog, now) }
            if (nudges.isNotEmpty() || tiles.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionTitle(HomeText.TODAY)
                    if (nudges.isNotEmpty()) NudgeCards(nudges, now, onNudgeAction, onNudgeClose)
                    if (tiles.isNotEmpty()) {
                        if (wide) TodayTilesWide(tiles, tileActions) else TodayTiles(tiles, tileActions)
                    }
                }
            }
        }
    }
}

/**
 * The main action: a [GolosSizes.MIC_DP] disc in a ring, like the GOLOS icon (a sound wave in a ring); the wave moves
 * while it listens. One tap starts, the next one finishes.
 */
@Composable
fun BigMic(voice: VoiceInput, modifier: Modifier = Modifier, size: Int = GolosSizes.MIC_DP, label: String = HomeText.MIC) {
    val c = pu
    val state = voice.state
    val listening = state.listening
    val name = when {
        listening -> HomeText.MIC_LISTENING
        state.phase == VoicePhase.PROCESSING -> VoiceCaptionText.line(state)
        else -> label
    }
    Box(
        modifier
            .size((size + 20).dp)
            .clip(CircleShape)
            .border(4.dp, if (state.active) c.accent else c.accentBorder, CircleShape)
            .padding(10.dp)
            .clip(CircleShape)
            .background(c.primary)
            // GOLOS K73: a tap starts and finishes as before; pressed and held, it listens until let go («держи и говори»).
            .tapOrHold(state.phase != VoicePhase.PROCESSING, name, voice::toggle, voice::holdStart, voice::holdEnd)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        if (listening || state.phase == VoicePhase.PROCESSING) {
            VoiceWave(level = if (state.phase == VoicePhase.LISTENING) state.level else 0f, color = c.onPrimary, modifier = Modifier.size((size / 2).dp, (size / 3).dp), bars = 9)
        } else {
            Icon(PuIcons.Mic, null, tint = c.onPrimary, modifier = Modifier.size((size * 0.42f).dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        Modifier.padding(horizontal = 4.dp).semantics { heading() },
        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = pu.textSub,
    )
}

@Composable
private fun RecentRow(conversation: Conversation, whenText: String, onOpen: () -> Unit) {
    val c = pu
    val label = HomeText.recentLabel(conversation.title, whenText)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onOpen)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick(label = null) {
                    onOpen()
                    true
                }
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            conversation.title.ifBlank { tr("New chat", "새 대화") },
            Modifier.weight(1f),
            fontSize = 17.sp, lineHeight = 23.sp, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(12.dp))
        Text(whenText, style = MonoStyle, fontSize = 13.sp, color = c.textSub)
    }
}

/** "Finish setting up GOLOS ›": back to the setup wizard. */
@Composable
private fun SetupReminder(onClick: () -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = GolosSizes.MIN_TOUCH_DP.dp + 8.dp)
            .clip(shape)
            .background(c.accentSoft)
            .border(1.dp, c.accentBorder, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(c.accent))
        Spacer(Modifier.width(12.dp))
        Text(HomeText.SETUP_LEFT, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.accentText)
        Icon(PuIcons.ChevronRight, null, tint = c.accentText, modifier = Modifier.size(20.dp))
    }
}

/**
 * GOLOS K36: a running task's status above the composer: what it is doing now (read out by TalkBack as it changes,
 * a polite live region) and a large Stop ([GolosSizes.STOP_DP] tall, the width of the screen).
 */
@Composable
fun TaskStatusPanel(status: String, onStop: () -> Unit, modifier: Modifier = Modifier) {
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
            Box(Modifier.size(12.dp).clip(CircleShape).background(c.agentDot))
            Spacer(Modifier.width(10.dp))
            Text(
                status,
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = GolosSizes.STOP_DP.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(c.danger)
                .clickable(role = Role.Button, onClickLabel = HomeText.STOP_LABEL, onClick = onStop)
                .semantics { contentDescription = HomeText.STOP_LABEL },
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)).background(if (c.dark) c.bg else c.surface))
                Spacer(Modifier.width(12.dp))
                Text(HomeText.STOP, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = if (c.dark) c.bg else c.surface)
            }
        }
    }
}
