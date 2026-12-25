package com.phoneuse.ui.chat

import com.phoneuse.i18n.tr
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.withFrameNanos
import com.phoneuse.chat.MessageRole
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import com.phoneuse.app.ChatCard
import com.phoneuse.app.Refusals
import com.phoneuse.chat.Attachment
import com.phoneuse.files.AttachmentStore
import com.phoneuse.phone.NotificationStore
import com.phoneuse.proactive.ProactiveSystem
import com.phoneuse.today.TodayLoader
import com.phoneuse.today.TodaySummary
import com.phoneuse.today.TodayTile
import com.phoneuse.ui.home.GolosHome
import com.phoneuse.ui.home.HomeText
import com.phoneuse.ui.home.TaskStatusPanel
import com.phoneuse.ui.home.runNudgeAction
import com.phoneuse.ui.theme.FastTag
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.pu
import com.phoneuse.ui.fold.FoldLayoutPolicy

/** Where the chat pane sits in the fold layouts (FoldLayoutPolicy). */
enum class ChatPaneLayout {
    NORMAL,

    /** Beside the unfolded result pane: the pane's card is not repeated in the conversation. */
    BESIDE_RESULT,

    /** A small window beside the app being operated (board UnfoldedSplit): progress header and the current request only. */
    PROGRESS,
}

/**
 * The chat screen: top bar (☰, model chip, 새 대화), the home screen or the conversation,
 * a question card when the agent asks, and the composer. Lays itself out above the keyboard.
 * The composer draft ([input]) is owned by the caller so it survives moving between layouts (fold/unfold).
 */
