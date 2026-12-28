package io.openharness.mobile

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.openharness.mobile.ui.AppViewModel
import io.openharness.mobile.ui.BrandBlock
import io.openharness.mobile.ui.ChatScreen
import io.openharness.mobile.ui.CodeScreen
import io.openharness.mobile.ui.ClaudeSidebar
import io.openharness.mobile.ui.ClaudeTopbar
import io.openharness.mobile.ui.Eyebrow
import io.openharness.mobile.ui.GptSidebar
import io.openharness.mobile.ui.GptTopbar
import io.openharness.mobile.ui.HarnessButton
import io.openharness.mobile.ui.HarnessIcons
import io.openharness.mobile.ui.RemoteScreen
import io.openharness.mobile.ui.Screen
import io.openharness.mobile.ui.SettingsScreen
import io.openharness.mobile.ui.StudyScreen
import io.openharness.mobile.ui.TeamScreen
import io.openharness.mobile.ui.theme.HarnessTheme
import io.openharness.mobile.ui.theme.LocalTokens
import io.openharness.mobile.ui.theme.ThemeStyle
import io.openharness.mobile.ui.theme.Tokens
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { HarnessApp() }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun HarnessApp(vm: AppViewModel = viewModel()) {
    val state by vm.state.collectAsState()
    HarnessTheme(light = state.light, style = state.theme, amoled = state.amoled, materialColor = state.materialColor) {
        val tokens = LocalTokens.current
        // Material 3 system bars follow the active palette, dark or light.
        val view = LocalView.current
        SideEffect {
            val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
            window.statusBarColor = tokens.bg.toArgb()
            window.navigationBarColor = tokens.bg.toArgb()
            val lightBars = state.light && state.theme != ThemeStyle.CLI
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = lightBars
                isAppearanceLightNavigationBars = lightBars
            }
        }
        val drawer = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val appContext = LocalContext.current
        var pendingFolders by remember { mutableStateOf(listOf<String>()) }
        var pendingTeamId by remember { mutableStateOf<String?>(null) }
        var pendingCodeFolder by remember { mutableStateOf(false) }

        val folderPicker = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocumentTree()
        ) { uri: Uri? ->
            if (uri != null) {
                runCatching {
                    appContext.contentResolver.takePersistableUriPermission(
                        uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val target = pendingTeamId
                when {
                    pendingCodeFolder -> {
                        pendingCodeFolder = false
                        vm.setCodeWizardFolder(uri.toString())
                    }
                    target != null -> vm.addFolderToTeam(target, uri.toString())
                    else -> pendingFolders = (pendingFolders + uri.toString()).distinct()
                }
            } else {
                pendingCodeFolder = false
            }
        }

        val close: () -> Unit = { scope.launch { drawer.close() }; Unit }

        LaunchedEffect(state.drawerOpen) {
            if (state.drawerOpen) drawer.open() else drawer.close()
        }
        LaunchedEffect(drawer.currentValue) {
            vm.setDrawerOpen(drawer.currentValue == DrawerValue.Open)
        }

        ModalNavigationDrawer(
            drawerState = drawer,
            gesturesEnabled = true,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = tokens.surface,
                    drawerContentColor = tokens.text,
                    modifier = Modifier.width(304.dp)
                ) {
                    when (state.theme) {
                        ThemeStyle.CLAUDE -> ClaudeSidebar(state, vm, close)
                        ThemeStyle.GPT -> GptSidebar(state, vm, close)
                        ThemeStyle.HARNESS, ThemeStyle.MATERIAL, ThemeStyle.CLI -> Sidebar(state, vm, close)
                    }
                }
            }
        ) {
            Column(Modifier.fillMaxSize().background(tokens.bg)) {
                when (state.theme) {
                    ThemeStyle.CLAUDE -> ClaudeTopbar(
                        state, vm,
                        onMenu = { scope.launch { drawer.open() } },
                        onNewChat = { vm.newChat() }
                    )
                    ThemeStyle.GPT -> GptTopbar(
                        state, vm,
                        onMenu = { scope.launch { drawer.open() } },
                        onNewChat = { vm.newChat() }
                    )
                    ThemeStyle.HARNESS, ThemeStyle.MATERIAL, ThemeStyle.CLI -> Topbar(state, vm, onMenu = { scope.launch { drawer.open() } })
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when (state.screen) {
                        Screen.CHAT -> ChatScreen(state, vm)
                        Screen.CODE -> CodeScreen(state, vm, onPickFolder = {
                            pendingCodeFolder = true
                            folderPicker.launch(null)
                        })
                        Screen.STUDY -> StudyScreen(state, vm)
                        Screen.TEAM -> TeamScreen(state, vm)
                        Screen.REMOTE -> RemoteScreen(state, vm)
                        Screen.SETTINGS -> SettingsScreen(
                            state = state,
                            vm = vm,
                            newTeamFolders = pendingFolders,
                            onNewTeamFolders = { pendingFolders = it },
                            onPickFolder = { teamId ->
                                pendingTeamId = teamId
                                folderPicker.launch(null)
                            }
                        )
                    }
                }
            }
        }
    }
}

