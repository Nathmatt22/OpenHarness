package io.openharness.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.data.ChatMessage
import io.openharness.mobile.util.MessagePart
import io.openharness.mobile.ui.theme.LocalTokens
import io.openharness.mobile.ui.theme.Tokens
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

/**
 * Claude and ChatGPT are not just palettes: each one gets the layout its users
 * know — greeting, message shape, composer placement, top bar and sidebar.
 * The OpenHarness identity keeps its own screen in ChatScreen.kt.
 */

private fun chatMessages(state: UiState): List<ChatMessage> = when {
    state.streaming.isNotEmpty() -> state.messages.filterIndexed { index, message ->
        !(message.role == "assistant" && message.content.isEmpty() && index == state.messages.lastIndex)
    } + ChatMessage("streaming", "assistant", state.streaming)
    state.busy -> state.messages + ChatMessage("thinking", "assistant", "")
    else -> state.messages.filter { !(it.role == "assistant" && it.content.isEmpty()) }
}

private fun AppViewModel.phrases(): List<String> =
    listOf(t("think.1"), t("think.2"), t("think.3"), t("think.4"))

// ── Claude ────────────────────────────────────────────────────────────────
@Composable
fun ClaudeChat(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    val listState = rememberLazyListState()
    val messages = chatMessages(state)
    val agent = state.data.agents.firstOrNull { it.id == state.agentId } ?: state.data.agents.firstOrNull()
    var openArtifact by remember { mutableStateOf<MessagePart.Artifact?>(null) }

    LaunchedEffect(messages.size, state.streaming.length) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(Modifier.fillMaxSize().background(tokens.bg)) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (messages.isEmpty()) {
                ClaudeGreeting(tokens, vm)
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 14.dp, bottom = 18.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(22.dp)
                ) {
                    itemsIndexed(messages) { _, message ->
                        ClaudeMessage(
                            message, agent?.name ?: "Claude", tokens,
                            onOpenArtifact = { openArtifact = it }, vm = vm
                        )
                    }
                }
            }
        }

        ChatError(state, tokens)
        ClaudeComposer(state, vm)

        openArtifact?.let { part ->
            ArtifactDialog(part, tokens, { key -> vm.t(key) }) { openArtifact = null }
        }
    }
}