@Composable
fun ChatScreen(
    vm: ChatViewModel,
    current: Long?,
    attach: AttachActions,
    model: String,
    fast: Boolean,
    showMenuButton: Boolean,
    onMenu: () -> Unit,
    onModelChip: () -> Unit,
    input: TextFieldValue,
    onInput: (TextFieldValue) -> Unit,
    onAppendSpeech: (String) -> Unit,
    modifier: Modifier = Modifier,
    memoryIds: Set<Long>? = null,
    onForgetMemory: (Long) -> Unit = {},
    memoryTexts: Set<String>? = null,
    onRestoreMemory: (com.phoneuse.chat.ForgottenMemory) -> Unit = {},
    onOpenMemory: () -> Unit = {},
    layout: ChatPaneLayout = ChatPaneLayout.NORMAL,
    /** Board Digest, from the home notification tile. */
    onOpenDigest: () -> Unit = {},
    /** Scroll position and attach sheet; held by the caller so they survive flex mode, where no chat is drawn. */
    paneState: ChatPaneState = remember { ChatPaneState() },
    /** GOLOS K36: the top bar's chip says where GOLOS thinks (Brain.chip); null shows the model's name. */
    brainChip: String? = null,
    /** GOLOS K36: the setup was skipped and is not complete: the home screen offers it again. */
    setupLeft: Boolean = false,
    onOpenSetup: () -> Unit = {},
    /** GOLOS K39: why a task could not start now, for the home screen's banner (null: it could). */
    brainProblem: com.phoneuse.app.BrainProblem? = null,
) {
    val c = pu
    val messages by vm.messages.collectAsState()
    val conversations by vm.conversations.collectAsState()
    val live by vm.live.collectAsState()
    val running by vm.running.collectAsState()
    val runningHere by vm.runningHere.collectAsState()
    val active by vm.activeConversation.collectAsState()
    val streaming by vm.streamingText.collectAsState()
    val liveSteps by vm.liveSteps.collectAsState()
    val liveSearches by vm.liveSearches.collectAsState()
    // Only the card of the run shown here; another chat's question shows as the banner below.
    val card by vm.cardHere.collectAsState()
    val anyCard by vm.card.collectAsState()
    val queued by vm.queuedInstructions.collectAsState()
    val undelivered by vm.undelivered.collectAsState()
    val pending by vm.pending.collectAsState()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { AttachmentStore(context) }
    var attachOpen by paneState::attachOpen
    val focus = remember { FocusRequester() }
    var focusRequest by remember { mutableStateOf(0) }
    LaunchedEffect(focusRequest) {
        if (focusRequest > 0) runCatching { focus.requestFocus() }
    }

    val home = current == null && messages.isEmpty()
    val wasLive = remember(runningHere, current) { booleanArrayOf(false) }
    if (live) wasLive[0] = true
    val listState = paneState.listState(current)
    // Newest content is item 0 of the reversed list. The list keeps its position by item key, so a new
    // message would land below the screen: follow new messages and the start/end of a live answer.
    // Only for a change: coming back from flex mode keeps the position the user scrolled to.
    val followKey = Triple(current, messages.lastOrNull()?.id, live)
    val reveal = paneState.reveal
    LaunchedEffect(followKey, reveal) {
        if (paneState.follow.shouldFollow(followKey) && !home) listState.animateScrollToItem(0)
        // Opened from a result notification: once that conversation's answer is here, show it from its start.
        val newest = messages.lastOrNull()
        if (reveal != null && reveal == current && !live && newest?.conversationId == reveal && newest.role == MessageRole.ASSISTANT) {
            paneState.reveal = null
            withFrameNanos { }
            revealNewestStart(listState)
        }
    }

    fun submit() {
        val t = input.text
        if (t.isBlank() && pending.isEmpty()) return
        when {
            vm.send(t) -> {
                onInput(TextFieldValue(""))
                attachOpen = false
            }
            pending.isNotEmpty() && (running || card != null) ->
                Refusals.tell(context, tr("You can send photos and files when the current task finishes", "사진과 파일은 지금 작업이 끝나면 보낼 수 있어요"))
            runningHere -> Refusals.tell(context, tr("Your instruction is still here. Try Send again when the task finishes.", "지시가 입력창에 남아 있어요. 작업이 끝나면 다시 보내 주세요."))
            running -> Refusals.tell(context, tr("You can send when the task in the other chat finishes", "다른 대화의 작업이 끝나면 보낼 수 있어요"))
        }
    }

    val progress = layout == ChatPaneLayout.PROGRESS
    Column(modifier.fillMaxSize().background(c.bg)) {
        if (progress) {
            ProgressHeader(onStop = { vm.stop() })
        } else {
            TopBar(model, fast, showMenuButton, onMenu, onModelChip, onNewChat = { vm.newChat() }, brainChip = brainChip)
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (home) {
                val notifications = remember { NotificationStore.get(context) }
                val notificationVersion by notifications.changes.collectAsState()
                // Board Main "오늘 챙길 것": read again whenever a notification arrives or the home is shown.
                // A burst of notifications reads once: each arrival restarts this, and only the first read is
                // immediate (the loader queries SMS, the calendar and the notification store).
                val tilesLoaded = remember { booleanArrayOf(false) }
                val tiles by produceState(emptyList<TodayTile>(), notificationVersion) {
                    if (tilesLoaded[0]) kotlinx.coroutines.delay(TILES_DEBOUNCE_MS)
                    tilesLoaded[0] = true
                    value = try {
                        val now = ZonedDateTime.now()
                        TodaySummary.build(now, TodayLoader.load(context, now))
                    } catch (e: Exception) {
                        emptyList()
                    }
                }
                val proactive = remember { ProactiveSystem.get(context) }
                val nudgeLog by proactive.log.entries.collectAsState()
                val quickCommands by com.phoneuse.app.AppGraph.settings.quickCommands.collectAsState(true)
                // GOLOS K36: GOLOS's own home: the voice first, the latest tasks, then "Today".
                GolosHome(
                    recent = conversations,
                    onVoiceTask = { text ->
                        if (!vm.send(text)) {
                            onInput(TextFieldValue(text, TextRange(text.length)))
                            Refusals.tell(context, tr("You can send when the task in the other chat finishes", "다른 대화의 작업이 끝나면 보낼 수 있어요"), byVoice = true)
                        }
                    },
                    onOpen = { vm.select(it) },
                    modifier = Modifier.fillMaxSize(),
                    onInterrupted = onAppendSpeech,
                    tiles = tiles,
                    tileActions = TodayTileActions(
                        onParcel = {
                            onInput(TextFieldValue(TodaySummary.PARCEL_PROMPT, TextRange(TodaySummary.PARCEL_PROMPT.length)))
                            focusRequest++
                        },
                        onDigest = onOpenDigest,
                        // The event by its time only (its title may come from someone else's invitation).
                        onEvent = { item ->
                            if (!vm.startCardPrompt(tr("Show my ${item.time} event today as a card", "오늘 ${item.time} 일정 카드로 보여줘"))) {
                                Refusals.tell(context, tr("You can do that when the current task finishes", "지금 작업이 끝나면 할 수 있어요"))
                            }
                        },
                    ),
                    nudgeLog = nudgeLog,
                    onNudgeAction = { sent, action -> runNudgeAction(context, sent.dedupeKey, action) { vm.startCardPrompt(it) } },
                    onNudgeClose = { proactive.ignored(it.dedupeKey) },
                    setupLeft = setupLeft,
                    onSetup = onOpenSetup,
                    brainProblem = brainProblem,
                    onBrainFix = { com.phoneuse.ui.home.BrainFixRequests.request(it) },
                    quickCommands = quickCommands,
                )
            } else {
                MessageList(
                    if (progress) FoldLayoutPolicy.latestExchange(messages) else messages,
                    live, streaming, liveSteps, listState, Modifier.fillMaxSize(),
                    liveSearches = liveSearches,
                    asking = card != null,
                    memoryIds = memoryIds,
                    onForgetMemory = onForgetMemory,
                    memoryTexts = memoryTexts,
                    onRestoreMemory = onRestoreMemory,
                    onOpenMemory = onOpenMemory,
                    paneCardKey = if (layout == ChatPaneLayout.BESIDE_RESULT) FoldLayoutPolicy.resultCard(messages)?.key else null,
                    // A card button that needs the agent sends its text as the next message here.
                    onCardPrompt = { text ->
                        if (!vm.sendCardPrompt(text)) Refusals.tell(context, tr("You can do that when the current task finishes", "지금 작업이 끝나면 할 수 있어요"))
                    },
                )
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom))
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AnimatedVisibility(
                visible = card != null,
                // Never taller than what the composer leaves: at a large font the card scrolls inside itself.
                modifier = Modifier.weight(1f, fill = false),
                enter = fadeIn() + slideInVertically { it / 3 },
                exit = fadeOut() + slideOutVertically { it / 3 },
            ) {
                // Keep showing the last card while it animates out.
                var shown by remember { mutableStateOf<ChatCard?>(null) }
                card?.let { shown = it }
                shown?.let { key(it.id) { ChatCardView(it, onAnswer = { id, text -> vm.answer(id, text) }) } }
            }
            // GOLOS K66: the voice conversation (listening, answering, interrupt, end), only while one is on.
            com.phoneuse.ui.voice.ConversationBar()
            // GOLOS K36: what the task is doing now (TalkBack reads it as it changes) and a large Stop.
            if (HomeText.showStatus(runningHere, live, wasLive[0]) && !progress && card == null) {
                TaskStatusPanel(HomeText.status(liveSteps, asking = false), onStop = { vm.stop() })
            }
            // GOLOS K46: what was typed while the agent works waits here until its next step takes it.
            if (runningHere && queued.isNotEmpty()) QueuedInstructionChip(queued)
            // …and what the task ended before taking is said, with a way to send it as a new task.
            val left = undelivered
            if (!running && left != null && left.conversationId == current) {
                UndeliveredInstructionNotice(
                    left.texts,
                    onSend = {
                        if (!vm.sendUndelivered()) {
                            Refusals.tell(context, tr("You can do that when the current task finishes", "지금 작업이 끝나면 할 수 있어요"))
                        }
                    },
                    onClose = { vm.dismissUndelivered() },
                )
            }
            if (running && !runningHere) {
                OtherRunBanner(asking = anyCard != null && card == null, onShow = { active?.let { vm.select(it) } })
            }
            if (pending.isNotEmpty() || attach.busy()) {
                PendingAttachments(
                    pending,
                    busy = attach.busy(),
                    onRemove = { a ->
                        vm.detach(a)
                        scope.launch { store.discard(listOf(a)) }
                    },
                )
            }
            AnimatedVisibility(
                visible = attachOpen,
                enter = fadeIn() + slideInVertically { it / 3 },
                exit = fadeOut() + slideOutVertically { it / 3 },
            ) {
                AttachSheet(attach)
            }
            Composer(
                conversationId = current,
                value = input,
                onValueChange = onInput,
                onAppendSpeech = onAppendSpeech,
                placeholder = when {
                    card is ChatCard.Confirm -> tr("Say here if you want it different", "다르게 하려면 여기에 말해요")
                    card is ChatCard.Ask -> tr("You can type another answer", "다른 답을 써도 돼요")
                    progress && runningHere -> tr("Instruct differently", "다르게 지시")
                    // K46 D3: short enough not to be cut («Пока я работаю…» hid what the field is for); same words as the overlay.
                    runningHere -> tr("Add instruction…", "지시 추가…")
                    attachOpen || pending.isNotEmpty() -> tr("Ask with the photo", "사진과 함께 물어보기")
                    home -> tr("Ask me anything", "무엇이든 말해 주세요")
                    else -> tr("Message or task", "메시지 또는 할 일")
                },
                // Stop and steering belong to the run shown here; another conversation's run has the banner.
                running = runningHere,
                // The home screen has its own large mic; the composer keeps one in a conversation.
                showMic = card !is ChatCard.Confirm && !home,
                onSend = { submit() },
                onStop = { vm.stop() },
                focusRequester = focus,
                attachOpen = attachOpen,
                onAttach = { attachOpen = !attachOpen },
                hasAttachments = pending.isNotEmpty(),
            )
        }
    }
}