/** Compact header: menu, page title with its context, then the screen actions. */
@Composable
private fun Topbar(state: io.openharness.mobile.ui.UiState, vm: AppViewModel, onMenu: () -> Unit) {
    val tokens = LocalTokens.current
    val agent = state.data.agents.firstOrNull { it.id == state.agentId }
    val connection = state.data.connections.firstOrNull()
    val title = when (state.screen) {
        Screen.SETTINGS -> vm.t("top.settings")
        Screen.STUDY -> vm.t("study.pageTitle")
        Screen.CODE -> vm.t("code.pageTitle")
        Screen.TEAM -> vm.t("top.team")
        Screen.REMOTE -> vm.t("top.remote")
        else -> if (state.teamMode) vm.t("tchat.title") else agent?.name ?: "OpenHarness"
    }
    val subtitle = when (state.screen) {
        Screen.SETTINGS -> vm.t("set.lede")
        Screen.STUDY -> vm.t("study.topSub")
        Screen.CODE -> state.codeProjects.firstOrNull { it.id == state.activeCodeProjectId }?.name ?: vm.t("code.pageSub")
        Screen.TEAM -> vm.t("team.eyebrow")
        Screen.REMOTE -> vm.t("top.remote")
        else -> connection?.let { "${it.name} · ${it.model}" } ?: vm.t("top.noConnectionApi")
    }
    val subtitleColor = when {
        state.screen == Screen.CHAT && connection == null -> tokens.danger
        else -> tokens.text3
    }

    Column(Modifier.fillMaxWidth().background(tokens.bg)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(if (tokens.material) tokens.circleShape else tokens.shape(10.dp))
                    .clickable { onMenu() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    HarnessIcons.of("layers"), contentDescription = vm.t("side.menu"),
                    tint = tokens.text2, modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title, color = tokens.text, fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1
                )
                Text(
                    subtitle, color = subtitleColor, fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace, maxLines = 1
                )
            }
            if (state.screen == Screen.CHAT) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(if (tokens.material) tokens.circleShape else tokens.shape(10.dp))
                        .clickable { vm.newChat() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        HarnessIcons.of("plus"), contentDescription = vm.t("chat.newChat"),
                        tint = tokens.text2, modifier = Modifier.size(19.dp)
                    )
                }
            }
            Box(
                Modifier
                    .size(40.dp)
                    .clip(if (tokens.material) tokens.circleShape else tokens.shape(10.dp))
                    .clickable { vm.go(Screen.SETTINGS) },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    HarnessIcons.of("settings"), contentDescription = vm.t("side.settings"),
                    tint = tokens.text2, modifier = Modifier.size(19.dp)
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.line))
    }
}

