package io.openharness.mobile.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.data.ChatMessage
import io.openharness.mobile.util.MessagePart
import io.openharness.mobile.ui.theme.LocalTokens
import io.openharness.mobile.ui.theme.ThemeStyle
import io.openharness.mobile.ui.theme.fontFamilyFor
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

/**
 * Follows the tail of the thread without restarting a scroll animation on every
 * token. Only one cheap scroll is issued per displayed update, and only when
 * the reader is already near the bottom (or a new message was appended).
 */
@Composable
fun FollowChatTail(listState: LazyListState, itemCount: Int, streamingLength: Int) {
    val threshold = with(LocalDensity.current) { 280.dp.roundToPx() }
    var lastCount by remember { mutableStateOf(itemCount) }
    LaunchedEffect(itemCount, streamingLength) {
        if (itemCount == 0) {
            lastCount = itemCount
            return@LaunchedEffect
        }
        // Wait for the layout of this update before measuring the last item.
        withFrameNanos { }
        val layout = listState.layoutInfo
        val last = layout.totalItemsCount - 1
        if (last < 0) return@LaunchedEffect
        val isNewMessage = itemCount > lastCount
        lastCount = itemCount
        val visible = layout.visibleItemsInfo.lastOrNull()
        val gap = if (visible == null) 0 else
            visible.offset + visible.size + layout.afterContentPadding - layout.viewportEndOffset
        val nearBottom = visible == null || visible.index < last || gap <= threshold
        if (!isNewMessage && !nearBottom) return@LaunchedEffect
        val lastInfo = layout.visibleItemsInfo.lastOrNull { it.index == last }
        if (lastInfo == null) {
            listState.scrollToItem(last)
        } else {
            val delta = lastInfo.offset + lastInfo.size + layout.afterContentPadding - layout.viewportEndOffset
            if (delta > 0) listState.scrollBy(delta.toFloat())
        }
    }
}

/** Each theme wears its own interface, not just its own palette. */
@Composable
fun ChatScreen(
    state: UiState,
    vm: AppViewModel,
    onMenu: (() -> Unit)? = null,
    showNavRow: Boolean = true
) {
    // No screen-wide animation when the agent changes: it made the whole view jump.
    when (state.theme) {
        ThemeStyle.CLAUDE -> ClaudeChat(state, vm, onMenu, showNavRow)
        ThemeStyle.GPT -> GptChat(state, vm, onMenu, showNavRow)
        ThemeStyle.HARNESS, ThemeStyle.MATERIAL, ThemeStyle.CLI -> HarnessChat(state, vm, onMenu, showNavRow)
    }
}

@Composable
private fun HarnessChat(
    state: UiState,
    vm: AppViewModel,
    onMenu: (() -> Unit)?,
    showNavRow: Boolean
) {
    val tokens = LocalTokens.current
    val listState = rememberLazyListState()
    val agent = state.data.agents.firstOrNull { it.id == state.agentId } ?: state.data.agents.firstOrNull()
    // The artifact previewed full-screen from this thread, if any.
    var openArtifact by remember { mutableStateOf<MessagePart.Artifact?>(null) }

    val visible = when {
        state.streaming.isNotEmpty() -> state.messages.filterIndexed { i, m ->
            !(m.role == "assistant" && m.content.isEmpty() && i == state.messages.lastIndex)
        } + ChatMessage("streaming", "assistant", state.streaming)
        state.busy -> state.messages + ChatMessage("thinking", "assistant", "")
        else -> state.messages.filter { !(it.role == "assistant" && it.content.isEmpty()) }
    }

    FollowChatTail(listState, visible.size, state.streaming.length)

    Column(Modifier.fillMaxSize().background(tokens.bg)) {
        if (showNavRow) ChatAgentBar(state, vm, onMenu)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (visible.isEmpty()) {
                AgentEmpty(tokens, agent?.name, agent?.description, vm, state.activeCodeProjectId.isNotEmpty(), agent?.icon ?: "sparkles")
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    itemsIndexed(visible) { _, message ->
                        MessageBubble(
                            message, agent?.icon ?: "sparkles", agent?.name ?: "OpenHarness",
                            onOpenArtifact = { openArtifact = it }, vm = vm
                        )
                    }
                }
            }
        }

        if (state.error.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(tokens.shape(10.dp))
                    .background(tokens.danger.copy(alpha = 0.12f))
                    .padding(12.dp)
            ) {
                Text(state.error, color = tokens.danger, fontSize = 12.sp)
            }
        }

        if (state.data.connections.isEmpty()) {
            Text(
                vm.t("chat.noConnectionBanner"),
                color = tokens.text3,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }

        Composer(state, vm, agent?.name)
        Spacer(Modifier.height(10.dp))

        openArtifact?.let { part ->
            ArtifactDialog(part, tokens, { key -> vm.t(key) }) { openArtifact = null }
        }
    }
}