@Composable
private fun TopBar(
    model: String,
    fast: Boolean,
    showMenuButton: Boolean,
    onMenu: () -> Unit,
    onModelChip: () -> Unit,
    onNewChat: () -> Unit,
    brainChip: String? = null,
) {
    val c = pu
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showMenuButton) IconBtn(PuIcons.Menu, tr("Conversations", "대화 목록"), onMenu) else Spacer(Modifier.width(44.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Row(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .clickable(role = Role.Button, onClick = onModelChip)
                    .semantics {
                        contentDescription = if (brainChip != null) {
                            tr("Model: $brainChip. Change", "모델: $brainChip. 바꾸기")
                        } else {
                            tr("Model: ${modelDisplayName(model)}${if (fast) ", fast mode" else ""}. Change", "모델: ${modelDisplayName(model)}${if (fast) ", 빠른 모드" else ""}. 바꾸기")
                        }
                    }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (brainChip != null) Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(c.accent))
                Text(
                    brainChip ?: modelChipName(model),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (fast && brainChip == null) FastTag()
                Icon(PuIcons.ChevronDown, null, tint = c.textSub, modifier = Modifier.size(14.dp))
            }
        }
        IconBtn(PuIcons.Plus, tr("New chat", "새 대화"), onNewChat)
    }
}

