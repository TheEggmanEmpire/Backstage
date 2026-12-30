package com.eggman.backstage.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DoNotDisturbOn
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eggman.backstage.agent.ReadinessCheck
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.automation.QuickActionStore
import com.eggman.backstage.ui.AgentViewModel
import com.eggman.backstage.ui.BackstageCard
import com.eggman.backstage.ui.CONTENT_MAX_WIDTH
import com.eggman.backstage.ui.HEADER_HEIGHT
import com.eggman.backstage.ui.StatusText
import com.eggman.backstage.ui.components.BackstageProgress
import com.eggman.backstage.ui.components.GroupHeading
import com.eggman.backstage.ui.components.ListRow
import com.eggman.backstage.ui.components.SegmentedGroup
import com.eggman.backstage.ui.hidden.HiddenScreensPane

private val examples = listOf(
    Icons.Outlined.MusicNote to "Open YouTube on the desktop and play some lo-fi music",
    Icons.Outlined.MailOutline to "Check my unread messages and summarise them",
    Icons.Outlined.DoNotDisturbOn to "Turn on Do Not Disturb until 8 am",
    Icons.Outlined.Restaurant to "Find a 2-person table for Friday 7 pm near me",
)

/** Below this height next to the keyboard, the target choice takes one line. */
private const val SHORT_ROOM = 480

/** [menu]: the menu button, or null while the menu stays open beside the chat. */
@Composable
fun ChatScreen(vm: AgentViewModel, onOpenSetup: () -> Unit, modifier: Modifier = Modifier, menu: (@Composable () -> Unit)? = null) {
    val state by vm.agent.collectAsState()
    val transcript by vm.transcript.collectAsState()
    val coreInstalled by vm.coreInstalled.collectAsState()
    val list = rememberLazyListState()
    val thread by vm.threadId.collectAsState()
    val current = ChatTasks.shown(state, thread)
    val active = StatusText.isActive(current)
    val question = current?.question?.takeIf { current.status == TaskStatus.WAITING_FOR_USER }

    // The chips are one shared target: pick up a change made in the popup chat or Settings.
    LaunchedEffect(Unit) { vm.refreshTarget() }
    // Questions, Stop and the input row must stay reachable: what is above them scrolls once it needs too much room.
    val keyboard = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp().value.toInt() }
    val room = LocalConfiguration.current.screenHeightDp - keyboard
    // Large text needs more of it.
    val tight = room / LocalDensity.current.fontScale < SHORT_ROOM
    val plan = current?.plan.orEmpty().takeIf { active || current?.status == TaskStatus.SUCCEEDED }.orEmpty()
    val subAgents = current?.subAgents.orEmpty().takeIf { active || current?.finishedAtMs != null }.orEmpty()
    // With little room the plan and the sub-agents scroll with the conversation, above its first message.
    val leading = if (tight) listOf(plan, subAgents).count { it.isNotEmpty() } else 0
    LaunchedEffect(transcript.entries.size) {
        if (transcript.entries.isNotEmpty()) list.animateScrollToItem(leading + transcript.entries.size - 1)
    }

    Column(modifier.fillMaxSize().imePadding()) {
        TitleRow(vm, menu)
        // The per-app screens and the DeX desktop; the popup chat does not get them.
        val selected by vm.target.collectAsState()
        val hiddenChosen = (state.current?.takeIf(StatusText::isActive)?.resolvedTarget ?: selected) == Target.HIDDEN
        var screensCollapsed by remember { mutableStateOf(vm.settings.appScreensCollapsed) }
        StageLayout(Modifier.weight(1f).fillMaxWidth(), stage = {
            HiddenScreensPane(hiddenChosen, screensCollapsed, { screensCollapsed = it; vm.settings.appScreensCollapsed = it },
                Modifier.heightIn(max = (room * if (question != null) 0.25f else 0.55f).dp))
            DesktopPane(vm, screensFirst = hiddenChosen, compact = question != null || tight)
        }, bottom = {
            Column(Modifier.widthIn(max = CONTENT_MAX_WIDTH)) {
                if (question != null) QuestionBar(question.text, question.confirm, question.choices, onAnswer = { vm.answer(it, current.id, question.text) },
                    modifier = Modifier.weight(1f, fill = false), maxTextHeight = (room * if (tight) 0.14f else 0.28f).coerceIn(72f, 240f).dp)
                // The answer comes first: with little room the target can be changed again after it.
                if (question == null || !tight) ChatTargetRow(vm, compact = tight)
                ChatInputRow(vm, state, onMic = { vm.startVoice(autoSubmit = question == null) })
            }
        }) {
            Column(Modifier.widthIn(max = CONTENT_MAX_WIDTH).fillMaxSize()) {
                if (!coreInstalled) Banner("The agent core is not available in this build.", null, null)
                else if (!StatusText.isActive(state.current)) ReadinessCheck.setupProblems(state.ready).firstOrNull()?.let { Banner(it, "Fix", onOpenSetup) }

                OtherTaskBar(vm, state)
                if (active && current != null) BackstageProgress(Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    if (current.maxSteps > 0) current.step.toFloat() / current.maxSteps else null)
                val cards = Modifier.heightIn(max = (room * if (tight) 0.5f else 0.24f).dp).padding(vertical = 4.dp)
                if (!tight) {
                    if (plan.isNotEmpty()) PlanCard(plan, cards.padding(horizontal = 12.dp))
                    if (subAgents.isNotEmpty()) SubAgentsCard(subAgents, cards.padding(horizontal = 12.dp))
                }

                val showThreads by vm.showThreads.collectAsState()
                if (showThreads) ThreadList(vm, Modifier.weight(1f))
                else if (transcript.entries.isEmpty()) EmptyChat(vm, Modifier.weight(1f))
                else LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                    if (tight && plan.isNotEmpty()) item(key = "plan") { PlanCard(plan, cards) }
                    if (tight && subAgents.isNotEmpty()) item(key = "subAgents") { SubAgentsCard(subAgents, cards) }
                    transcriptItems(transcript.entries, question?.text)
                }
            }
        }
    }
}

