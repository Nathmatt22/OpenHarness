package io.openharness.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.BuildConfig
import io.openharness.mobile.data.Connection
import io.openharness.mobile.data.SupabaseConfig
import io.openharness.mobile.net.Feedback
import io.openharness.mobile.net.Integrations
import io.openharness.mobile.net.NativeIntegrations
import io.openharness.mobile.util.I18n
import io.openharness.mobile.ui.theme.LocalTokens
import io.openharness.mobile.ui.theme.MaterialSeeds
import io.openharness.mobile.ui.theme.ThemeStyle
import kotlinx.coroutines.launch
import io.openharness.mobile.ui.theme.shape
import io.openharness.mobile.ui.theme.circleShape

@Composable
private fun settingsSections(vm: AppViewModel): List<Triple<String, String, String>> = listOf(
    Triple("appearance", vm.t("set.appearance"), "sparkles"),
    Triple("connections", vm.t("set.connections"), "settings"),
    Triple("teams", vm.t("set.teams"), "users"),
    Triple("integrations", vm.t("set.integrations"), "workflow"),
    Triple("automations", vm.t("set.automations"), "clock"),
    Triple("agents", vm.t("set.agents"), "edit"),
    Triple("feedback", vm.t("feedback.title"), "chat"),
    Triple("update", vm.t("set.update"), "globe")
)

/**
 * Settings navigation in the main drawer: same sidebar style as the main
 * navigation, with Back first and one section at a time.
 */
@Composable
fun SettingsSidebar(state: UiState, vm: AppViewModel, close: () -> Unit) {
    val tokens = LocalTokens.current
    val activeSection = state.settingsSection.ifEmpty { "appearance" }
    Column(
        Modifier
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 16.dp)
    ) {
        BrandBlock(tokens)
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(tokens.shape(if (tokens.material) 20.dp else 8.dp))
                .background(tokens.surface2)
                .clickable { vm.backFromSettings(); close() }
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("←", color = tokens.accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(8.dp))
            Text(vm.t("set.back"), color = tokens.accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                HarnessIcons.of("settings"), contentDescription = null,
                tint = tokens.text2, modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                vm.t("set.title"), color = tokens.text, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.line))
        Spacer(Modifier.height(8.dp))
        settingsSections(vm).forEach { (id, label, icon) ->
            val active = activeSection == id
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 1.dp)
                    .clip(tokens.shape(if (tokens.material) 20.dp else 8.dp))
                    .background(if (active) tokens.accentSoft else Color.Transparent)
                    .clickable { vm.setSettingsSection(id); close() }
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
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
fun SettingsScreen(
    state: UiState,
    vm: AppViewModel,
    newTeamFolders: List<String>,
    onNewTeamFolders: (List<String>) -> Unit,
    onPickFolder: (String?) -> Unit
) {
    val tokens = LocalTokens.current
    val scroll = rememberScrollState()
    val section = state.settingsSection.ifEmpty { "appearance" }

    Column(
        Modifier
            .fillMaxSize()
            .background(tokens.bg)
            .verticalScroll(scroll)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (state.notice.isNotEmpty()) {
            val positive = state.notice.startsWith("✓")
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(tokens.shape(10.dp))
                    .background(
                        if (positive) tokens.ok.copy(alpha = 0.14f) else tokens.danger.copy(alpha = 0.12f)
                    )
                    .clickable { vm.clearNotice() }
                    .padding(12.dp)
            ) {
                Text(
                    state.notice,
                    color = if (positive) tokens.ok else tokens.danger,
                    fontSize = 12.sp
                )
            }
        }

        when (section) {
            "appearance" -> {
                LanguageCard(state, vm)
                ThemeCard(state, vm)
                AutoModelCard(state, vm)
            }
            "connections" -> ConnectionCard(state, vm)
            "teams" -> TeamsCard(state, vm, newTeamFolders, onNewTeamFolders, onPickFolder)
            "integrations" -> IntegrationsCard(state, vm)
            "automations" -> AutomationsCard(state, vm)
            "agents" -> AgentsCard(state, vm)
            "feedback" -> FeedbackCard(state, vm)
            "update" -> UpdateCard(state, vm)
        }
        Spacer(Modifier.height(20.dp))
    }
}

