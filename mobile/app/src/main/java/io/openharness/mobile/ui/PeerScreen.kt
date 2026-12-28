package io.openharness.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.net.RemoteMessage
import io.openharness.mobile.ui.theme.LocalTokens
import io.openharness.mobile.ui.theme.Tokens
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

/**
 * The remote conversation, driven from inside this app: no browser, no second
 * window. It talks to the other phone's [io.openharness.mobile.net.RemoteServer]
 * through [AppViewModel.peerSend] and friends, and follows its state live.
 */
@Composable
fun PeerClient(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    val peer = state.peer
    val listState = rememberLazyListState()
    val messages: List<RemoteMessage> = peer.messages

    LaunchedEffect(messages.size, peer.streaming.length) {
        val last = if (peer.streaming.isNotEmpty()) messages.size else messages.lastIndex
        if (last >= 0) listState.animateScrollToItem(last)
    }

    Column(Modifier.fillMaxSize().background(tokens.bg)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PeerIcon("chevron", tokens.text2) { vm.disconnectPeer() }
            Column(Modifier.weight(1f)) {
                Text(
                    peer.agent.ifEmpty { "OpenHarness" },
                    color = tokens.text,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    listOf(peer.address, peer.model).filter { it.isNotEmpty() }.joinToString(" · "),
                    color = tokens.text3,
                    fontSize = 10.5.sp,
                    maxLines = 1
                )
            }
            PeerIcon("plus", tokens.text2) { vm.peerNewChat() }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.line))

        if (peer.conversations.isNotEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(peer.conversations, key = { it.id }) { conversation ->
                    val active = conversation.id == peer.conversationId
                    Box(
                        Modifier
                            .clip(tokens.shape(99.dp))
                            .background(if (active) tokens.accentSoft else tokens.surface2)
                            .clickable { if (!active) vm.peerOpen(conversation.id) }
                            .padding(horizontal = 11.dp, vertical = 6.dp)
                    ) {
                        Text(
                            conversation.title,
                            color = if (active) tokens.accent else tokens.text2,
                            fontSize = 11.5.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (messages.isEmpty() && peer.streaming.isEmpty()) {
                Text(
                    vm.t("remote.peerEmpty"),
                    color = tokens.text3,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp)
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 14.dp, end = 14.dp, top = 12.dp, bottom = 16.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(messages) { _, message -> PeerMessage(message, tokens) }
                    if (peer.streaming.isNotEmpty()) {
                        item { PeerMessage(RemoteMessage("assistant", peer.streaming), tokens) }
                    }
                }
            }
        }

        val error = peer.error.ifEmpty { peer.peerError }
        if (error.isNotEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 3.dp)
                    .clip(tokens.shape(10.dp))
                    .background(tokens.danger.copy(alpha = 0.12f))
                    .padding(10.dp)
            ) {
                Text(error, color = tokens.danger, fontSize = 11.5.sp)
            }
        }

        if (peer.busy) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ThinkingDots(tokens, size = 5.dp)
                Spacer(Modifier.width(8.dp))
                Text(vm.t("remote.peerWorking"), color = tokens.text3, fontSize = 11.sp)
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 10.dp)
                .clip(tokens.shape(22.dp))
                .background(tokens.surface2)
                .padding(start = 15.dp, end = 5.dp, top = 10.dp, bottom = 5.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            BasicTextField(
                value = peer.input,
                onValueChange = vm::setPeerInput,
                textStyle = TextStyle(color = tokens.text, fontSize = 14.5.sp, lineHeight = 20.sp),
                cursorBrush = SolidColor(tokens.accent),
                maxLines = 5,
                modifier = Modifier.weight(1f).padding(vertical = 4.dp)
            ) { inner ->
                if (peer.input.isEmpty()) {
                    Text(vm.t("chat.placeholder"), color = tokens.text3, fontSize = 14.5.sp)
                }
                inner()
            }
            Spacer(Modifier.width(6.dp))
            val canSend = peer.busy || peer.input.isNotBlank()
            Box(
                Modifier
                    .size(34.dp)
                    .clip(tokens.circleShape)
                    .background(
                        when {
                            peer.busy -> tokens.danger
                            canSend -> tokens.accent
                            else -> tokens.surface3
                        }
                    )
                    .clickable(enabled = canSend) { if (peer.busy) vm.peerStop() else vm.peerSend() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    HarnessIcons.of(if (peer.busy) "stop" else "send"),
                    contentDescription = null,
                    tint = if (canSend) Color.White else tokens.text3,
                    modifier = Modifier.size(17.dp)
                )
            }
        }
    }
}

@Composable
private fun PeerMessage(message: RemoteMessage, tokens: Tokens) {
    if (message.role == "user") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                Modifier
                    .fillMaxWidth(0.85f)
                    .clip(tokens.shape(16.dp))
                    .background(tokens.surface2)
                    .padding(horizontal = 13.dp, vertical = 10.dp)
            ) {
                Text(message.content, color = tokens.text, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
        return
    }
    Box(
        Modifier
            .fillMaxWidth(0.94f)
            .clip(tokens.shape(14.dp))
            .background(tokens.surface)
            .border(1.dp, tokens.line, tokens.shape(14.dp))
            .padding(horizontal = 13.dp, vertical = 10.dp)
    ) {
        Text(
            if (message.content.isEmpty()) "…" else message.content,
            color = tokens.text,
            fontSize = 14.sp,
            lineHeight = 20.sp
        )
    }
}

@Composable
private fun PeerIcon(name: String, tint: Color, onClick: () -> Unit) {
    val tokens = io.openharness.mobile.ui.theme.LocalTokens.current
    Box(
        Modifier.size(36.dp).clip(tokens.shape(10.dp)).clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(HarnessIcons.of(name), contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
    }
}