/** Board UnfoldedSplit: "● 다른 앱 조작 중 [■ 중단]" in place of the top bar. */
@Composable
private fun ProgressHeader(onStop: () -> Unit) {
    val c = pu
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 18.dp, end = 12.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AgentDot()
        Spacer(Modifier.width(10.dp))
        Text(tr("Operating another app", "다른 앱 조작 중"), Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text)
        Row(
            Modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(c.dangerSoft)
                .clickable(role = Role.Button, onClickLabel = tr("Stop task", "작업 중단"), onClick = onStop)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(c.danger))
            Text(tr("Stop", "중단"), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.danger)
        }
    }
}

/** Shown when the agent is working in a different conversation than the one on screen. */
@Composable
private fun OtherRunBanner(asking: Boolean, onShow: () -> Unit) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .heightIn(min = 48.dp)
            .background(c.liveBg)
            .clickable(role = Role.Button, onClick = onShow)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AgentDot()
        Spacer(Modifier.width(10.dp))
        Text(
            if (asking) tr("A question is waiting in another chat", "다른 대화에서 답을 기다리고 있어요") else tr("Working in another chat", "다른 대화에서 작업 중이에요"),
            Modifier.weight(1f),
            fontSize = 13.5.sp,
            color = c.liveText,
        )
        Text(tr("View", "보기"), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = c.liveText)
    }
}

/**
 * Scrolls the reversed message list so the newest item (index 0) shows from its top: an answer taller than the
 * list would otherwise show only its end. A short answer is left where it is.
 */
private suspend fun revealNewestStart(state: LazyListState) {
    val info = state.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == 0 } ?: return
    val viewport = info.viewportSize.height - info.beforeContentPadding - info.afterContentPadding
    if (viewport <= 0 || item.size <= viewport) return
    state.scrollToItem(0, item.size - viewport)
}

/** Notifications arriving within this of each other re-read the home tiles once. */
private const val TILES_DEBOUNCE_MS = 2_000L
