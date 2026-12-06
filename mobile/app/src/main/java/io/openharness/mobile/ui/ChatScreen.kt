package io.openharness.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.data.ChatMessage
import io.openharness.mobile.ui.theme.LocalTokens
import io.openharness.mobile.ui.theme.ThemeStyle

/** Each theme wears its own interface, not just its own palette. */
@Composable
fun ChatScreen(state: UiState, vm: AppViewModel) {
    when (state.theme) {
        ThemeStyle.CLAUDE -> ClaudeChat(state, vm)
        ThemeStyle.GPT -> GptChat(state, vm)
        ThemeStyle.HARNESS -> HarnessChat(state, vm)
    }
}

@Composable
private fun HarnessChat(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    val listState = rememberLazyListState()
    val agent = state.data.agents.firstOrNull { it.id == state.agentId } ?: state.data.agents.firstOrNull()

    val visible = when {
        state.streaming.isNotEmpty() -> state.messages.filterIndexed { i, m ->
            !(m.role == "assistant" && m.content.isEmpty() && i == state.messages.lastIndex)
        } + ChatMessage("streaming", "assistant", state.streaming)
        state.busy -> state.messages + ChatMessage("thinking", "assistant", "")
        else -> state.messages.filter { !(it.role == "assistant" && it.content.isEmpty()) }
    }

    LaunchedEffect(visible.size, state.streaming.length) {
        if (visible.isNotEmpty()) listState.animateScrollToItem(visible.lastIndex)
    }

    Column(Modifier.fillMaxSize().background(tokens.bg)) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (visible.isEmpty()) {
                Welcome(tokens, vm)
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    itemsIndexed(visible) { _, message ->
                        MessageBubble(message, agent?.icon ?: "sparkles", agent?.name ?: "OpenHarness", vm)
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
                    .clip(RoundedCornerShape(10.dp))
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
    }
}

/** Empty thread: the brand, one question, and three concrete ways to start. */
@Composable
private fun Welcome(tokens: io.openharness.mobile.ui.theme.Tokens, vm: AppViewModel) {
    val suggestions = listOf(
        Triple("edit", "chat.suggestion1", "chat.suggestion1Desc"),
        Triple("workflow", "chat.suggestion2", "chat.suggestion2Desc"),
        Triple("code", "chat.suggestion3", "chat.suggestion3Desc")
    )
    val prompts = listOf("chat.suggestion1Prompt", "chat.suggestion2Prompt", "chat.suggestion3Prompt")

    Column(
        Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        BrandMark(tokens, 46)
        Spacer(Modifier.height(16.dp))
        Text(
            vm.t("chat.welcomeTitle"),
            color = tokens.text, fontSize = 21.sp, fontWeight = FontWeight.SemiBold,
            fontFamily = if (tokens.serifTitles) FontFamily.Serif else FontFamily.Default
        )
        Spacer(Modifier.height(7.dp))
        Text(vm.t("chat.welcomeSub"), color = tokens.text2, fontSize = 12.5.sp)
        Spacer(Modifier.height(22.dp))
        Text(
            vm.t("chat.suggestionsTitle"),
            color = tokens.text3, fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold, letterSpacing = 0.9.sp,
            modifier = Modifier.fillMaxWidth().padding(start = 2.dp, bottom = 8.dp)
        )
        suggestions.forEachIndexed { index, item ->
            val icon = item.first
            val titleKey = item.second
            val descKey = item.third
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.surface)
                    .border(1.dp, tokens.line, RoundedCornerShape(12.dp))
                    .clickable { vm.setInput(vm.t(prompts[index])) }
                    .padding(horizontal = 13.dp, vertical = 11.dp)
            ) {
                Icon(
                    HarnessIcons.of(icon), contentDescription = null,
                    tint = tokens.accent, modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(11.dp))
                Column {
                    Text(vm.t(titleKey), color = tokens.text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    Text(vm.t(descKey), color = tokens.text3, fontSize = 10.5.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    agentIcon: String,
    agentName: String,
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
                    .clip(RoundedCornerShape(8.dp))
                    .background(tokens.accentSoft)
                    .border(1.dp, tokens.accent.copy(alpha = 0.22f), RoundedCornerShape(8.dp)),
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
                        .clip(RoundedCornerShape(14.dp))
                        .background(tokens.surface)
                        .border(1.dp, tokens.line, RoundedCornerShape(14.dp))
                        .padding(horizontal = 13.dp, vertical = 9.dp)
                } else {
                    Modifier.padding(end = 4.dp)
                }
            ) {
                Column {
                    if (message.content.isNotEmpty()) {
                        Text(
                            message.content,
                            color = tokens.text,
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp
                        )
                    }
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
    val shape = RoundedCornerShape(16.dp)
    val connection = state.data.connections.firstOrNull()
    val modelLabel = when {
        state.autoModel && state.autoPicked.isNotEmpty() -> state.autoPicked
        state.lastModel.isNotEmpty() -> state.lastModel
        else -> connection?.model ?: ""
    }
    val contextLabel = when {
        connection == null -> vm.t("top.noConnectionApi")
        modelLabel.isEmpty() -> connection.name
        else -> "${connection.name} · $modelLabel"
    }

    Column(Modifier.padding(horizontal = 12.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(tokens.surface)
                .border(1.dp, tokens.lineStrong, shape)
        ) {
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
                Text(
                    contextLabel,
                    color = if (connection == null) tokens.danger else tokens.text3,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                AutoChip(state, vm)
                Spacer(Modifier.width(7.dp))
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            when {
                                state.busy -> tokens.danger
                                state.input.isBlank() -> tokens.surface2
                                else -> tokens.accent
                            }
                        )
                        .clickable(enabled = state.busy || state.input.isNotBlank()) {
                            if (state.busy) vm.stopChat() else vm.send()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (state.busy) HarnessIcons.of("stop") else HarnessIcons.of("send"),
                        contentDescription = if (state.busy) vm.t("chat.stop") else vm.t("chat.send"),
                        tint = if (state.input.isBlank() && !state.busy) tokens.text3 else Color.White,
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
            .clip(RoundedCornerShape(99.dp))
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