@Composable
private fun TitleRow(vm: AgentViewModel, menu: (@Composable () -> Unit)?) {
    val state by vm.agent.collectAsState()
    val thread by vm.threadId.collectAsState()
    Row(Modifier.fillMaxWidth().heightIn(min = HEADER_HEIGHT).padding(start = if (menu == null) 12.dp else 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        menu?.invoke()
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            val style = MaterialTheme.typography.titleLarge
            Text(if (menu == null) "Home" else "Backstage", style = style, maxLines = 1, overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = style.fontSize))
            ChatTitle.status(state, thread)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                    maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1, overflow = TextOverflow.Ellipsis)
            }
        }
        ThreadButtons(vm)
    }
}

/** Whether a page of this size (dp) has room for the live screens next to the conversation instead of above it. */
internal fun stageBeside(widthDp: Float, heightDp: Float): Boolean = widthDp >= 840 && widthDp > heightDp * 1.1f

/**
 * The live screens ([stage]), the conversation and what must stay reachable below it ([bottom]: question, target, text
 * field): one above the other, or the screens beside the rest in a wide window. [bottom] gets its height first, then the
 * screens, which scroll when they need more than most of the rest. All keep their place in the tree, so turning or resizing
 * the window never restarts the live picture. An empty stage takes no room.
 */
@Composable
private fun StageLayout(modifier: Modifier, stage: @Composable () -> Unit, bottom: @Composable () -> Unit, conversation: @Composable () -> Unit) = Layout(
    content = {
        Column(Modifier.verticalScroll(rememberScrollState())) { stage() }
        Box(contentAlignment = Alignment.TopCenter) { bottom() }
        Box(contentAlignment = Alignment.TopCenter) { conversation() }
    }, modifier = modifier.clipToBounds(),
) { (stageBox, bottomBox, conversationBox), constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val beside = stageBeside(width.toDp().value, height.toDp().value)
    val stageWidth = if (beside) width * 46 / 100 else width
    // Beside the chat the width depends on whether there is a stage at all, so it is measured first there.
    val sideStage = if (beside) stageBox.measure(Constraints(minWidth = stageWidth, maxWidth = stageWidth, maxHeight = height)) else null
    val side = sideStage != null && sideStage.height > 0
    val talkWidth = if (side) width - stageWidth else width
    val foot = bottomBox.measure(Constraints(minWidth = talkWidth, maxWidth = talkWidth, maxHeight = height))
    val rest = height - foot.height
    val live = sideStage ?: stageBox.measure(Constraints(minWidth = width, maxWidth = width, maxHeight = rest * 3 / 4))
    val above = if (side) 0 else live.height
    val talk = conversationBox.measure(Constraints.fixed(talkWidth, rest - above))
    layout(width, height) {
        live.placeRelative(if (side) talkWidth else 0, 0)
        talk.placeRelative(0, above)
        foot.placeRelative(0, rest)
    }
}

/** A chat without messages: what the agent is for, the user's quick actions and some ideas. A tap fills the text field. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EmptyChat(vm: AgentViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val quick = remember { QuickActionStore.get(context).list() }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(Modifier.size(56.dp), MaterialShapes.Cookie9Sided.toShape(), MaterialTheme.colorScheme.primaryContainer) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(28.dp)) }
            }
            Text("Tell Backstage what to do. It can work on the desktop in the background, so your phone stays yours.",
                Modifier.widthIn(max = 420.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
        if (quick.isNotEmpty()) Suggestions("Quick actions", quick.map { Icons.Outlined.Bolt to it.name }) { i -> vm.updateDraft(quick[i].prompt); vm.target.value = quick[i].target }
        Suggestions("Ideas", examples) { i -> vm.updateDraft(examples[i].second) }
    }
}

@Composable
private fun Suggestions(title: String, rows: List<Pair<ImageVector, String>>, onPick: (Int) -> Unit) = Column {
    GroupHeading(title)
    SegmentedGroup { rows.forEachIndexed { i, (icon, label) -> ListRow(label, icon = icon, onClick = { onPick(i) }) } }
}

@Composable
private fun Banner(text: String, action: String?, onAction: (() -> Unit)?) {
    BackstageCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), containerColor = MaterialTheme.colorScheme.errorContainer) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Warning, null, Modifier.size(20.dp))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (action != null && onAction != null) FilledTonalButton(onClick = onAction) { Text(action) }
        }
    }
}