private val AgentColors = listOf(
    0xFF4FD8BF, 0xFF5B8CF0, 0xFF9D7BF0, 0xFFE05FB0, 0xFFEF6B6B,
    0xFFE8934A, 0xFFB8C94A, 0xFF5EC46A, 0xFF4FBF9F
)

/**
 * Header row above every chat: the three-line menu button, the agent pills and
 * the Settings gear, all on one line. In code mode only the menu, project name
 * and gear are shown (the project always runs on Developer).
 */
@Composable
fun ChatAgentBar(state: UiState, vm: AppViewModel, onMenu: (() -> Unit)?) {
    val tokens = LocalTokens.current
    val codeProject = state.codeProjects.firstOrNull { it.id == state.activeCodeProjectId }
    val agent = state.data.agents.firstOrNull { it.id == state.agentId } ?: state.data.agents.firstOrNull()
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onMenu != null) {
            HarnessMenuButton(tokens, vm.t("side.menu"), onMenu)
        }
        if (state.activeCodeProjectId.isEmpty() && state.data.agents.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                contentPadding = PaddingValues(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                itemsIndexed(state.data.agents) { index, item ->
                    val selected = item.id == state.agentId
                    val bg by animateColorAsState(if (selected) tokens.accentSoft else tokens.surface, tween(220), label = "pill-bg")
                    val border by animateColorAsState(if (selected) tokens.accent else tokens.line, tween(220), label = "pill-border")
                    val scale by animateFloatAsState(if (selected) 1.04f else 1f, tween(240), label = "pill-scale")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .graphicsLayer { scaleX = scale; scaleY = scale }
                            .clip(tokens.shape(99.dp))
                            .background(bg)
                            .border(1.dp, border, tokens.shape(99.dp))
                            .clickable { if (!selected) vm.selectAgent(item.id) }
                            .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp)
                    ) {
                        Box(
                            Modifier
                                .size(22.dp)
                                .clip(tokens.circleShape)
                                .background(Color(AgentColors[index % AgentColors.size])),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                item.name.firstOrNull()?.uppercase() ?: "?",
                                color = Color(0xFF0D211D), fontSize = 10.sp, fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            item.name,
                            color = if (selected) tokens.text else tokens.text2,
                            fontSize = 12.5.sp, fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        } else {
            Text(
                codeProject?.name ?: agent?.name ?: "OpenHarness",
                color = tokens.text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp)
            )
        }
        HarnessNavIconButton("settings", tokens, vm.t("side.settings")) { vm.openSettings("appearance") }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(1.dp).background(tokens.line))
}

