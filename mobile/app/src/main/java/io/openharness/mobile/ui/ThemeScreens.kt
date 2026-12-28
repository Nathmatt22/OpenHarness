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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.data.ChatMessage
import io.openharness.mobile.data.Connection
import io.openharness.mobile.util.MessagePart
import io.openharness.mobile.util.ModelCatalog
import io.openharness.mobile.util.ModelChoice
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
fun ClaudeChat(
    state: UiState,
    vm: AppViewModel,
    onMenu: (() -> Unit)? = null,
    showNavRow: Boolean = true
) {
    val tokens = LocalTokens.current
    val listState = rememberLazyListState()
    val messages = chatMessages(state)
    val agent = state.data.agents.firstOrNull { it.id == state.agentId } ?: state.data.agents.firstOrNull()
    var openArtifact by remember { mutableStateOf<MessagePart.Artifact?>(null) }

    FollowChatTail(listState, messages.size, state.streaming.length)

    Column(Modifier.fillMaxSize().background(tokens.bg)) {
        if (showNavRow) ChatAgentBar(state, vm, onMenu)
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
fun GptChat(
    state: UiState,
    vm: AppViewModel,
    onMenu: (() -> Unit)? = null,
    showNavRow: Boolean = true
) {
    val tokens = LocalTokens.current
    val listState = rememberLazyListState()
    val messages = chatMessages(state)
    var openArtifact by remember { mutableStateOf<MessagePart.Artifact?>(null) }

    FollowChatTail(listState, messages.size, state.streaming.length)

    Column(Modifier.fillMaxSize().background(tokens.bg)) {
        if (showNavRow) ChatAgentBar(state, vm, onMenu)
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
        if (open) {
            ModelPickerSheet(state, vm, tokens, onDismiss = { open = false })
        }
    }
}

/**
 * Model picker bottom sheet: search across every provider, with provider name,
 * provider type, base URL, default/current/auto badges and API-listed models.
 * Styled only from [tokens], so it follows the OpenHarness, Claude and ChatGPT
 * themes as well as light, dark and AMOLED palettes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelPickerSheet(
    state: UiState,
    vm: AppViewModel,
    tokens: Tokens,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    val activeConnection = state.data.connections.firstOrNull { it.id == state.chosenConnectionId }
        ?: state.data.connections.firstOrNull()
    val activeId = state.chosenConnectionId.ifEmpty { activeConnection?.id.orEmpty() }
    val typeLabels = remember(state.lang) {
        mapOf(
            "claude" to "Claude",
            "openai" to "OpenAI",
            "custom" to vm.t("set.custom")
        )
    }
    fun typeLabel(type: String): String = typeLabels[type] ?: type.replaceFirstChar { it.uppercase() }
    val choices = remember(state.data.connections, state.chosenConnectionId, state.models) {
        ModelCatalog.choices(state.data.connections, state.chosenConnectionId, state.models)
    }
    val filtered = remember(choices, query, typeLabels) {
        choices.filter { choice ->
            ModelCatalog.matches(choice, query, typeLabels[choice.providerType] ?: choice.providerType)
        }
    }
    val groups = remember(filtered) { filtered.groupBy { it.connectionId } }
    val providerOrder = state.data.connections.mapNotNull { conn ->
        groups[conn.id]?.let { conn to it }
    }
    val autoWords = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val autoHay = (vm.t("chat.autoMode") + " " + vm.t("chat.auto") + " auto automatique").lowercase()
    val autoMatches = autoWords.all { autoHay.contains(it) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = tokens.surface,
        contentColor = tokens.text,
        shape = tokens.shape(22.dp),
        tonalElevation = 0.dp,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .width(42.dp)
                    .height(4.dp)
                    .clip(tokens.shape(99.dp))
                    .background(tokens.lineStrong)
            )
        }
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(
                        vm.t("chat.modelSheetTitle"),
                        color = tokens.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        vm.t("chat.modelCount", mapOf("count" to filtered.size.toString())),
                        color = tokens.text3, fontSize = 11.sp
                    )
                }
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(tokens.circleShape)
                        .background(tokens.surface2)
                        .clickable { vm.loadModels() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        HarnessIcons.of("refresh"),
                        contentDescription = vm.t("chat.modelRefresh"),
                        tint = if (state.modelsLoading) tokens.accent else tokens.text2,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(tokens.shape(12.dp))
                    .background(tokens.surface2)
                    .border(1.dp, tokens.line, tokens.shape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    HarnessIcons.of("search"), contentDescription = null,
                    tint = tokens.text3, modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                    if (query.isEmpty()) {
                        Text(
                            vm.t("chat.modelSearch"),
                            color = tokens.text3, fontSize = 13.sp, maxLines = 1
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = tokens.text, fontSize = 13.sp),
                        cursorBrush = SolidColor(tokens.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        Modifier
                            .size(28.dp)
                            .clip(tokens.circleShape)
                            .clickable { query = "" },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            HarnessIcons.of("close"),
                            contentDescription = vm.t("chat.modelSearchClear"),
                            tint = tokens.text3, modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 6.dp)
            ) {
                if (autoMatches) {
                    item(key = "auto") {
                        AutoOptionRow(state, vm, tokens) {
                            if (!state.autoModel) vm.toggleAutoModel()
                            onDismiss()
                        }
                    }
                }
                if (activeConnection != null && state.modelsLoading) {
                    item(key = "loading") {
                        Text(
                            vm.t("chat.modelsLoading"),
                            color = tokens.text3, fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                        )
                    }
                }
                val currentModel = state.manualModel.ifEmpty { activeConnection?.model.orEmpty() }
                providerOrder.forEach { (conn, models) ->
                    item(key = "provider-${conn.id}") {
                        ProviderHeader(
                            conn, typeLabel(conn.type), conn.id == activeId,
                            models.size, vm, tokens
                        )
                    }
                    items(models, key = { "${it.connectionId}:${it.model}" }) { choice ->
                        val current = !state.autoModel && choice.connectionId == activeId &&
                            choice.model == currentModel
                        val autoPicked = state.autoModel && choice.connectionId == activeId &&
                            choice.model == state.autoPicked
                        ModelChoiceRow(
                            choice = choice,
                            providerLabel = typeLabel(choice.providerType),
                            current = current,
                            autoPicked = autoPicked,
                            vm = vm,
                            tokens = tokens
                        ) {
                            vm.selectConnectionModel(choice.connectionId, choice.model)
                            onDismiss()
                        }
                    }
                }
                if (state.data.connections.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            vm.t("chat.modelsNone"),
                            color = tokens.text3, fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                        )
                    }
                } else if (!autoMatches && filtered.isEmpty() && !state.modelsLoading) {
                    item(key = "no-match") {
                        Text(
                            vm.t("chat.modelNoMatch", mapOf("query" to query.trim())),
                            color = tokens.text3, fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                        )
                    }
                }
                item(key = "configure") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .clip(tokens.shape(10.dp))
                            .background(tokens.surface2)
                            .clickable { onDismiss(); vm.openSettings("connections") }
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            HarnessIcons.of("settings"), contentDescription = null,
                            tint = tokens.text2, modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            vm.t("chat.configureModels"),
                            color = tokens.text2, fontSize = 12.5.sp, fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoOptionRow(
    state: UiState,
    vm: AppViewModel,
    tokens: Tokens,
    onPick: () -> Unit
) {
    val selected = state.autoModel
    val shape = tokens.shape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) tokens.accentSoft else tokens.surface2)
            .border(1.dp, if (selected) tokens.accent else tokens.line, shape)
            .clickable { onPick() }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SelectionDot(selected, tokens)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                vm.t("chat.autoMode"),
                color = if (selected) tokens.accent else tokens.text,
                fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold
            )
            Text(
                vm.t("chat.modelAutoSub"),
                color = tokens.text3, fontSize = 11.sp, lineHeight = 15.sp
            )
            if (selected && state.autoPicked.isNotEmpty()) {
                Text(
                    vm.t("chat.modelAutoTag") + " · " + state.autoPicked,
                    color = tokens.text2, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SelectionDot(selected: Boolean, tokens: Tokens) {
    Box(
        Modifier
            .size(22.dp)
            .clip(tokens.circleShape)
            .background(if (selected) tokens.accent else Color.Transparent)
            .border(1.dp, if (selected) tokens.accent else tokens.lineStrong, tokens.circleShape),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Icon(
                HarnessIcons.of("check"), contentDescription = null,
                tint = tokens.accentInk, modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun ProviderHeader(
    connection: Connection,
    providerLabel: String,
    active: Boolean,
    modelCount: Int,
    vm: AppViewModel,
    tokens: Tokens
) {
    Column(
        Modifier.fillMaxWidth().padding(start = 3.dp, end = 3.dp, top = 8.dp, bottom = 1.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                HarnessIcons.of("globe"), contentDescription = null,
                tint = if (active) tokens.accent else tokens.text3,
                modifier = Modifier.size(13.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                connection.name,
                color = tokens.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                providerLabel,
                color = tokens.text2, fontSize = 10.5.sp,
                modifier = Modifier
                    .clip(tokens.shape(6.dp))
                    .background(tokens.surface2)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
            if (active) {
                Spacer(Modifier.width(6.dp))
                Text(
                    vm.t("chat.modelActiveProvider"),
                    color = tokens.accent, fontSize = 10.sp, fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                vm.t("chat.modelCount", mapOf("count" to modelCount.toString())),
                color = tokens.text3, fontSize = 10.sp
            )
        }
        if (connection.baseUrl.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                connection.baseUrl,
                color = tokens.text3, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ModelChoiceRow(
    choice: ModelChoice,
    providerLabel: String,
    current: Boolean,
    autoPicked: Boolean,
    vm: AppViewModel,
    tokens: Tokens,
    onPick: () -> Unit
) {
    val shape = tokens.shape(11.dp)
    val details = buildString {
        append(choice.connectionName).append(" · ").append(providerLabel)
        if (choice.baseUrl.isNotEmpty()) append(" · ").append(choice.baseUrl)
        if (!choice.configured) append(" · ").append(vm.t("chat.modelLive"))
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (current) tokens.accentSoft else tokens.surface2)
            .border(1.dp, if (current) tokens.accent else tokens.line, shape)
            .clickable { onPick() }
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SelectionDot(current, tokens)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    choice.model,
                    color = if (current) tokens.accent else tokens.text,
                    fontSize = 13.sp,
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (choice.isDefault) ModelBadge(vm.t("chat.modelDefault"), tokens)
                if (current) ModelBadge(vm.t("chat.modelCurrent"), tokens, accent = true)
                if (autoPicked) ModelBadge(vm.t("chat.modelAutoTag"), tokens, accent = true)
            }
            Spacer(Modifier.height(2.dp))
            Text(
                details,
                color = tokens.text3, fontSize = 10.5.sp, lineHeight = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ModelBadge(label: String, tokens: Tokens, accent: Boolean = false) {
    Spacer(Modifier.width(5.dp))
    Text(
        label,
        color = if (accent) tokens.accent else tokens.text2,
        fontSize = 9.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(tokens.shape(5.dp))
            .background(if (accent) tokens.accentSoft else tokens.surface3)
            .padding(horizontal = 5.dp, vertical = 2.dp)
    )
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
        SidebarAction("settings", vm.t("side.settings"), tokens) { vm.openSettings("appearance"); close() }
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
        SidebarAction("settings", vm.t("side.settings"), tokens) { vm.openSettings("appearance"); close() }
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