/** In-app feedback: sends category + message to the shared Supabase `feedback` table. */
@Composable
private fun FeedbackCard(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    val scope = rememberCoroutineScope()
    var category by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var resultOk by remember { mutableStateOf<Boolean?>(null) }
    var resultText by remember { mutableStateOf("") }
    val configured = SupabaseConfig.isConfigured()
    val platform = "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})"
    val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    fun errorText(code: String): String = when (code) {
        "category" -> vm.t("feedback.errCategory")
        "message" -> vm.t("feedback.errMessage")
        "too_long" -> vm.t("feedback.errTooLong")
        "not_configured" -> vm.t("feedback.errNotConfigured")
        else -> vm.t("feedback.errSend")
    }

    HarnessCard(tokens) {
        SectionHeader(vm.t("feedback.title"), tokens)
        Caption(vm.t("feedback.sub"), tokens)
        Spacer(Modifier.height(10.dp))

        if (!configured) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(tokens.shape(10.dp))
                    .background(tokens.danger.copy(alpha = 0.12f))
                    .padding(11.dp)
            ) {
                Text(vm.t("feedback.notConfigured"), color = tokens.danger, fontSize = 11.5.sp)
            }
            Spacer(Modifier.height(10.dp))
        }

        Caption(vm.t("feedback.category"), tokens)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HarnessButton(
                vm.t("feedback.categoryBug"), tokens,
                primary = category == "bug",
                onClick = { category = "bug"; resultOk = null },
                modifier = Modifier.weight(1f)
            )
            HarnessButton(
                vm.t("feedback.categorySuggestion"), tokens,
                primary = category == "suggestion",
                onClick = { category = "suggestion"; resultOk = null },
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(10.dp))

        Field(
            message,
            { message = it; resultOk = null },
            vm.t("feedback.message"),
            vm,
            vm.t("feedback.messagePlaceholder"),
            lines = 5
        )
        Spacer(Modifier.height(8.dp))
        Caption(
            vm.t("feedback.techInfo") + " v${BuildConfig.VERSION_NAME} · $platform · $today",
            tokens
        )
        Spacer(Modifier.height(10.dp))

        HarnessButton(
            if (busy) vm.t("feedback.sending") else vm.t("feedback.send"),
            tokens,
            primary = true,
            enabled = category.isNotEmpty() && message.isNotBlank() && !busy && configured,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (category != "bug" && category != "suggestion") {
                    resultOk = false
                    resultText = vm.t("feedback.errCategory")
                    return@HarnessButton
                }
                if (message.isBlank()) {
                    resultOk = false
                    resultText = vm.t("feedback.errMessage")
                    return@HarnessButton
                }
                busy = true
                resultOk = null
                scope.launch {
                    val result = Feedback.send(category, message, BuildConfig.VERSION_NAME, platform)
                    if (result.ok) {
                        message = ""
                        resultOk = true
                        resultText = vm.t("feedback.sent")
                    } else {
                        resultOk = false
                        resultText = errorText(result.errorCode)
                    }
                    busy = false
                }
            }
        )

        if (resultOk != null) {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(tokens.shape(10.dp))
                    .background(
                        if (resultOk == true) tokens.ok.copy(alpha = 0.14f) else tokens.danger.copy(alpha = 0.12f)
                    )
                    .padding(11.dp)
            ) {
                Text(
                    resultText,
                    color = if (resultOk == true) tokens.ok else tokens.danger,
                    fontSize = 11.5.sp
                )
            }
        }
    }
}