/** Empty thread: who answers, what it does, and how to start. */
@Composable
private fun AgentEmpty(
    tokens: io.openharness.mobile.ui.theme.Tokens,
    agentName: String?,
    agentDescription: String?,
    vm: AppViewModel,
    codeMode: Boolean = false,
    agentIcon: String = "sparkles"
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier
                .size(54.dp)
                .clip(tokens.circleShape)
                .background(tokens.accentSoft)
                .border(1.dp, tokens.accent.copy(alpha = 0.25f), tokens.circleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                HarnessIcons.of(agentIcon),
                contentDescription = null, tint = tokens.accent, modifier = Modifier.size(24.dp)
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            agentName ?: "OpenHarness",
            color = tokens.text, fontSize = 26.sp, fontWeight = FontWeight.Bold,
            fontFamily = fontFamilyFor(tokens)
        )
        Spacer(Modifier.height(10.dp))
        Text(
            agentDescription?.takeIf { it.isNotBlank() } ?: vm.t("chat.welcomeSub"),
            color = tokens.text2, fontSize = 14.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Spacer(Modifier.height(12.dp))
        Text(
            vm.t(if (codeMode) "code.chatHint" else "chat.emptyHint"),
            color = tokens.text3, fontSize = 13.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    agentIcon: String,
    agentName: String,
    onOpenArtifact: (MessagePart.Artifact) -> Unit,
    vm: AppViewModel
) {
    val tokens = LocalTokens.current
    val isUser = message.role == "user"
    Row(
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
        modifier = Modifier.fillMaxWidth()
    ) {
        if (!isUser) {
            Box(
                Modifier
                    .size(26.dp)
                    .clip(tokens.shape(8.dp))
                    .background(tokens.accentSoft)
                    .border(1.dp, tokens.accent.copy(alpha = 0.22f), tokens.shape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    HarnessIcons.of(agentIcon), contentDescription = null,
                    tint = tokens.accent, modifier = Modifier.size(14.dp)
                )
            }
            Spacer(Modifier.width(9.dp))
        }
        Column(
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
            modifier = Modifier.fillMaxWidth(if (isUser) 0.86f else 1f)
        ) {
            Text(
                (if (isUser) vm.t("chat.you") else agentName).uppercase(),
                color = tokens.text3, fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp
            )
            Spacer(Modifier.height(4.dp))
            Box(
                if (isUser) {
                    Modifier
                        .clip(tokens.shape(if (tokens.material) 16.dp else 14.dp))
                        .background(if (tokens.material) tokens.primaryContainer else tokens.surface)
                        .border(1.dp, if (tokens.material) Color.Transparent else tokens.line, tokens.shape(if (tokens.material) 16.dp else 14.dp))
                        .padding(horizontal = 13.dp, vertical = 9.dp)
                } else {
                    Modifier.padding(end = 4.dp)
                }
            ) {
                Column {
                    if (message.content.isNotEmpty()) {
                        MessageContent(
                            content = message.content,
                            tokens = tokens,
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            t = { key -> vm.t(key) },
                            onOpenArtifact = onOpenArtifact
                        )
                    }
                    AttachmentNames(message.attachments, tokens)
                    when {
                        message.id == "thinking" -> ThinkingStatus(
                            tokens,
                            vm.thinkingPhrases(),
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                        message.id == "streaming" -> {
                            Spacer(Modifier.height(7.dp))
                            StreamingDots(tokens)
                        }
                        message.content.isEmpty() -> Text("…", color = tokens.text3, fontSize = 13.5.sp)
                    }
                }
            }
        }
    }
}

/** Composer: a bordered card with the input on top and the model tools below. */
@Composable
private fun Composer(state: UiState, vm: AppViewModel, agentName: String?) {
    val tokens = LocalTokens.current
    val shape = tokens.shape(if (tokens.material) 24.dp else 16.dp)
    val connection = state.data.connections.firstOrNull()

    Column(Modifier.padding(horizontal = 12.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(if (tokens.material) tokens.surface2 else tokens.surface)
                .border(1.dp, if (tokens.material) tokens.line else tokens.lineStrong, shape)
        ) {
            PendingAttachments(state, vm, tokens)
            OutlinedTextField(
                value = state.input,
                onValueChange = vm::setInput,
                placeholder = {
                    Text(
                        agentName?.let { vm.t("chat.placeholderAgent", mapOf("agent" to it)) }
                            ?: vm.t("chat.placeholder"),
                        color = tokens.text3, fontSize = 13.5.sp
                    )
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Default
                ),
                keyboardActions = KeyboardActions(),
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    focusedTextColor = tokens.text,
                    unfocusedTextColor = tokens.text,
                    cursorColor = tokens.accent
                )
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp, bottom = 6.dp)
            ) {
                if (connection == null) {
                    Text(
                        vm.t("top.noConnectionApi"),
                        color = tokens.danger,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    ModelButton(state, vm, tokens, fontSize = 10, emphasized = false, modifier = Modifier.weight(1f))
                }
                AttachButton(vm, tokens)
                Spacer(Modifier.width(7.dp))
                AutoChip(state, vm)
                Spacer(Modifier.width(7.dp))
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(tokens.shape(if (tokens.material) 16.dp else 9.dp))
                        .background(
                            when {
                                state.busy -> tokens.danger
                                state.input.isBlank() -> tokens.surface2
                                else -> tokens.accent
                            }
                        )
                        .clickable(enabled = state.busy || state.input.isNotBlank() || state.attachments.isNotEmpty()) {
                            if (state.busy) vm.stopChat() else vm.send()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (state.busy) HarnessIcons.of("stop") else HarnessIcons.of("send"),
                        contentDescription = if (state.busy) vm.t("chat.stop") else vm.t("chat.send"),
                        tint = if (state.input.isBlank() && !state.busy) tokens.text3 else tokens.accentInk,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            vm.t("chat.enterHint"),
            color = tokens.text3, fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}

private fun AppViewModel.thinkingPhrases(): List<String> =
    listOf(t("think.1"), t("think.2"), t("think.3"), t("think.4"))

/** “Auto” toggles automatic model selection straight from the chat. */
@Composable
private fun AutoChip(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    Box(
        modifier = Modifier
            .clip(tokens.shape(99.dp))
            .background(if (state.autoModel) tokens.accentSoft else tokens.surface2)
            .clickable { vm.toggleAutoModel() }
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(
            vm.t("chat.auto"),
            color = if (state.autoModel) tokens.accent else tokens.text3,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
