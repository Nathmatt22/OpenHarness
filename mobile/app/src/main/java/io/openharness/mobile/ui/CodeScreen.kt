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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.data.CodeProject
import io.openharness.mobile.ui.theme.LocalTokens
import io.openharness.mobile.ui.theme.Tokens
import io.openharness.mobile.ui.theme.fontFamilyFor
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.util.Workspace

/**
 * Code mode on Android.
 *
 * The home screen offers a prominent “Nouveau projet” button and the list of
 * code projects; the wizard creates one in three steps (folder, name,
 * confirmation). Inside a project, the same chat is shown with two collapsible
 * panels: “Fichiers” (read-only folder listing) and “Terminal” (explains the
 * mobile limit: no command execution). All shapes go through tokens.shape so
 * the CLI identity keeps square corners, and only theme tokens are used.
 */
@Composable
fun CodeScreen(state: UiState, vm: AppViewModel, onPickFolder: () -> Unit) {
    val project = state.codeProjects.firstOrNull { it.id == state.activeCodeProjectId }
    when {
        state.codeWizardOpen -> CodeWizard(state, vm, onPickFolder)
        project != null -> CodeWorkspace(state, vm, project)
        else -> CodeHome(state, vm)
    }
}

// ── home ──────────────────────────────────────────────────────────────────
@Composable
private fun CodeHome(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    Column(
        Modifier
            .fillMaxSize()
            .background(tokens.bg)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        HarnessCard(tokens) {
            Text(
                vm.t("code.heroTitle"), color = tokens.text, fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold, fontFamily = fontFamilyFor(tokens)
            )
            Spacer(Modifier.height(6.dp))
            Text(vm.t("code.heroSub"), color = tokens.text2, fontSize = 13.sp, lineHeight = 19.sp)
            Spacer(Modifier.height(14.dp))
            HarnessButton(
                vm.t("code.newProject"), tokens, primary = true,
                icon = HarnessIcons.of("plus"),
                onClick = { vm.openCodeWizard() },
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(vm.t("code.projects"), tokens, Modifier.weight(1f))
            if (state.codeProjects.isNotEmpty()) {
                Text(
                    state.codeProjects.size.toString(),
                    color = tokens.text3, fontSize = 10.sp
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        if (state.codeProjects.isEmpty()) {
            Text(vm.t("code.noProjects"), color = tokens.text3, fontSize = 12.5.sp)
        } else {
            state.codeProjects.forEach { project ->
                CodeProjectRow(project, tokens, vm)
            }
        }

        Spacer(Modifier.height(18.dp))
        HarnessCard(tokens) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    HarnessIcons.of("shield"), contentDescription = null,
                    tint = tokens.accent, modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    vm.t("code.limitsTitle"), color = tokens.text, fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(vm.t("code.limitsBody"), color = tokens.text2, fontSize = 12.5.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun CodeProjectRow(project: CodeProject, tokens: Tokens, vm: AppViewModel) {
    val shape = tokens.shape(if (tokens.material) 16.dp else 12.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(shape)
            .background(tokens.surface)
            .border(1.dp, tokens.line, shape)
            .clickable { vm.openCodeProject(project.id) }
            .padding(12.dp)
    ) {
        Box(
            Modifier
                .size(30.dp)
                .clip(tokens.shape(if (tokens.material) 10.dp else 9.dp))
                .background(tokens.accentSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                HarnessIcons.of("code"), contentDescription = null,
                tint = tokens.accent, modifier = Modifier.size(15.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                project.name, color = tokens.text, fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium, maxLines = 1
            )
            Text(
                if (project.folderUri.isNotEmpty()) Workspace.display(project.folderUri) else vm.t("code.noFolder"),
                color = tokens.text3, fontSize = 11.sp, maxLines = 1
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(vm.t("code.open"), color = tokens.accent, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .size(26.dp)
                .clip(tokens.shape(if (tokens.material) 13.dp else 8.dp))
                .clickable { vm.deleteCodeProject(project.id) },
            contentAlignment = Alignment.Center
        ) {
            Text("×", color = tokens.text3, fontSize = 15.sp)
        }
    }
}

// ── creation wizard ───────────────────────────────────────────────────────
@Composable
private fun CodeWizard(state: UiState, vm: AppViewModel, onPickFolder: () -> Unit) {
    val tokens = LocalTokens.current
    val folder = state.codeWizardFolder
    val step = state.codeWizardStep
    val title = when (step) {
        0 -> vm.t("code.step1Title")
        1 -> vm.t("code.step2Title")
        else -> vm.t("code.step3Title")
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(tokens.bg)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Eyebrow(vm.t("code.stepOf", mapOf("step" to (step + 1).toString())), tokens)
        Spacer(Modifier.height(6.dp))
        Text(
            title, color = tokens.text, fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold, fontFamily = fontFamilyFor(tokens)
        )
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(3) { index ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(tokens.shape(2.dp))
                        .background(if (index <= step) tokens.accent else tokens.surface3)
                )
            }
        }
        Spacer(Modifier.height(14.dp))

        HarnessCard(tokens) {
            when (step) {
                0 -> StepFolder(vm, tokens, folder, onPickFolder)
                1 -> StepName(state, vm, tokens)
                else -> StepConfirm(state, vm, tokens, folder)
            }
        }

        if (state.codeError.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(state.codeError, color = tokens.danger, fontSize = 12.sp)
        }

        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (step) {
                0 -> {
                    HarnessButton(
                        vm.t("code.cancel"), tokens,
                        onClick = { vm.cancelCodeWizard() }
                    )
                    HarnessButton(
                        vm.t("code.next"), tokens, primary = true,
                        onClick = { vm.setCodeWizardStep(1) },
                        modifier = Modifier.weight(1f)
                    )
                }
                1 -> {
                    HarnessButton(
                        vm.t("code.back"), tokens,
                        onClick = { vm.setCodeWizardStep(0) }
                    )
                    HarnessButton(
                        vm.t("code.next"), tokens, primary = true,
                        onClick = { vm.setCodeWizardStep(2) },
                        modifier = Modifier.weight(1f)
                    )
                }
                else -> {
                    HarnessButton(
                        vm.t("code.back"), tokens,
                        onClick = { vm.setCodeWizardStep(1) }
                    )
                    HarnessButton(
                        vm.t("code.create"), tokens, primary = true,
                        onClick = { vm.createCodeProject() },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun StepFolder(vm: AppViewModel, tokens: Tokens, folder: String, onPickFolder: () -> Unit) {
    Text(vm.t("code.step1Body"), color = tokens.text2, fontSize = 13.sp, lineHeight = 19.sp)
    Spacer(Modifier.height(12.dp))
    if (folder.isNotEmpty()) {
        Text(
            vm.t("code.chosenFolder", mapOf("name" to Workspace.display(folder))),
            color = tokens.text, fontSize = 13.sp, fontWeight = FontWeight.Medium
        )
    } else {
        Text(vm.t("code.noFolderChosen"), color = tokens.text3, fontSize = 12.5.sp)
    }
    Spacer(Modifier.height(12.dp))
    HarnessButton(
        vm.t(if (folder.isEmpty()) "code.pickFolder" else "code.changeFolder"), tokens,
        icon = HarnessIcons.of("layers"),
        onClick = onPickFolder,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))
    HarnessButton(
        vm.t("code.skipFolder"), tokens,
        icon = HarnessIcons.of("code"),
        onClick = { vm.setCodeWizardStep(1) },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun StepName(state: UiState, vm: AppViewModel, tokens: Tokens) {
    Text(vm.t("code.step2Body"), color = tokens.text2, fontSize = 13.sp, lineHeight = 19.sp)
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = state.codeWizardName,
        onValueChange = vm::setCodeWizardName,
        label = { Text(vm.t("code.nameLabel"), color = tokens.text3, fontSize = 12.sp) },
        placeholder = { Text(vm.t("code.namePlaceholder"), color = tokens.text3, fontSize = 13.5.sp) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedBorderColor = tokens.accent,
            unfocusedBorderColor = tokens.lineStrong,
            focusedTextColor = tokens.text,
            unfocusedTextColor = tokens.text,
            cursorColor = tokens.accent
        )
    )
}

@Composable
private fun StepConfirm(state: UiState, vm: AppViewModel, tokens: Tokens, folder: String) {
    Text(vm.t("code.step3Body"), color = tokens.text2, fontSize = 13.sp, lineHeight = 19.sp)
    Spacer(Modifier.height(12.dp))
    RecapRow(vm.t("code.recapName"), state.codeWizardName.trim(), tokens)
    Spacer(Modifier.height(6.dp))
    RecapRow(
        vm.t("code.recapFolder"),
        if (folder.isEmpty()) vm.t("code.noFolder") else Workspace.display(folder),
        tokens
    )
    Spacer(Modifier.height(14.dp))
    Text(
        vm.t("code.whatHappens"), color = tokens.text, fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold
    )
    Spacer(Modifier.height(8.dp))
    BulletLine(vm.t("code.what1"), tokens)
    Spacer(Modifier.height(6.dp))
    BulletLine(if (folder.isNotEmpty()) vm.t("code.what2") else vm.t("code.what3NoFolder"), tokens)
    Spacer(Modifier.height(12.dp))
    Box(
        Modifier
            .fillMaxWidth()
            .clip(tokens.shape(12.dp))
            .background(tokens.surface2)
            .padding(12.dp)
    ) {
        Text(vm.t("code.limitNote"), color = tokens.text2, fontSize = 12.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun RecapRow(label: String, value: String, tokens: Tokens) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(label, color = tokens.text3, fontSize = 12.sp, modifier = Modifier.width(72.dp))
        Text(
            value, color = tokens.text, fontSize = 13.sp,
            fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun BulletLine(text: String, tokens: Tokens) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text("•", color = tokens.accent, fontSize = 12.sp)
        Spacer(Modifier.width(7.dp))
        Text(text, color = tokens.text2, fontSize = 12.5.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
    }
}

// ── project workspace ─────────────────────────────────────────────────────
@Composable
private fun CodeWorkspace(state: UiState, vm: AppViewModel, project: CodeProject) {
    val tokens = LocalTokens.current
    Column(Modifier.fillMaxSize().background(tokens.bg)) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(tokens.surface)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(tokens.shape(if (tokens.material) 10.dp else 8.dp))
                        .background(tokens.accentSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        HarnessIcons.of("code"), contentDescription = null,
                        tint = tokens.accent, modifier = Modifier.size(15.dp)
                    )
                }
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        project.name, color = tokens.text, fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1
                    )
                    val folderLabel = if (project.folderUri.isNotEmpty()) {
                        Workspace.display(project.folderUri)
                    } else {
                        vm.t("code.noFolder")
                    }
                    Text(
                        vm.t("code.projectLabel") + " · " + folderLabel,
                        color = tokens.text3, fontSize = 10.5.sp, maxLines = 1
                    )
                }
                Text(
                    vm.t("code.backToProjects"), color = tokens.accent, fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(tokens.shape(if (tokens.material) 12.dp else 8.dp))
                        .clickable { vm.openCodeHome() }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CodePanelToggle(
                    label = vm.t("code.panelFiles") + if (state.codeFilesOpen) "  ▾" else "  ▸",
                    active = state.codeFilesOpen, tokens = tokens,
                    modifier = Modifier.weight(1f),
                    onClick = { vm.toggleCodeFiles() }
                )
                CodePanelToggle(
                    label = vm.t("code.panelTerminal") + if (state.codeTerminalOpen) "  ▾" else "  ▸",
                    active = state.codeTerminalOpen, tokens = tokens,
                    modifier = Modifier.weight(1f),
                    onClick = { vm.toggleCodeTerminal() }
                )
            }
        }
        Divider(tokens)
        if (state.codeFilesOpen) CodeFilesPanel(state, vm, project, tokens)
        if (state.codeTerminalOpen) CodeTerminalPanel(vm, tokens)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            // The same chat as the other screens: it reads the project from the
            // open conversation and shows the code context to the agent.
            ChatScreen(state, vm, showNavRow = false)
        }
    }
}

@Composable
private fun CodePanelToggle(
    label: String,
    active: Boolean,
    tokens: Tokens,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = tokens.shape(if (tokens.material) 16.dp else 9.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(if (active) tokens.accentSoft else tokens.surface2)
            .border(1.dp, if (active) tokens.accent else tokens.line, shape)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            label,
            color = if (active) tokens.accent else tokens.text2,
            fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1
        )
    }
}

@Composable
private fun CodeFilesPanel(state: UiState, vm: AppViewModel, project: CodeProject, tokens: Tokens) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(tokens.surface2)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(vm.t("code.filesTitle"), tokens, Modifier.weight(1f))
            Pill(vm.t("code.filesReadOnly"), tokens)
            Spacer(Modifier.width(8.dp))
            Text(
                vm.t("code.filesRefresh"), color = tokens.accent, fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(tokens.shape(8.dp))
                    .clickable { vm.refreshCodeFiles() }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        when {
            project.folderUri.isEmpty() -> {
                Text(vm.t("code.filesNoFolder"), color = tokens.text2, fontSize = 12.sp, lineHeight = 17.sp)
            }
            state.codeFilesError.isNotEmpty() -> {
                Text(
                    vm.t("code.filesError", mapOf("error" to state.codeFilesError)),
                    color = tokens.danger, fontSize = 12.sp, lineHeight = 17.sp
                )
            }
            state.codeFiles.isEmpty() || state.codeFiles.all { it.entries.isEmpty() } -> {
                Text(vm.t("code.filesEmpty"), color = tokens.text3, fontSize = 12.sp)
            }
            else -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 170.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    state.codeFiles.forEach { listing ->
                        listing.entries.forEach { entry ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    HarnessIcons.of(if (entry.isFolder) "layers" else "code"),
                                    contentDescription = null,
                                    tint = tokens.text3, modifier = Modifier.size(12.dp)
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    if (entry.isFolder) entry.name + "/" else entry.name,
                                    color = tokens.text2, fontSize = 12.sp, maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    Divider(tokens)
}

@Composable
private fun CodeTerminalPanel(vm: AppViewModel, tokens: Tokens) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(tokens.surface2)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Eyebrow(vm.t("code.terminalTitle"), tokens)
        Spacer(Modifier.height(6.dp))
        Text(
            vm.t("code.terminalUnavailable"), color = tokens.text2,
            fontSize = 12.5.sp, lineHeight = 18.sp
        )
    }
    Divider(tokens)
}