/** Drawer: one primary action, the spaces, the agents, the recents, then settings. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Sidebar(state: io.openharness.mobile.ui.UiState, vm: AppViewModel, close: () -> Unit) {
    val tokens = LocalTokens.current
    // Long press opens the actions for one conversation (export, delete).
    var actionsFor by remember { mutableStateOf<io.openharness.mobile.data.Conversation?>(null) }
    val connection = state.data.connections.firstOrNull()
    val soloActive = state.screen == Screen.CHAT && !state.teamMode

    Column(
        Modifier
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 16.dp)
    ) {
        BrandBlock(tokens)
        Spacer(Modifier.height(16.dp))

        HarnessButton(
            vm.t("side.newChat"), tokens, primary = true,
            icon = HarnessIcons.of("plus"),
            onClick = { vm.newChat(); close() },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        HarnessButton(
            vm.t("code.newProject"), tokens,
            icon = HarnessIcons.of("code"),
            onClick = { vm.openCodeWizard(); close() },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(18.dp))

        SideNavItem(vm.t("side.chat"), "chat", soloActive, tokens) {
            vm.go(Screen.CHAT); close()
        }
        SideNavItem(vm.t("side.code"), "code", state.screen == Screen.CODE, tokens) {
            vm.go(Screen.CODE); close()
        }
        SideNavItem(vm.t("side.study"), "study", state.screen == Screen.STUDY, tokens) {
            vm.go(Screen.STUDY); close()
        }
        SideNavItem(vm.t("side.team"), "workflow", state.screen == Screen.TEAM, tokens) {
            vm.go(Screen.TEAM); close()
        }
        SideNavItem(vm.t("side.remote"), "globe", state.screen == Screen.REMOTE, tokens) {
            vm.go(Screen.REMOTE); close()
        }
        SideNavItem(vm.t("side.connectionsNav"), "settings", state.screen == Screen.SETTINGS, tokens) {
            vm.go(Screen.SETTINGS); close()
        }

        Spacer(Modifier.height(18.dp))
        Eyebrow(vm.t("side.agents"), tokens)
        Spacer(Modifier.height(6.dp))
        state.data.agents.forEach { agent ->
            val active = agent.id == state.agentId && !state.teamMode && state.screen == Screen.CHAT
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 1.dp)
                    .clip(tokens.shape(if (tokens.material) 16.dp else 9.dp))
                    .background(if (active) tokens.surface2 else Color.Transparent)
                    .clickable { vm.selectAgent(agent.id); close() }
                    .padding(horizontal = 10.dp, vertical = 9.dp)
            ) {
                Icon(
                    HarnessIcons.of(agent.icon), contentDescription = null,
                    tint = if (active) tokens.accent else tokens.text3,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    agent.name,
                    color = if (active) tokens.text else tokens.text2,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 1
                )
                if (agent.custom == 1) {
                    Text(
                        vm.t("common.bespoke"), color = tokens.text3,
                        fontSize = 8.5.sp, letterSpacing = 0.5.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(vm.t("side.recent"), tokens, Modifier.weight(1f))
            if (state.data.conversations.isNotEmpty()) {
                Text(
                    state.data.conversations.size.toString(),
                    color = tokens.text3, fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        if (state.data.conversations.isEmpty()) {
            Text(vm.t("side.noConversations"), color = tokens.text3, fontSize = 11.5.sp)
        }
        val codeConvIds = state.codeProjects.map { it.conversationId }.toSet()
        state.data.conversations.take(30).forEach { conversation ->
            val active = conversation.id == state.conversationId
            val isCode = conversation.id in codeConvIds
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 1.dp)
                    .clip(tokens.shape(if (tokens.material) 20.dp else 8.dp))
                    .background(if (active) tokens.surface2 else Color.Transparent)
                    .combinedClickable(
                        onClick = { vm.openConversation(conversation.id) },
                        onLongClick = { actionsFor = conversation }
                    )
                    .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
            ) {
                Icon(
                    HarnessIcons.of(if (isCode) "code" else "chat"), contentDescription = if (isCode) vm.t("code.codeTag") else null,
                    tint = if (isCode) tokens.accent else tokens.text3, modifier = Modifier.size(12.dp)
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    conversation.title.ifEmpty { vm.t("side.newChat") },
                    color = if (active) tokens.text else tokens.text2, fontSize = 12.sp,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                if (isCode) {
                    Text(
                        vm.t("code.codeTag"), color = tokens.accent, fontSize = 9.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Box(
                    Modifier
                        .size(24.dp)
                        .clip(tokens.shape(6.dp))
                        .clickable { vm.deleteConversation(conversation.id) },
                    contentAlignment = Alignment.Center
                ) {
                    Text("×", color = tokens.text3, fontSize = 14.sp)
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.line))
        Spacer(Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(tokens.circleShape)
                    .background(if (connection != null) tokens.ok else tokens.danger)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                connection?.let { "${it.name} ${vm.t("side.connected")}" } ?: vm.t("side.notConnected"),
                color = tokens.text2, fontSize = 12.5.sp,
                maxLines = 1
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .clip(tokens.shape(if (tokens.material) 20.dp else 8.dp))
                .clickable { vm.toggleTheme() }
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Text(
                vm.t("side.changeTheme"),
                color = tokens.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium
            )
        }
        Spacer(Modifier.height(14.dp))

        actionsFor?.let { conversation ->
            AlertDialog(
                onDismissRequest = { actionsFor = null },
                title = { Text(conversation.title.ifEmpty { vm.t("side.newChat") }) },
                text = { Text(vm.t("side.exportHint")) },
                confirmButton = {
                    TextButton(onClick = {
                        vm.exportConversation(conversation.id)
                        actionsFor = null
                    }) { Text(vm.t("side.export")) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        vm.deleteConversation(conversation.id)
                        actionsFor = null
                    }) { Text(vm.t("side.delete")) }
                }
            )
        }
    }
}

/** One space row: icon, label and the mint highlight when it is the open space. */
@Composable
private fun SideNavItem(
    label: String,
    icon: String,
    active: Boolean,
    tokens: Tokens,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp)
            .clip(tokens.shape(if (tokens.material) 20.dp else 8.dp))
            .background(if (active) tokens.accentSoft else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            HarnessIcons.of(icon), contentDescription = null,
            tint = if (active) tokens.accent else tokens.text3,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            color = if (active) tokens.accent else tokens.text2,
            fontSize = 15.sp, fontWeight = FontWeight.Medium
        )
    }
}