/** Checks this repository's releases, downloads the APK and hands it to Android. */
@Composable
private fun UpdateCard(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    val update = state.update

    HarnessCard(tokens) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeader(vm.t("set.update"), tokens)
            Spacer(Modifier.width(8.dp))
            Pill("v${update.version}", tokens, ok = update.available.isEmpty())
        }
        Caption(vm.t("set.updateSub"), tokens)
        Spacer(Modifier.height(8.dp))
        Text(
            vm.t("set.updateCurrent", mapOf("version" to update.version, "code" to update.code.toString())),
            color = tokens.text2, fontSize = 11.5.sp
        )
        Spacer(Modifier.height(10.dp))

        when {
            update.downloading -> {
                Text(
                    vm.t("set.updateDownloading", mapOf("percent" to update.progress.toString())),
                    color = tokens.accent, fontSize = 12.sp
                )
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { update.progress / 100f },
                    color = tokens.accent,
                    trackColor = tokens.surface3,
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(tokens.shape(99.dp))
                )
            }

            update.ready -> {
                Text(vm.t("set.updateReady"), color = tokens.ok, fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                HarnessButton(
                    vm.t("set.updateInstall"), tokens, primary = true,
                    icon = HarnessIcons.of("check"),
                    onClick = { vm.installUpdate() }
                )
            }

            update.available.isNotEmpty() -> {
                Text(
                    vm.t(
                        "set.updateAvailable",
                        mapOf("version" to update.available, "size" to sizeLabel(update.size))
                    ),
                    color = tokens.accent, fontSize = 12.5.sp
                )
                if (update.notes.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(vm.t("set.updateNotes"), color = tokens.text2, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        update.notes,
                        color = tokens.text3, fontSize = 11.sp,
                        maxLines = 6, lineHeight = 15.sp
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HarnessButton(
                        vm.t("set.updateDownload"), tokens, primary = true,
                        onClick = { vm.downloadUpdate() },
                        modifier = Modifier.weight(1f)
                    )
                    HarnessButton(
                        vm.t("set.updateCheck"), tokens,
                        enabled = !update.checking,
                        onClick = { vm.checkUpdates() },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            else -> {
                if (update.checked) {
                    Text(vm.t("set.updateUpToDate"), color = tokens.ok, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                }
                HarnessButton(
                    if (update.checking) vm.t("set.updateChecking") else vm.t("set.updateCheck"),
                    tokens,
                    icon = HarnessIcons.of("globe"),
                    enabled = !update.checking,
                    onClick = { vm.checkUpdates() }
                )
            }
        }

        if (update.error.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(tokens.shape(10.dp))
                    .background(tokens.danger.copy(alpha = 0.12f))
                    .padding(11.dp)
            ) {
                Text(update.error, color = tokens.danger, fontSize = 11.5.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Caption(vm.t("set.updateSignature"), tokens)
    }
}

private fun sizeLabel(bytes: Long): String = when {
    bytes <= 0L -> "—"
    bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f Mo", bytes / (1024.0 * 1024.0))
    else -> "${bytes / 1024} Ko"
}

@Composable
private fun LanguageCard(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    HarnessCard(tokens) {
        SectionHeader(vm.t("set.language"), tokens)
        Caption(vm.t("set.languageSub"), tokens)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            I18n.languages.forEach { (lang, label) ->
                HarnessButton(
                    label = label,
                    tokens = tokens,
                    primary = state.lang == lang,
                    onClick = { vm.setLang(lang) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ThemeCard(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    HarnessCard(tokens) {
        SectionHeader(vm.t("set.theme"), tokens)
        Caption(vm.t("set.themeSub"), tokens)
        Spacer(Modifier.height(10.dp))
        ThemeStyle.values().toList().chunked(2).forEachIndexed { index, rowStyles ->
            if (index > 0) Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowStyles.forEach { style ->
                    val label = when (style) {
                        ThemeStyle.HARNESS -> "OpenHarness"
                        ThemeStyle.CLAUDE -> "Claude"
                        ThemeStyle.GPT -> "GPT"
                        ThemeStyle.MATERIAL -> vm.t("set.themeMaterial")
                        ThemeStyle.CLI -> vm.t("set.themeCli")
                    }
                    HarnessButton(
                        label, tokens,
                        primary = state.theme == style,
                        onClick = { vm.setTheme(style) },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (rowStyles.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(8.dp))
        HarnessButton(
            if (state.light) vm.t("side.darkTheme") else vm.t("side.lightTheme"),
            tokens,
            icon = HarnessIcons.of("globe"),
            onClick = { vm.toggleTheme() }
        )
        Spacer(Modifier.height(8.dp))
        HarnessButton(
            vm.t("set.amoled"), tokens,
            primary = state.amoled,
            onClick = { vm.setAmoled(!state.amoled) }
        )
        Spacer(Modifier.height(6.dp))
        Caption(vm.t("set.amoledSub"), tokens)

        if (state.theme == ThemeStyle.MATERIAL) {
            Spacer(Modifier.height(14.dp))
            SectionHeader(vm.t("set.materialColor"), tokens)
            Caption(vm.t("set.materialColorSub"), tokens)
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HarnessButton(
                    vm.t("set.materialColorWallpaper"), tokens,
                    primary = state.materialColor.isEmpty(),
                    onClick = { vm.setMaterialColor("") }
                )
                MaterialSeeds.forEach { seed ->
                    val selected = state.materialColor == seed.hex
                    val swatch = Color(0xFF000000L or seed.hex.removePrefix("#").toLong(16))
                    val label = vm.t("set.materialColor_" + seed.id)
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(tokens.circleShape)
                            .background(swatch)
                            .border(
                                width = if (selected) 3.dp else 1.dp,
                                color = if (selected) tokens.text else tokens.line,
                                shape = tokens.circleShape
                            )
                            .clickable(onClickLabel = label) { vm.setMaterialColor(seed.hex) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoModelCard(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    HarnessCard(tokens) {
        SectionHeader(vm.t("set.autoTitle"), tokens)
        Caption(vm.t("set.autoSub"), tokens)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HarnessButton(
                vm.t("set.autoOn"), tokens,
                primary = state.autoModel,
                onClick = { if (!state.autoModel) vm.toggleAutoModel() },
                modifier = Modifier.weight(1f)
            )
            HarnessButton(
                vm.t("set.autoOff"), tokens,
                primary = !state.autoModel,
                onClick = { if (state.autoModel) vm.toggleAutoModel() },
                modifier = Modifier.weight(1f)
            )
        }
        if (state.autoModel && state.autoPicked.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Caption(vm.t("set.autoPicked", mapOf("model" to state.autoPicked)), tokens)
        }
    }
}

@Composable
private fun ConnectionCard(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("claude") }
    var baseUrl by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    // A provider can hold several models; the first one is its default.
    var models by remember { mutableStateOf(listOf<String>()) }
    var modelDraft by remember { mutableStateOf("") }
    // Editing an existing row prefills the form; saving then updates in place.
    var editingId by remember { mutableStateOf<String?>(null) }

    fun addModels(raw: String) {
        val parts = raw.split(",", "\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return
        models = (models + parts).distinct().take(100)
        modelDraft = ""
    }

    fun resetForm() {
        editingId = null
        name = ""; type = "claude"; baseUrl = ""; apiKey = ""; models = emptyList(); modelDraft = ""
    }

    HarnessCard(tokens) {
        SectionHeader(vm.t("set.connections"), tokens)
        Caption(vm.t("set.connectionsSub"), tokens)
        Spacer(Modifier.height(12.dp))

        Field(name, { name = it }, vm.t("set.name"), vm, "Ma clé Anthropic")
        Spacer(Modifier.height(8.dp))

        Caption(vm.t("set.providerType"), tokens)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            listOf("claude" to "Claude", "openai" to "OpenAI", "custom" to vm.t("set.custom")).forEach { (value, label) ->
                HarnessButton(
                    label, tokens,
                    primary = type == value,
                    onClick = {
                        type = value
                        if (value == "custom") {
                            // OpenAI-compatible endpoint: editable prefilled defaults.
                            if (baseUrl.isBlank()) baseUrl = "http://localhost:11434/v1"
                            if (models.isEmpty()) {
                                models = listOf("llama3.2")
                                modelDraft = ""
                            }
                        } else {
                            baseUrl = ""
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Text(
            if (type == "custom") {
                vm.t("set.customNote") + "\n" + vm.t("set.customUrlHint") + " http://localhost:11434/v1)"
            } else {
                "Claude : https://api.anthropic.com/v1/messages\nOpenAI : https://api.openai.com/v1/chat/completions"
            },
            color = tokens.text3, fontSize = 10.5.sp, lineHeight = 15.sp
        )
        Spacer(Modifier.height(10.dp))

        if (type == "custom") {
            Field(baseUrl, { baseUrl = it }, vm.t("set.baseUrl") + " " + vm.t("set.baseUrlEditable"), vm, "http://localhost:11434/v1")
            Spacer(Modifier.height(8.dp))
        }

        Caption(vm.t("set.models"), tokens)
        Spacer(Modifier.height(2.dp))
        Caption(vm.t("set.modelsSub"), tokens)
        Spacer(Modifier.height(6.dp))
        models.forEachIndexed { index, item ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .clip(tokens.shape(if (tokens.material) 18.dp else 7.dp))
                    .background(if (index == 0) tokens.accentSoft else tokens.surface2)
                    .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    item + if (index == 0) "  ·  " + vm.t("set.modelDefaultTag") else "",
                    color = if (index == 0) tokens.accent else tokens.text, fontSize = 12.sp,
                    maxLines = 1, modifier = Modifier.weight(1f)
                )
                if (index != 0) {
                    Text(
                        vm.t("set.modelDefault"), color = tokens.text3, fontSize = 10.sp,
                        modifier = Modifier
                            .clickable { models = listOf(item) + models.filter { it != item } }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
                Text(
                    "×", color = tokens.text3, fontSize = 15.sp,
                    modifier = Modifier
                        .clickable { models = models.filter { it != item } }
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Field(modelDraft, { modelDraft = it }, "", vm, vm.t("set.modelPlaceholder"))
            }
            HarnessButton(
                vm.t("set.modelAdd"), tokens,
                onClick = { addModels(modelDraft) }
            )
        }

        Spacer(Modifier.height(10.dp))
        Field(
            apiKey, { apiKey = it }, vm.t("set.apiKey"), vm,
            if (editingId != null) vm.t("set.apiKeyKeep") else vm.t("set.apiKeyPlaceholder"),
            password = true
        )

        Spacer(Modifier.height(12.dp))
        val pending = modelDraft.trim().split(",", "\n").map { it.trim() }.filter { it.isNotEmpty() }
        val allModels = (models + pending).distinct()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HarnessButton(
                if (editingId != null) vm.t("set.updateConnection") else vm.t("set.saveConnection"),
                tokens, primary = true,
                onClick = {
                    vm.saveConnection(name, type, baseUrl, allModels.firstOrNull().orEmpty(), apiKey, editingId, allModels)
                    resetForm()
                },
                modifier = Modifier.weight(1f)
            )
            HarnessButton(
                vm.t("set.test"), tokens,
                onClick = {
                    vm.testConnection(
                        AppViewModel.TestPayload(
                            key = "form", type = type, baseUrl = baseUrl, apiKey = apiKey,
                            model = allModels.firstOrNull().orEmpty()
                        )
                    )
                },
                modifier = Modifier.weight(1f)
            )
        }
        if (editingId != null) {
            Spacer(Modifier.height(8.dp))
            HarnessButton(
                vm.t("set.cancel"), tokens,
                onClick = { resetForm() },
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (state.data.connections.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Divider(tokens)
            Spacer(Modifier.height(10.dp))
        }
        state.data.connections.forEach { connection ->
            ConnectionRow(connection, state, vm, onEdit = {
                editingId = connection.id
                name = connection.name
                type = connection.type
                baseUrl = connection.baseUrl
                models = connection.modelList()
                modelDraft = ""
                apiKey = ""
            })
        }

        Spacer(Modifier.height(12.dp))
        Caption(vm.t("set.openaiNote"), tokens)
    }
}

@Composable
private fun ConnectionRow(
    connection: Connection,
    state: UiState,
    vm: AppViewModel,
    onEdit: () -> Unit
) {
    val tokens = LocalTokens.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(connection.name, color = tokens.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(6.dp))
                Pill(connection.type, tokens)
            }
            Text(
                connection.modelList().joinToString(" · ") + if (connection.baseUrl.isNotEmpty()) " · ${connection.baseUrl}" else "",
                color = tokens.text3, fontSize = 11.sp
            )
        }
        val result = state.testResults[connection.id]
        Text(
            when {
                state.testingId == connection.id -> vm.t("set.testing")
                result == true -> vm.t("set.testOk")
                result == false -> vm.t("set.testFail")
                else -> vm.t("set.test")
            },
            color = when {
                result == true -> tokens.ok
                result == false -> tokens.danger
                else -> tokens.accent
            },
            fontSize = 12.sp,
            modifier = Modifier
                .clickable(enabled = state.testingId != connection.id) {
                    vm.testConnection(AppViewModel.TestPayload(key = connection.id, id = connection.id))
                }
                .padding(horizontal = 6.dp, vertical = 4.dp)
        )
        Text(
            vm.t("set.edit"),
            color = tokens.accent, fontSize = 12.sp,
            modifier = Modifier
                .clickable { onEdit() }
                .padding(horizontal = 6.dp, vertical = 4.dp)
        )
        Text(
            vm.t("set.delete"),
            color = tokens.danger, fontSize = 12.sp,
            modifier = Modifier
                .clickable { vm.deleteConnection(connection.id) }
                .padding(horizontal = 6.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun IntegrationsCard(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    var kind by remember { mutableStateOf(Integrations.GITHUB) }
    var name by remember { mutableStateOf("") }
    var primary by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var clientId by remember { mutableStateOf(BuildConfig.GOOGLE_OAUTH_CLIENT_ID) }
    var clientSecret by remember { mutableStateOf(BuildConfig.GOOGLE_OAUTH_CLIENT_SECRET) }
    val nativeItems = state.data.integrations.filter { NativeIntegrations.isNative(it.kind) }
    val connecting = state.oauth.connectingKind.isNotEmpty()

    HarnessCard(tokens) {
        SectionHeader(vm.t("set.integrations"), tokens)
        Caption(vm.t("set.integrationsSub"), tokens)
        Spacer(Modifier.height(12.dp))

        // ── direct Google OAuth connections (no MCP, no terminal) ──────────
        Text(vm.t("oauth.title"), color = tokens.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Caption(vm.t("oauth.sub"), tokens)
        Spacer(Modifier.height(8.dp))
        Field(
            clientId,
            { clientId = it; vm.clearOAuthError() },
            vm.t("oauth.clientId"), vm, "1234-abc.apps.googleusercontent.com"
        )
        Spacer(Modifier.height(8.dp))
        Field(
            clientSecret,
            { clientSecret = it; vm.clearOAuthError() },
            vm.t("oauth.clientSecret"), vm, password = true
        )
        Spacer(Modifier.height(6.dp))
        Caption(vm.t("oauth.hint"), tokens)

        NativeIntegrations.providers.forEach { provider ->
            val item = nativeItems.firstOrNull { it.kind == provider.kind }
            val label = when (provider.kind) {
                NativeIntegrations.GOOGLE_CALENDAR -> vm.t("oauth.calendar")
                NativeIntegrations.GOOGLE_GMAIL -> vm.t("oauth.gmail")
                else -> provider.titleFr
            }
            val toolsLabel = when (provider.kind) {
                NativeIntegrations.GOOGLE_CALENDAR -> vm.t("oauth.calendarTools")
                NativeIntegrations.GOOGLE_GMAIL -> vm.t("oauth.gmailTools")
                else -> ""
            }
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(tokens.shape(12.dp))
                    .background(tokens.surface2)
                    .padding(12.dp)
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            label, color = tokens.text, fontSize = 13.sp,
                            fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f)
                        )
                        Pill(
                            if (item != null) vm.t("oauth.connectedPill") else vm.t("oauth.disconnectedPill"),
                            tokens, ok = item != null
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Caption(toolsLabel, tokens)
                    if (item != null) {
                        val account = configSummary(item.config, item.kind)
                        if (account.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(account, color = tokens.text2, fontSize = 11.5.sp, maxLines = 1)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (item != null) {
                            HarnessButton(
                                vm.t("oauth.disconnect"), tokens,
                                onClick = { vm.disconnectNative(item.id) },
                                modifier = Modifier.weight(1f)
                            )
                            HarnessButton(
                                if (state.integrationTesting == item.id) "…" else vm.t("set.test"),
                                tokens,
                                enabled = state.integrationTesting != item.id,
                                onClick = { vm.testIntegration(item.id) },
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            HarnessButton(
                                if (connecting && state.oauth.connectingKind == provider.kind) "…"
                                else vm.t("oauth.connect"),
                                tokens, primary = true,
                                enabled = !connecting,
                                onClick = { vm.connectNative(provider.kind, clientId, clientSecret) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        if (connecting) {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(tokens.shape(10.dp))
                    .background(tokens.accentSoft)
                    .padding(11.dp)
            ) {
                Column {
                    Text(state.oauth.status, color = tokens.accent, fontSize = 11.5.sp)
                    Spacer(Modifier.height(8.dp))
                    HarnessButton(vm.t("oauth.cancel"), tokens, onClick = { vm.cancelOAuth() })
                }
            }
        }
        if (state.oauth.error.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(tokens.shape(10.dp))
                    .background(tokens.danger.copy(alpha = 0.12f))
                    .padding(11.dp)
            ) {
                Text(state.oauth.error, color = tokens.danger, fontSize = 11.5.sp)
            }
        }

        Spacer(Modifier.height(16.dp))
        Divider(tokens)
        Spacer(Modifier.height(12.dp))
        Text(vm.t("oauth.other"), color = tokens.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                Integrations.GITHUB to "GitHub",
                Integrations.GMAIL to "Gmail IMAP",
                Integrations.STACK to "Stack",
                Integrations.MCP to "MCP"
            ).forEach { (value, label) ->
                HarnessButton(
                    label, tokens,
                    primary = kind == value,
                    onClick = { kind = value; primary = "" },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Field(name, { name = it }, vm.t("set.name"), vm)

        if (kind != Integrations.STACK) {
            Spacer(Modifier.height(8.dp))
            when (kind) {
                Integrations.GITHUB -> Field(primary, { primary = it }, vm.t("set.githubRepo"), vm, "owner/repo")
                Integrations.GMAIL -> Field(primary, { primary = it }, vm.t("set.gmailAddress"), vm, "nom@gmail.com")
                else -> Field(primary, { primary = it }, vm.t("set.mcpUrl"), vm, "https://exemple.dev/mcp")
            }
        } else {
            Spacer(Modifier.height(6.dp))
            Caption(vm.t("set.stackHint"), tokens)
        }

        Spacer(Modifier.height(8.dp))
        Field(
            secret, { secret = it },
            when (kind) {
                Integrations.GITHUB -> vm.t("set.githubToken")
                Integrations.GMAIL -> vm.t("set.gmailPassword")
                Integrations.MCP -> vm.t("set.mcpToken")
                else -> vm.t("set.tokenOptional")
            },
            vm, password = true
        )
        Spacer(Modifier.height(12.dp))
        HarnessButton(
            vm.t("set.addIntegration"), tokens, primary = true,
            enabled = name.isNotBlank(),
            onClick = {
                vm.saveIntegration(name, kind, primary, secret)
                name = ""; primary = ""; secret = ""
            }
        )

        val others = state.data.integrations.filter { !NativeIntegrations.isNative(it.kind) }
        if (others.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Divider(tokens)
            Spacer(Modifier.height(6.dp))
        }
        others.forEach { item ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(item.name, color = tokens.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(
                        item.kind + " · " + configSummary(item.config, item.kind),
                        color = tokens.text3, fontSize = 10.5.sp, maxLines = 1
                    )
                }
                Text(
                    if (item.enabled) vm.t("set.disable") else vm.t("set.enable"),
                    color = tokens.text2, fontSize = 11.sp,
                    modifier = Modifier
                        .clickable { vm.toggleIntegration(item.id, !item.enabled) }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                )
                Text(
                    if (state.integrationTesting == item.id) "…" else vm.t("set.test"),
                    color = tokens.accent, fontSize = 11.sp,
                    modifier = Modifier
                        .clickable(enabled = state.integrationTesting != item.id) { vm.testIntegration(item.id) }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                )
                Text(
                    vm.t("set.delete"), color = tokens.danger, fontSize = 11.sp,
                    modifier = Modifier
                        .clickable { vm.deleteIntegration(item.id) }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Caption(vm.t("set.integrationsNote"), tokens)
    }
}

@Composable
private fun AutomationsCard(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    var name by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var agentId by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf(60) }
    val agents = state.data.agents

    HarnessCard(tokens) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeader(vm.t("set.automations"), tokens)
            Spacer(Modifier.width(8.dp))
            Pill(vm.t("set.allDay"), tokens, ok = state.data.automations.any { it.enabled })
        }
        Caption(vm.t("set.automationsSub"), tokens)
        Spacer(Modifier.height(10.dp))

        Field(name, { name = it }, vm.t("set.name"), vm, vm.t("set.automationNamePlaceholder"))
        Spacer(Modifier.height(8.dp))
        Caption(vm.t("set.automationAgent"), tokens)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            agents.forEach { agent ->
                val selected = (agentId.ifEmpty { agents.firstOrNull()?.id.orEmpty() }) == agent.id
                HarnessButton(agent.name, tokens, primary = selected, onClick = { agentId = agent.id })
            }
        }
        Spacer(Modifier.height(8.dp))
        Field(
            prompt, { prompt = it }, vm.t("set.automationPrompt"), vm,
            vm.t("set.automationPromptPlaceholder"), lines = 3
        )
        Spacer(Modifier.height(8.dp))
        Caption(vm.t("set.automationInterval"), tokens)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(15, 30, 60, 240).forEach { value ->
                HarnessButton(
                    vm.t("set.minutes", mapOf("count" to value.toString())), tokens,
                    primary = minutes == value,
                    onClick = { minutes = value },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HarnessButton(
                vm.t("set.automationSave"), tokens, primary = true,
                enabled = name.isNotBlank() && prompt.isNotBlank(),
                onClick = {
                    vm.saveAutomation(name, agentId, prompt, minutes)
                    name = ""; prompt = ""
                },
                modifier = Modifier.weight(1f)
            )
            HarnessButton(
                vm.t("set.runNow"), tokens,
                onClick = { vm.runAutomationNow() },
                modifier = Modifier.weight(1f)
            )
        }

        if (state.data.automations.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Divider(tokens)
        }
        state.data.automations.forEach { item ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, color = tokens.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            vm.agentName(item.agentId) + " · " +
                                vm.t("set.minutes", mapOf("count" to item.intervalMinutes.toString())) + " · " +
                                if (item.lastRun.isBlank()) vm.t("set.never")
                                else item.lastRun.take(16).replace("T", " "),
                            color = tokens.text3, fontSize = 10.5.sp, maxLines = 1
                        )
                    }
                    Text(
                        if (item.enabled) vm.t("set.disable") else vm.t("set.enable"),
                        color = tokens.text2, fontSize = 11.sp,
                        modifier = Modifier
                            .clickable { vm.toggleAutomation(item.id, !item.enabled) }
                            .padding(horizontal = 4.dp, vertical = 6.dp)
                    )
                    Text(
                        vm.t("set.delete"), color = tokens.danger, fontSize = 11.sp,
                        modifier = Modifier
                            .clickable { vm.deleteAutomation(item.id) }
                            .padding(horizontal = 4.dp, vertical = 6.dp)
                    )
                }
                if (item.lastResult.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        item.lastResult, color = tokens.text2, fontSize = 11.5.sp,
                        maxLines = 3, lineHeight = 16.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        HarnessButton(vm.t("set.refresh"), tokens, onClick = { vm.refreshAutomations() })
    }
}

private fun configSummary(config: String, kind: String): String = try {
    val json = org.json.JSONObject(config.ifBlank { "{}" })
    when (kind) {
        Integrations.GITHUB -> json.optString("repo")
        Integrations.GMAIL -> json.optString("email")
        Integrations.GOOGLE_CALENDAR, Integrations.GOOGLE_GMAIL -> json.optString("email")
        Integrations.MCP -> json.optString("url")
        else -> ""
    }
} catch (_: Throwable) {
    ""
}

@Composable
private fun TeamsCard(
    state: UiState,
    vm: AppViewModel,
    pendingFolders: List<String>,
    onPendingFolders: (List<String>) -> Unit,
    onPickFolder: (String?) -> Unit
) {
    val tokens = LocalTokens.current
    var teamName by remember { mutableStateOf("") }
    val selected = remember { mutableStateOf(setOf<String>()) }
    // Editing an existing team reloads its agents and folders into the form.
    var editingTeamId by remember { mutableStateOf<String?>(null) }

    HarnessCard(tokens) {
        SectionHeader(vm.t("set.teams"), tokens)
        Caption(vm.t("set.teamsSub"), tokens)
        Spacer(Modifier.height(12.dp))

        Field(teamName, { teamName = it }, vm.t("set.teamName"), vm, vm.t("set.teamNamePlaceholder"))
        Spacer(Modifier.height(10.dp))

        Caption(vm.t("set.participants"), tokens)
        state.data.agents.forEach { agent ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        selected.value = if (selected.value.contains(agent.id)) {
                            selected.value - agent.id
                        } else {
                            selected.value + agent.id
                        }
                    }
            ) {
                Checkbox(
                    checked = selected.value.contains(agent.id),
                    onCheckedChange = {
                        selected.value = if (it) selected.value + agent.id else selected.value - agent.id
                    },
                    colors = CheckboxDefaults.colors(checkedColor = tokens.accent, uncheckedColor = tokens.lineStrong)
                )
                Text(agent.name, color = tokens.text, fontSize = 13.sp)
            }
        }

        Spacer(Modifier.height(10.dp))
        Caption(vm.t("set.folders"), tokens)
        Spacer(Modifier.height(6.dp))
        HarnessButton(
            vm.t("set.assignFolder"), tokens,
            icon = HarnessIcons.of("layers"),
            onClick = { onPickFolder(null) }
        )
        pendingFolders.forEach { folder ->
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    folder, color = tokens.text2, fontSize = 10.5.sp,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Text(
                    "×", color = tokens.danger, fontSize = 15.sp,
                    modifier = Modifier
                        .clickable { onPendingFolders(pendingFolders - folder) }
                        .padding(horizontal = 6.dp)
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        HarnessButton(
            if (editingTeamId != null) vm.t("set.updateTeam") else vm.t("set.saveTeam"),
            tokens, primary = true,
            enabled = teamName.isNotBlank() && selected.value.isNotEmpty(),
            onClick = {
                vm.saveTeam(teamName, selected.value.toList(), pendingFolders, editingTeamId)
                editingTeamId = null
                teamName = ""; selected.value = setOf(); onPendingFolders(emptyList())
            }
        )
        if (editingTeamId != null) {
            Spacer(Modifier.height(8.dp))
            HarnessButton(
                vm.t("set.cancel"), tokens,
                onClick = {
                    editingTeamId = null
                    teamName = ""; selected.value = setOf(); onPendingFolders(emptyList())
                },
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (state.data.teams.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Divider(tokens)
        }
        state.data.teams.forEach { team ->
            val folderCount = team.folders?.foldersCount() ?: 0
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(team.name, color = tokens.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "${team.agentIds.idsCount()} agents" +
                            if (folderCount > 0) " · $folderCount ${vm.t("set.foldersCount")}" else "",
                        color = tokens.text3, fontSize = 11.sp
                    )
                }
                Text(
                    vm.t("set.edit"),
                    color = tokens.accent, fontSize = 12.sp,
                    modifier = Modifier
                        .clickable {
                            editingTeamId = team.id
                            teamName = team.name
                            selected.value = teamIds(team.agentIds)
                            onPendingFolders(teamFolders(team.folders))
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
                Text(
                    vm.t("set.addFolder"),
                    color = tokens.accent, fontSize = 12.sp,
                    modifier = Modifier
                        .clickable { onPickFolder(team.id) }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
                Text(
                    vm.t("set.delete"),
                    color = tokens.danger, fontSize = 12.sp,
                    modifier = Modifier
                        .clickable { vm.deleteTeam(team.id) }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun AgentsCard(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    var showForm by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var instructions by remember { mutableStateOf("") }

    HarnessCard(tokens) {
        SectionHeader(vm.t("set.agents"), tokens)
        Caption(vm.t("set.agentsSub"), tokens)
        Spacer(Modifier.height(12.dp))

        if (!showForm) {
            HarnessButton(vm.t("set.createAgent"), tokens, icon = HarnessIcons.of("plus"), onClick = { showForm = true })
        } else {
            Field(name, { name = it }, vm.t("set.name"), vm)
            Spacer(Modifier.height(8.dp))
            Field(description, { description = it }, vm.t("set.description"), vm)
            Spacer(Modifier.height(8.dp))
            Field(instructions, { instructions = it }, vm.t("set.instructions"), vm, lines = 4)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HarnessButton(
                    vm.t("set.save"), tokens, primary = true,
                    enabled = name.isNotBlank() && instructions.isNotBlank(),
                    onClick = {
                        vm.saveAgent(name, description, instructions)
                        showForm = false; name = ""; description = ""; instructions = ""
                    },
                    modifier = Modifier.weight(1f)
                )
                HarnessButton(
                    vm.t("set.cancel"), tokens,
                    onClick = { showForm = false },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        val custom = state.data.agents.filter { it.custom == 1 }
        if (custom.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Divider(tokens)
        }
        custom.forEach { agent ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    HarnessIcons.of(agent.icon), contentDescription = null,
                    tint = tokens.accent, modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(agent.name, color = tokens.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(agent.description.ifEmpty { vm.t("set.noDescription") }, color = tokens.text3, fontSize = 11.sp)
                }
                Text(
                    vm.t("set.delete"),
                    color = tokens.danger, fontSize = 12.sp,
                    modifier = Modifier
                        .clickable { vm.deleteAgent(agent.id) }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    vm: AppViewModel,
    placeholder: String = "",
    password: Boolean = false,
    lines: Int = 1
) {
    val tokens = LocalTokens.current
    Column {
        Text(label, color = tokens.text2, fontSize = 11.5.sp)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            placeholder = { Text(placeholder, color = tokens.text3, fontSize = 13.sp) },
            singleLine = lines == 1,
            maxLines = lines,
            visualTransformation = if (password) {
                androidx.compose.ui.text.input.PasswordVisualTransformation()
            } else {
                androidx.compose.ui.text.input.VisualTransformation.None
            },
            shape = tokens.shape(if (tokens.material) 8.dp else 10.dp),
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
}

private fun String.idsCount(): Int = try {
    org.json.JSONArray(this).length()
} catch (_: Throwable) {
    0
}

private fun String.foldersCount(): Int = try {
    org.json.JSONArray(this).length()
} catch (_: Throwable) {
    0
}

/** Agent ids stored in a team row, for the edit form. */
private fun teamIds(raw: String): Set<String> = try {
    val array = org.json.JSONArray(raw)
    (0 until array.length()).map { array.getString(it) }.toSet()
} catch (_: Throwable) {
    emptySet()
}

/** Assigned folders stored in a team row, for the edit form. */
private fun teamFolders(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
        val array = org.json.JSONArray(raw)
        (0 until array.length()).map { array.getString(it) }
    } catch (_: Throwable) {
        emptyList()
    }
}