@Composable
private fun ClaudeGreeting(tokens: Tokens, vm: AppViewModel) {
    val suggestions = listOf(vm.t("claude.s1"), vm.t("claude.s2"), vm.t("claude.s3"))
    Column(
        Modifier.fillMaxSize().padding(horizontal = 22.dp),
        verticalArrangement = Arrangement.Center
    ) {
        BrandMark(tokens, 40)
        Spacer(Modifier.height(18.dp))
        Text(
            vm.t("claude.greeting"),
            color = tokens.text,
            fontSize = 30.sp,
            fontFamily = FontFamily.Serif,
            lineHeight = 36.sp
        )
        Spacer(Modifier.height(6.dp))
        Text(vm.t("claude.greetingSub"), color = tokens.text3, fontSize = 14.sp)
        Spacer(Modifier.height(22.dp))
        suggestions.forEach { suggestion ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(tokens.shape(14.dp))
                    .background(tokens.surface)
                    .border(1.dp, tokens.line, tokens.shape(14.dp))
                    .clickable { vm.setInput(suggestion) }
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Text(suggestion, color = tokens.text2, fontSize = 13.5.sp)
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ClaudeMessage(
    message: ChatMessage,
    agentName: String,
    tokens: Tokens,
    onOpenArtifact: (MessagePart.Artifact) -> Unit,
    vm: AppViewModel
) {
    if (message.role == "user") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                Modifier
                    .fillMaxWidth(0.86f)
                    .clip(tokens.shape(18.dp))
                    .background(tokens.surface2)
                    .padding(horizontal = 15.dp, vertical = 12.dp)
            ) {
                Column {
                    MessageContent(
                        content = message.content,
                        tokens = tokens,
                        fontSize = 14.5.sp,
                        lineHeight = 21.sp,
                        t = { key -> vm.t(key) },
                        onOpenArtifact = onOpenArtifact
                    )
                    AttachmentNames(message.attachments, tokens)
                }
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .size(24.dp)
                .clip(tokens.shape(7.dp))
                .background(tokens.accentSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(HarnessIcons.of("sparkles"), contentDescription = null, tint = tokens.accent, modifier = Modifier.size(14.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(agentName, color = tokens.text3, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            when {
                message.id == "thinking" -> ThinkingStatus(tokens, vm.phrases())
                message.content.isEmpty() -> Text("…", color = tokens.text3, fontSize = 14.5.sp)
                else -> {
                    MessageContent(
                        content = message.content,
                        tokens = tokens,
                        fontSize = 14.5.sp,
                        lineHeight = 22.sp,
                        t = { key -> vm.t(key) },
                        onOpenArtifact = onOpenArtifact
                    )
                    if (message.id == "streaming") {
                        Spacer(Modifier.height(8.dp))
                        StreamingDots(tokens)
                    }
                }
            }
        }
    }
}

@Composable
private fun ClaudeComposer(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    val connection = state.data.connections.firstOrNull()
    val model = when {
        state.autoModel && state.autoPicked.isNotEmpty() -> state.autoPicked
        state.lastModel.isNotEmpty() -> state.lastModel
        else -> connection?.model ?: ""
    }

    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(tokens.shape(18.dp))
                .background(tokens.surface)
                .border(1.dp, tokens.line, tokens.shape(18.dp))
                .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 8.dp)
        ) {
            Column {
                PendingAttachments(state, vm, tokens)
                BasicTextField(
                    value = state.input,
                    onValueChange = vm::setInput,
                    textStyle = TextStyle(color = tokens.text, fontSize = 15.sp, lineHeight = 21.sp),
                    cursorBrush = SolidColor(tokens.accent),
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                ) { inner ->
                    if (state.input.isEmpty()) {
                        Text(vm.t("chat.placeholder"), color = tokens.text3, fontSize = 15.sp)
                    }
                    inner()
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.data.connections.isEmpty()) {
                        Text(model, color = tokens.text3, fontSize = 10.5.sp, maxLines = 1, modifier = Modifier.weight(1f))
                    } else {
                        ModelButton(state, vm, tokens, fontSize = 10, emphasized = false, modifier = Modifier.weight(1f))
                    }
                    if (state.data.connections.isNotEmpty()) {
                        AutoChipSmall(state, vm)
                    }
                    Spacer(Modifier.width(8.dp))
                    AttachButton(vm, tokens)
                    Spacer(Modifier.width(6.dp))
                    SendButton(
                        tokens = tokens,
                        busy = state.busy,
                        enabled = state.busy || state.input.isNotBlank() || state.attachments.isNotEmpty(),
                        size = 32.dp,
                        shape = tokens.shape(10.dp),
                        onClick = { if (state.busy) vm.stopChat() else vm.send() }
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            vm.t("claude.hint"),
            color = tokens.text3,
            fontSize = 10.sp,
            modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}

// ── ChatGPT ───────────────────────────────────────────────────────────────
@Composable
fun GptChat(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    val listState = rememberLazyListState()
    val messages = chatMessages(state)
    var openArtifact by remember { mutableStateOf<MessagePart.Artifact?>(null) }

    LaunchedEffect(messages.size, state.streaming.length) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(Modifier.fillMaxSize().background(tokens.bg)) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (messages.isEmpty()) {
                Column(
                    Modifier.fillMaxSize().padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        vm.t("gpt.greeting"),
                        color = tokens.text,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(vm.t("gpt.s1"), vm.t("gpt.s2")).forEach { suggestion ->
                            Box(
                                Modifier
                                    .clip(tokens.shape(20.dp))
                                    .border(1.dp, tokens.lineStrong, tokens.shape(20.dp))
                                    .clickable { vm.setInput(suggestion) }
                                    .padding(horizontal = 14.dp, vertical = 9.dp)
                            ) {
                                Text(suggestion, color = tokens.text2, fontSize = 12.5.sp)
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 16.dp, bottom = 20.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    itemsIndexed(messages) { _, message ->
                        GptMessage(message, tokens, onOpenArtifact = { openArtifact = it }, vm = vm)
                    }
                }
            }
        }

        ChatError(state, tokens)
        GptComposer(state, vm)

        openArtifact?.let { part ->
            ArtifactDialog(part, tokens, { key -> vm.t(key) }) { openArtifact = null }
        }
    }
}

@Composable
private fun GptMessage(
    message: ChatMessage,
    tokens: Tokens,
    onOpenArtifact: (MessagePart.Artifact) -> Unit,
    vm: AppViewModel
) {
    if (message.role == "user") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                Modifier
                    .fillMaxWidth(0.84f)
                    .clip(tokens.shape(24.dp))
                    .background(tokens.surface2)
                    .padding(horizontal = 16.dp, vertical = 11.dp)
            ) {
                Column {
                    MessageContent(
                        content = message.content,
                        tokens = tokens,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        t = { key -> vm.t(key) },
                        onOpenArtifact = onOpenArtifact
                    )
                    AttachmentNames(message.attachments, tokens)
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth(0.96f)) {
        when {
            message.id == "thinking" -> ThinkingStatus(tokens, vm.phrases(), fontSize = 13)
            message.content.isEmpty() -> Text("…", color = tokens.text3, fontSize = 15.sp)
            else -> {
                MessageContent(
                    content = message.content,
                    tokens = tokens,
                    fontSize = 15.sp,
                    lineHeight = 23.sp,
                    t = { key -> vm.t(key) },
                    onOpenArtifact = onOpenArtifact
                )
                if (message.id == "streaming") {
                    Spacer(Modifier.height(8.dp))
                    StreamingDots(tokens)
                }
            }
        }
    }
}

@Composable
private fun GptComposer(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    val connection = state.data.connections.firstOrNull()
    val model = when {
        state.autoModel && state.autoPicked.isNotEmpty() -> state.autoPicked
        state.lastModel.isNotEmpty() -> state.lastModel
        else -> connection?.model ?: ""
    }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(tokens.shape(26.dp))
                .background(tokens.surface2)
                .padding(start = 18.dp, end = 6.dp, top = 12.dp, bottom = 6.dp)
        ) {
            Column {
                PendingAttachments(state, vm, tokens)
                Row(verticalAlignment = Alignment.Bottom) {
                    BasicTextField(
                        value = state.input,
                        onValueChange = vm::setInput,
                        textStyle = TextStyle(color = tokens.text, fontSize = 15.sp, lineHeight = 21.sp),
                        cursorBrush = SolidColor(tokens.accent),
                        maxLines = 5,
                        modifier = Modifier.weight(1f)
                    ) { inner ->
                        if (state.input.isEmpty()) {
                            Text(vm.t("chat.placeholder"), color = tokens.text3, fontSize = 15.sp)
                        }
                        inner()
                    }
                    Spacer(Modifier.width(8.dp))
                    AttachButton(vm, tokens, size = 28.dp, shape = tokens.circleShape)
                    Spacer(Modifier.width(6.dp))
                    SendButton(
                        tokens = tokens,
                        busy = state.busy,
                        enabled = state.busy || state.input.isNotBlank() || state.attachments.isNotEmpty(),
                        size = 34.dp,
                        shape = tokens.circleShape,
                        onClick = { if (state.busy) vm.stopChat() else vm.send() }
                    )
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (state.data.connections.isNotEmpty()) {
                ModelButton(state, vm, tokens, fontSize = 10, emphasized = false)
            } else if (model.isNotEmpty()) {
                Text(model, color = tokens.text3, fontSize = 10.sp, maxLines = 1)
            }
            Spacer(Modifier.width(6.dp))
            AutoChipSmall(state, vm)
        }
        Spacer(Modifier.height(4.dp))
        Text(vm.t("gpt.hint"), color = tokens.text3, fontSize = 9.5.sp)
    }
}

// ── shared bits ───────────────────────────────────────────────────────────
@Composable
private fun ChatError(state: UiState, tokens: Tokens) {
    if (state.error.isEmpty()) return
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .clip(tokens.shape(10.dp))
            .background(tokens.danger.copy(alpha = 0.12f))
            .padding(11.dp)
    ) {
        Text(state.error, color = tokens.danger, fontSize = 12.sp)
    }
}

@Composable
private fun SendButton(
    tokens: Tokens,
    busy: Boolean,
    enabled: Boolean,
    size: Dp,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(
                when {
                    busy -> tokens.danger
                    enabled -> tokens.accent
                    else -> tokens.surface3
                }
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            HarnessIcons.of(if (busy) "stop" else "send"),
            contentDescription = null,
            tint = if (!busy && !enabled) tokens.text3 else Color.White,
            modifier = Modifier.size(size * 0.52f)
        )
    }
}

@Composable
private fun AutoChipSmall(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    Box(
        Modifier
            .clip(tokens.shape(99.dp))
            .background(if (state.autoModel) tokens.accentSoft else tokens.surface3)
            .clickable { vm.toggleAutoModel() }
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(
            vm.t("chat.auto"),
            color = if (state.autoModel) tokens.accent else tokens.text3,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * Provider + model picker shown in every composer (Harness, Claude, ChatGPT).
 * Lists each configured provider and its models; tapping one applies it to
 * the open thread right away (and leaves Automatic mode).
 */
@Composable
fun ModelButton(
    state: UiState,
    vm: AppViewModel,
    tokens: Tokens,
    fontSize: Int,
    emphasized: Boolean,
    modifier: Modifier = Modifier
) {
    var open by remember { mutableStateOf(false) }
    val connection = state.data.connections.firstOrNull { it.id == state.chosenConnectionId }
        ?: state.data.connections.firstOrNull()
    val modelOf = when {
        state.autoModel && state.autoPicked.isNotEmpty() -> state.autoPicked
        state.manualModel.isNotEmpty() -> state.manualModel
        state.lastModel.isNotEmpty() -> state.lastModel
        else -> connection?.model.orEmpty()
    }
    val label = when {
        connection == null -> vm.t("chat.modelNone")
        state.autoModel -> "Auto · " + (state.autoPicked.ifEmpty { modelOf }).ifEmpty { connection.name }
        else -> connection.name + (if (modelOf.isNotEmpty()) " · $modelOf" else "")
    }
    Box(modifier) {
        Row(
            Modifier
                .clip(tokens.shape(9.dp))
                .clickable {
                    if (!open) vm.loadModels()
                    open = true
                }
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                color = if (emphasized) tokens.text else tokens.text3,
                fontSize = fontSize.sp,
                fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(Modifier.width(3.dp))
            Icon(
                HarnessIcons.of("chevron"),
                contentDescription = null,
                tint = tokens.text3,
                modifier = Modifier.size(15.dp)
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = {
                    Text(
                        vm.t("chat.autoMode"),
                        color = if (state.autoModel) tokens.accent else tokens.text,
                        fontSize = 14.sp
                    )
                },
                onClick = {
                    open = false
                    if (!state.autoModel) vm.toggleAutoModel()
                }
            )
            state.data.connections.forEach { conn ->
                val isCurrent = conn.id == connection?.id
                val configured = conn.modelList()
                val extra = if (isCurrent) state.models.filter { it !in configured } else emptyList()
                DropdownMenuItem(
                    text = {
                        Text(
                            vm.t("chat.provider") + " · " + conn.name,
                            color = if (isCurrent) tokens.accent else tokens.text2,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    onClick = {
                        open = false
                        val first = configured.firstOrNull()
                        if (first != null) vm.selectConnectionModel(conn.id, first)
                    }
                )
                val options = configured + extra
                options.forEach { id ->
                    val current = !state.autoModel && id == state.manualModel && conn.id == state.chosenConnectionId
                    DropdownMenuItem(
                        text = {
                            Text(
                                "  " + id,
                                color = if (current) tokens.accent else tokens.text,
                                fontSize = 13.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        onClick = {
                            open = false
                            vm.selectConnectionModel(conn.id, id)
                        }
                    )
                }
                if (isCurrent && state.modelsLoading) {
                    DropdownMenuItem(
                        text = { Text(vm.t("chat.modelsLoading"), color = tokens.text3, fontSize = 12.sp) },
                        onClick = {}
                    )
                }
            }
            if (state.data.connections.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(vm.t("chat.modelsNone"), color = tokens.text3, fontSize = 13.sp) },
                    onClick = { open = false; vm.go(Screen.SETTINGS) }
                )
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 4.dp)) { Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.line)) }
            DropdownMenuItem(
                text = { Text(vm.t("chat.configureModels"), color = tokens.text2, fontSize = 12.5.sp) },
                onClick = { open = false; vm.go(Screen.SETTINGS) }
            )
        }
    }
}

// ── top bars ──────────────────────────────────────────────────────────────
@Composable
fun ClaudeTopbar(state: UiState, vm: AppViewModel, onMenu: () -> Unit, onNewChat: () -> Unit) {
    val tokens = LocalTokens.current
    Column {
        Box(Modifier.fillMaxWidth().background(tokens.bg).padding(horizontal = 10.dp, vertical = 11.dp)) {
            TopbarIcon("layers", tokens.text2, vm.t("side.menu"), onMenu, Modifier.align(Alignment.CenterStart))
            Text(
                if (state.screen == Screen.CHAT) "Claude" else screenTitle(state, vm),
                color = tokens.text,
                fontSize = 17.sp,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.align(Alignment.Center)
            )
            TopbarIcon("plus", tokens.text2, vm.t("side.newChat"), onNewChat, Modifier.align(Alignment.CenterEnd))
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.line))
    }
}

@Composable
fun GptTopbar(state: UiState, vm: AppViewModel, onMenu: () -> Unit, onNewChat: () -> Unit) {
    val tokens = LocalTokens.current
    val connection = state.data.connections.firstOrNull()
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .background(tokens.bg)
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TopbarIcon("layers", tokens.text, vm.t("side.menu"), onMenu)
            Spacer(Modifier.width(4.dp))
            if (state.screen == Screen.CHAT && connection != null) {
                ModelButton(state, vm, tokens, fontSize = 15, emphasized = true, modifier = Modifier.weight(1f))
            } else {
                Text(
                    if (state.screen == Screen.CHAT) "ChatGPT" else screenTitle(state, vm),
                    color = tokens.text,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
            }
            TopbarIcon("edit", tokens.text, vm.t("side.newChat"), onNewChat)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.line))
    }
}

@Composable
private fun TopbarIcon(name: String, tint: Color, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = io.openharness.mobile.ui.theme.LocalTokens.current
    Box(
        modifier
            .size(38.dp)
            .clip(tokens.shape(10.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(HarnessIcons.of(name), contentDescription = description, tint = tint, modifier = Modifier.size(19.dp))
    }
}

private fun screenTitle(state: UiState, vm: AppViewModel): String = when (state.screen) {
    Screen.SETTINGS -> vm.t("top.settings")
    Screen.STUDY -> vm.t("study.pageTitle")
    Screen.CODE -> vm.t("code.pageTitle")
    Screen.TEAM -> vm.t("top.team")
    Screen.REMOTE -> vm.t("top.remote")
    else -> vm.t("side.newChat")
}

// ── sidebars ──────────────────────────────────────────────────────────────
@Composable
fun ClaudeSidebar(state: UiState, vm: AppViewModel, close: () -> Unit) {
    val tokens = LocalTokens.current
    Column(
        Modifier
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 18.dp)
    ) {
        Text("Claude", color = tokens.text, fontSize = 21.sp, fontFamily = FontFamily.Serif)
        Spacer(Modifier.height(16.dp))
        SidebarAction("plus", vm.t("side.newChat"), tokens) { vm.newChat(); close() }
        SidebarAction("code", vm.t("code.newProject"), tokens, primary = true) { vm.openCodeWizard(); close() }
        Spacer(Modifier.height(14.dp))
        SidebarModes(state, vm, tokens, close)
        Spacer(Modifier.height(18.dp))
        Text(vm.t("side.chats"), color = tokens.text3, fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        SidebarHistory(state, vm, tokens, close)
        Spacer(Modifier.height(18.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.line))
        Spacer(Modifier.height(10.dp))
        SidebarAction("settings", vm.t("side.settings"), tokens) { vm.go(Screen.SETTINGS); close() }
        SidebarAction(
            "globe",
            if (state.light) vm.t("side.darkTheme") else vm.t("side.lightTheme"),
            tokens
        ) { vm.toggleTheme() }
    }
}

@Composable
fun GptSidebar(state: UiState, vm: AppViewModel, close: () -> Unit) {
    val tokens = LocalTokens.current
    Column(
        Modifier
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 18.dp)
    ) {
        Text("ChatGPT", color = tokens.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(14.dp))
        SidebarAction("plus", vm.t("side.newChat"), tokens, primary = true) { vm.newChat(); close() }
        SidebarAction("code", vm.t("code.newProject"), tokens) { vm.openCodeWizard(); close() }
        Spacer(Modifier.height(14.dp))
        SidebarModes(state, vm, tokens, close)
        Spacer(Modifier.height(16.dp))
        Text(vm.t("side.chats"), color = tokens.text3, fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        SidebarHistory(state, vm, tokens, close)
        Spacer(Modifier.height(18.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.line))
        Spacer(Modifier.height(10.dp))
        SidebarAction("settings", vm.t("side.settings"), tokens) { vm.go(Screen.SETTINGS); close() }
        SidebarAction(
            "globe",
            if (state.light) vm.t("side.darkTheme") else vm.t("side.lightTheme"),
            tokens
        ) { vm.toggleTheme() }
    }
}

/**
 * Individual / Team / Remote, the three spaces the OpenHarness sidebar has.
 * Claude and ChatGPT keep their own sidebar look, so this is a quiet list
 * rather than the segmented control of the Harness theme.
 */
@Composable
private fun SidebarModes(state: UiState, vm: AppViewModel, tokens: Tokens, close: () -> Unit) {
    Text(vm.t("side.workspace"), color = tokens.text3, fontSize = 11.sp)
    Spacer(Modifier.height(6.dp))
    SidebarModeRow("chat", vm.t("side.solo"), state.screen == Screen.CHAT, tokens) {
        vm.go(Screen.CHAT); close()
    }
    SidebarModeRow("code", vm.t("side.code"), state.screen == Screen.CODE, tokens) {
        vm.go(Screen.CODE); close()
    }
    SidebarModeRow("study", vm.t("side.study"), state.screen == Screen.STUDY, tokens) {
        vm.go(Screen.STUDY); close()
    }
    SidebarModeRow("users", vm.t("side.team"), state.screen == Screen.TEAM, tokens) {
        vm.go(Screen.TEAM); close()
    }
    SidebarModeRow("globe", vm.t("side.remote"), state.screen == Screen.REMOTE, tokens) {
        vm.go(Screen.REMOTE); close()
    }
}

@Composable
private fun SidebarModeRow(
    icon: String,
    label: String,
    active: Boolean,
    tokens: Tokens,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(tokens.shape(8.dp))
            .background(if (active) tokens.surface2 else tokens.bg)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            HarnessIcons.of(icon),
            contentDescription = null,
            tint = if (active) tokens.accent else tokens.text3,
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(9.dp))
        Text(
            label,
            color = if (active) tokens.text else tokens.text2,
            fontSize = 12.5.sp,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        if (active) {
            Box(Modifier.size(5.dp).clip(tokens.circleShape).background(tokens.accent))
        }
    }
    Spacer(Modifier.height(2.dp))
}

@Composable
private fun SidebarAction(
    icon: String,
    label: String,
    tokens: Tokens,
    primary: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(tokens.shape(10.dp))
            .background(if (primary) tokens.surface2 else tokens.bg)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(HarnessIcons.of(icon), contentDescription = null, tint = tokens.text2, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, color = tokens.text, fontSize = 13.sp)
    }
    Spacer(Modifier.height(2.dp))
}

@Composable
private fun SidebarHistory(state: UiState, vm: AppViewModel, tokens: Tokens, close: () -> Unit) {
    if (state.data.conversations.isEmpty()) {
        Text(vm.t("side.noConversations"), color = tokens.text3, fontSize = 11.5.sp)
        return
    }
    state.data.conversations.take(24).forEach { conversation ->
        val isCode = state.codeProjects.any { it.conversationId == conversation.id }
        Row(
            Modifier
                .fillMaxWidth()
                .clip(tokens.shape(8.dp))
                .clickable { vm.openConversation(conversation.id); close() }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isCode) {
                Icon(
                    HarnessIcons.of("code"), contentDescription = vm.t("code.codeTag"),
                    tint = tokens.accent, modifier = Modifier.size(12.dp)
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                conversation.title.ifEmpty { vm.t("side.newChat") },
                color = tokens.text2,
                fontSize = 12.5.sp,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SidebarAgents(state: UiState, vm: AppViewModel, tokens: Tokens, close: () -> Unit) {
    state.data.agents.forEach { agent ->
        val active = agent.id == state.agentId && state.screen == Screen.CHAT
        Row(
            Modifier
                .fillMaxWidth()
                .clip(tokens.shape(8.dp))
                .background(if (active) tokens.surface2 else tokens.bg)
                .clickable { vm.selectAgent(agent.id); close() }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                HarnessIcons.of(agent.icon),
                contentDescription = null,
                tint = if (active) tokens.accent else tokens.text3,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(9.dp))
            Text(agent.name, color = if (active) tokens.text else tokens.text2, fontSize = 12.5.sp)
        }
    }
}
