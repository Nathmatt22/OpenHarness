package io.openharness.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.ui.theme.LocalTokens
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

@Composable
fun RemoteScreen(state: UiState, vm: AppViewModel) {
    if (state.peer.connected) {
        PeerClient(state, vm)
        return
    }
    val tokens = LocalTokens.current
    val scroll = rememberScrollState()
    val remote = state.remote

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column {
            PageTitle(vm.t("remote.title"), tokens)
            Spacer(Modifier.height(3.dp))
            Caption(vm.t("remote.lede"), tokens)
        }

        HarnessCard(tokens) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    SectionHeader(vm.t("remote.server"), tokens)
                    Caption(
                        if (remote.running) vm.t("remote.onPort", mapOf("port" to remote.port.toString()))
                        else vm.t("remote.off"),
                        tokens
                    )
                }
                Spacer(Modifier.width(8.dp))
                Pill(
                    if (remote.running) vm.t("remote.active") else vm.t("remote.inactive"),
                    tokens,
                    ok = remote.running
                )
            }
            Spacer(Modifier.height(12.dp))
            HarnessButton(
                if (remote.running) vm.t("remote.stop") else vm.t("remote.start"),
                tokens,
                primary = !remote.running,
                icon = HarnessIcons.of(if (remote.running) "stop" else "globe"),
                onClick = { if (remote.running) vm.stopRemote() else vm.startRemote() }
            )
            if (remote.error.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Boxed(
                    if (remote.error.startsWith("✓")) tokens.ok else tokens.danger,
                    remote.error,
                    tokens
                )
            }
        }

        JoinCard(state, vm, tokens)

        if (remote.running) {
            HarnessCard(tokens) {
                SectionHeader(vm.t("remote.pair"), tokens)
                Caption(vm.t("remote.pairSub"), tokens)
                Spacer(Modifier.height(12.dp))
                Text(
                    remote.code.chunked(3).joinToString(" "),
                    color = tokens.accent,
                    fontSize = 32.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 3.sp
                )
                Spacer(Modifier.height(12.dp))
                if (remote.urls.isEmpty()) {
                    Caption(vm.t("remote.noNetwork"), tokens)
                } else {
                    remote.urls.forEach { url ->
                        Text(
                            url,
                            color = tokens.text,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(vm.t("remote.clients", mapOf("count" to remote.clients.toString())), tokens)
                    Pill(vm.t("remote.turns", mapOf("count" to remote.turns.toString())), tokens)
                }
                if (remote.lastActivity.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Caption(remote.lastActivity, tokens)
                }
                Spacer(Modifier.height(12.dp))
                HarnessButton(vm.t("remote.newCode"), tokens, onClick = { vm.restartRemote() })
            }

            HarnessCard(tokens) {
                SectionHeader(vm.t("remote.mirror"), tokens)
                Caption(vm.t("remote.mirrorSub"), tokens)
                Spacer(Modifier.height(10.dp))
                val visible = state.messages.filter { it.content.isNotEmpty() }.takeLast(6)
                if (visible.isEmpty() && state.streaming.isEmpty()) {
                    Caption(vm.t("remote.idle"), tokens)
                }
                visible.forEach { message ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                        Text(
                            if (message.role == "user") vm.t("chat.you") else vm.t("remote.agent"),
                            color = tokens.text3,
                            fontSize = 10.sp
                        )
                        Text(
                            message.content,
                            color = tokens.text2,
                            fontSize = 12.5.sp,
                            maxLines = 4,
                            lineHeight = 18.sp
                        )
                    }
                }
                if (state.streaming.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        state.streaming,
                        color = tokens.accent,
                        fontSize = 12.5.sp,
                        maxLines = 8,
                        lineHeight = 18.sp
                    )
                }
            }
        }

        HarnessCard(tokens) {
            SectionHeader(vm.t("remote.security"), tokens)
            Spacer(Modifier.height(6.dp))
            Caption(vm.t("remote.securitySub"), tokens)
            Spacer(Modifier.height(10.dp))
            Caption(vm.t("remote.foreground"), tokens)
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun JoinCard(state: UiState, vm: AppViewModel, tokens: io.openharness.mobile.ui.theme.Tokens) {
    val peer = state.peer
    HarnessCard(tokens) {
        SectionHeader(vm.t("remote.peerTitle"), tokens)
        Spacer(Modifier.height(3.dp))
        Caption(vm.t("remote.peerSub"), tokens)
        Spacer(Modifier.height(12.dp))
        PeerField(
            value = peer.address,
            placeholder = vm.t("remote.peerAddress"),
            tokens = tokens,
            onValueChange = vm::setPeerAddress
        )
        Spacer(Modifier.height(8.dp))
        PeerField(
            value = peer.code,
            placeholder = vm.t("remote.peerCode"),
            tokens = tokens,
            numeric = true,
            onValueChange = vm::setPeerCode
        )
        Spacer(Modifier.height(12.dp))
        HarnessButton(
            if (peer.connecting) vm.t("remote.peerConnecting") else vm.t("remote.peerConnect"),
            tokens,
            primary = true,
            enabled = !peer.connecting,
            icon = HarnessIcons.of("globe"),
            onClick = { vm.connectPeer() }
        )
        if (peer.error.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Boxed(tokens.danger, peer.error, tokens)
        }
    }
}

@Composable
private fun PeerField(
    value: String,
    placeholder: String,
    tokens: io.openharness.mobile.ui.theme.Tokens,
    numeric: Boolean = false,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = androidx.compose.ui.text.TextStyle(
            color = tokens.text,
            fontSize = 13.5.sp,
            letterSpacing = if (numeric) 3.sp else 0.sp
        ),
        placeholder = { Text(placeholder, color = tokens.text3, fontSize = 13.sp) },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = if (numeric) {
                androidx.compose.ui.text.input.KeyboardType.NumberPassword
            } else {
                androidx.compose.ui.text.input.KeyboardType.Uri
            }
        ),
        shape = tokens.shape(10.dp),
        modifier = Modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = tokens.surface2,
            unfocusedContainerColor = tokens.surface2,
            focusedBorderColor = tokens.accent,
            unfocusedBorderColor = tokens.line,
            focusedTextColor = tokens.text,
            unfocusedTextColor = tokens.text,
            cursorColor = tokens.accent
        )
    )
}

@Composable
private fun Boxed(color: androidx.compose.ui.graphics.Color, text: String, tokens: io.openharness.mobile.ui.theme.Tokens) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(tokens.shape(10.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(12.dp)
    ) {
        Text(text, color = color, fontSize = 12.sp)
    }
}
