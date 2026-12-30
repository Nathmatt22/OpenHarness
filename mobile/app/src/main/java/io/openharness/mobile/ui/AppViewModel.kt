package io.openharness.mobile.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.openharness.mobile.BuildConfig
import io.openharness.mobile.data.AppData
import io.openharness.mobile.data.Attachment
import io.openharness.mobile.data.AttachmentException
import io.openharness.mobile.data.AttachmentReader
import io.openharness.mobile.data.Automation
import io.openharness.mobile.data.CodeProject
import io.openharness.mobile.data.FolderListing
import io.openharness.mobile.data.HarnessDb
import io.openharness.mobile.data.Integration
import io.openharness.mobile.data.Prompts
import io.openharness.mobile.data.ProviderInput
import io.openharness.mobile.data.SecretStore
import io.openharness.mobile.data.Study
import io.openharness.mobile.data.StudyItem
import io.openharness.mobile.data.StudyKind
import io.openharness.mobile.data.StudyParseException
import io.openharness.mobile.data.Team
import io.openharness.mobile.data.VeilleScheduler
import io.openharness.mobile.net.IntegrationTarget
import io.openharness.mobile.net.Integrations
import io.openharness.mobile.net.LoopbackServer
import io.openharness.mobile.net.NativeIntegrations
import io.openharness.mobile.net.OAuth
import io.openharness.mobile.net.ProviderError
import io.openharness.mobile.net.Providers
import io.openharness.mobile.net.ToolCall
import io.openharness.mobile.net.PeerSnapshot
import io.openharness.mobile.net.RemoteClient
import io.openharness.mobile.net.UpdateInfo
import io.openharness.mobile.net.Updater
import io.openharness.mobile.net.RemoteConversation
import io.openharness.mobile.net.RemoteMessage
import io.openharness.mobile.net.RemoteServer
import io.openharness.mobile.net.RemoteSnapshot
import io.openharness.mobile.net.WireMessage
import io.openharness.mobile.util.Titles
import io.openharness.mobile.util.Continuation
import io.openharness.mobile.util.Design
import io.openharness.mobile.util.StreamPreview
import io.openharness.mobile.util.StreamThrottle
import io.openharness.mobile.util.I18n
import io.openharness.mobile.util.Lang
import io.openharness.mobile.ui.theme.ThemeStyle
import io.openharness.mobile.util.Workspace
import io.openharness.mobile.widget.WidgetStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Screen { CHAT, STUDY, CODE, TEAM, REMOTE, SETTINGS }

/** State of the LAN remote-control server (another device drives the chat). */
data class RemoteState(
    val running: Boolean = false,
    val port: Int = 8787,
    val code: String = "",
    val urls: List<String> = emptyList(),
    val clients: Int = 0,
    val turns: Int = 0,
    val lastActivity: String = "",
    val error: String = ""
)

/** State of the in-app updater (GitHub releases → APK → system installer). */
data class UpdateState(
    val version: String = BuildConfig.VERSION_NAME,
    val code: Int = BuildConfig.VERSION_CODE,
    val checking: Boolean = false,
    val checked: Boolean = false,
    val available: String = "",
    val notes: String = "",
    val size: Long = 0L,
    val downloading: Boolean = false,
    val progress: Int = 0,
    val ready: Boolean = false,
    val needsPermission: Boolean = false,
    val error: String = ""
)

/** State of a direct OAuth connection started from Settings. */
data class OAuthState(
    val connectingKind: String = "",
    val status: String = "",
    val error: String = ""
)

/** State of the in-app client: this device drives another phone's chat. */
data class PeerState(
    val address: String = "",
    val code: String = "",
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val error: String = "",
    val agent: String = "",
    val connection: String = "",
    val model: String = "",
    val busy: Boolean = false,
    val streaming: String = "",
    val conversationId: String = "",
    val conversations: List<RemoteConversation> = emptyList(),
    val messages: List<RemoteMessage> = emptyList(),
    val input: String = "",
    /** What the peer itself reports (its chat error), refreshed with the state. */
    val peerError: String = ""
) {
    /**
     * The refresh only carries the peer's own state: a pairing or send error
     * shown here must survive the next poll instead of blinking for a second.
     */
    fun apply(snapshot: PeerSnapshot): PeerState = copy(
        agent = snapshot.agent,
        connection = snapshot.connection,
        model = snapshot.model,
        busy = snapshot.busy,
        streaming = snapshot.streaming,
        conversationId = snapshot.conversationId,
        conversations = snapshot.conversations,
        messages = snapshot.messages,
        peerError = snapshot.error
    )
}

/** Study workspace: generated material, local history and staged files. */
data class StudyState(
    val attachments: List<Attachment> = emptyList(),
    val busy: Boolean = false,
    val error: String = "",
    val current: StudyItem? = null,
    val history: List<StudyItem> = emptyList()
)

data class SettingsReturn(
    val screen: Screen,
    val conversationId: String,
    val activeCodeProjectId: String,
    val teamMode: Boolean
)

data class UiState(
    val data: AppData = AppData(),
    val screen: Screen = Screen.CHAT,
    val teamMode: Boolean = false,
    val agentId: String = "",
    val conversationId: String = "",
    val messages: List<io.openharness.mobile.data.ChatMessage> = emptyList(),
    val input: String = "",
    /** Files picked for the next message (cleared once it is sent). */
    val attachments: List<Attachment> = emptyList(),
    val streaming: String = "",
    val busy: Boolean = false,
    val error: String = "",
    val notice: String = "",
    val light: Boolean = false,
    val lang: Lang = Lang.FR,
    val drawerOpen: Boolean = false,
    val theme: ThemeStyle = ThemeStyle.MATERIAL,
    val amoled: Boolean = false,
    /** Material You source colour (`#rrggbb`), empty = wallpaper / default palette. */
    val materialColor: String = "",
    // automatic model mode: pick the strongest model the API serves
    val autoModel: Boolean = false,
    val autoPicked: String = "",
    val lastModel: String = "",
    // a model picked by hand in the chat header or under the composer
    val manualModel: String = "",
    /** Provider picked in the composer (applies to the open thread or the next one). */
    val chosenConnectionId: String = "",
    val models: List<String> = emptyList(),
    val modelsLoading: Boolean = false,
    // remote control from another device
    val remote: RemoteState = RemoteState(),
    // revision sheets, quizzes, flashcards and study plans
    val study: StudyState = StudyState(),
    // this device driving another one, from inside the app
    val peer: PeerState = PeerState(),
    // in-app update
    val update: UpdateState = UpdateState(),
    // team mission
    val selectedTeamId: String = "",
    val missionTask: String = "",
    val missionRunning: Boolean = false,
    val missionDone: String = "",
    val missionEvents: List<io.openharness.mobile.data.MissionEvent> = emptyList(),
    val workspace: List<FolderListing> = emptyList(),
    // code mode: projects, creation wizard and the open project's panels
    val codeProjects: List<CodeProject> = emptyList(),
    val activeCodeProjectId: String = "",
    val codeWizardOpen: Boolean = false,
    val codeWizardStep: Int = 0,
    val codeWizardFolder: String = "",
    val codeWizardName: String = "",
    val codeError: String = "",
    val codeFiles: List<FolderListing> = emptyList(),
    val codeFilesError: String = "",
    val codeFilesOpen: Boolean = false,
    val codeTerminalOpen: Boolean = false,
    // where the user was before opening Settings (the Back button returns there)
    val settingsReturn: SettingsReturn? = null,
    // settings section shown in the content pane (chosen from the main drawer)
    val settingsSection: String = "appearance",
    // settings form feedback
    val testingId: String = "",
    val testResults: Map<String, Boolean> = emptyMap(),
    val integrationTesting: String = "",
    val oauth: OAuthState = OAuthState(),
    val ready: Boolean = false
)

/** Accepts `#rgb` / `#rrggbb` (shared `ui.materialColor` setting), returns lowercase `#rrggbb` or empty. */
internal fun normalizeMaterialColor(value: String?): String {
    val raw = value?.trim()?.removePrefix("#")?.lowercase() ?: return ""
    val full = when (raw.length) {
        3 -> raw.map { "$it$it" }.joinToString("")
        6 -> raw
        else -> return ""
    }
    return if (Regex("^[0-9a-f]{6}$").matches(full)) "#$full" else ""
}

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val db = HarnessDb(app)
    private val secrets = SecretStore()
    private val context: Context get() = getApplication<Application>()

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var chatJob: Job? = null
    private val turnGate = io.openharness.mobile.util.TurnGate()
    private var missionJob: Job? = null
    private var oauthJob: Job? = null
    private var remoteServer: RemoteServer? = null
    private var peerClient: RemoteClient? = null
    private var peerJob: Job? = null
    private var updateJob: Job? = null
    private var pendingUpdate: UpdateInfo? = null
    private var updateFile: File? = null
    private val autoCache = java.util.concurrent.ConcurrentHashMap<String, AutoPick>()

    private val langKey = "ui.language"
    private val autoKey = "chat.auto"
    private val modelKey = "chat.model"
    private val themeKey = "ui.theme"
    private val amoledKey = "ui.amoled"
    private val materialColorKey = "ui.materialColor"
    private val peerKey = "remote.address"
    private val studyHistoryKey = "study.history.v1"

    init {
        viewModelScope.launch { load() }
    }

    // ── app:init ────────────────────────────────────────────────────────────
    private suspend fun load() {
        val data = db.appData()
        val savedStudy = Study.decodeHistory(data.settings[studyHistoryKey])
        val stored = data.settings[langKey]
        val lang = when (stored) {
            "en" -> Lang.EN
            "fr" -> Lang.FR
            else -> if (java.util.Locale.getDefault().language == "fr") Lang.FR else Lang.EN
        }
        val theme = when (data.settings[themeKey]) {
            "claude" -> ThemeStyle.CLAUDE
            "gpt" -> ThemeStyle.GPT
            "harness" -> ThemeStyle.HARNESS
            "cli" -> ThemeStyle.CLI
            else -> ThemeStyle.MATERIAL
        }
        _state.update {
            it.copy(
                data = data,
                ready = true,
                lang = lang,
                theme = theme,
                amoled = data.settings[amoledKey] == "1",
                materialColor = normalizeMaterialColor(data.settings[materialColorKey]),
                autoModel = data.settings[autoKey] == "1",
                manualModel = if (it.conversationId.isNotEmpty()) it.manualModel else data.settings[modelKey].orEmpty(),
                chosenConnectionId = it.chosenConnectionId.takeIf { id -> data.connections.any { c -> c.id == id } }
                    ?: data.connections.firstOrNull()?.id ?: "",
                peer = it.peer.copy(address = data.settings[peerKey].orEmpty()),
                study = it.study.copy(history = savedStudy),
                codeProjects = db.codeProjects(),
                activeCodeProjectId = it.activeCodeProjectId.takeIf { id -> db.codeProjects().any { p -> p.id == id } } ?: "",
                // Default agent is Assistant (never Analyst); code mode forces Developer.
                agentId = it.agentId.ifEmpty {
                    (data.agents.firstOrNull { a -> a.id == "assistant" } ?: data.agents.firstOrNull())?.id ?: ""
                },
                selectedTeamId = it.selectedTeamId.ifEmpty { data.teams.firstOrNull()?.id ?: "" }
            )
        }
        VeilleScheduler.sync(context, data.automations.any { it.enabled })
        refreshWorkspace()
        // One quiet check per launch: the card in Settings is the only UI.
        checkUpdates(silent = true)
    }

    fun refresh() = viewModelScope.launch { load() }

    fun t(key: String, vars: Map<String, String> = emptyMap()): String = I18n.t(_state.value.lang, key, vars)

    fun setNotice(message: String) = _state.update { it.copy(notice = message) }
    fun clearNotice() = _state.update { it.copy(notice = "") }

    // ── code mode ──────────────────────────────────────────────────────────
    private fun activeCodeProject(): CodeProject? {
        val s = _state.value
        return s.codeProjects.firstOrNull { it.id == s.activeCodeProjectId }
    }

    /** Code home: the “Nouveau projet” button and the list of code projects. */
    fun openCodeHome() = _state.update {
        it.copy(
            screen = Screen.CODE, drawerOpen = false, error = "",
            codeWizardOpen = false, codeError = "",
            activeCodeProjectId = "", codeFiles = emptyList(), codeFilesError = "",
            codeFilesOpen = false, codeTerminalOpen = false
        )
    }

    fun openCodeWizard() = _state.update {
        it.copy(
            screen = Screen.CODE, drawerOpen = false, error = "",
            codeWizardOpen = true, codeWizardStep = 0,
            codeWizardFolder = "", codeWizardName = "", codeError = ""
        )
    }

    fun cancelCodeWizard() = _state.update {
        it.copy(codeWizardOpen = false, codeWizardStep = 0, codeWizardFolder = "", codeWizardName = "", codeError = "")
    }

    fun setCodeWizardFolder(uri: String) = _state.update {
        val display = Workspace.display(uri)
        it.copy(
            codeWizardFolder = uri,
            codeWizardStep = if (it.codeWizardStep == 0) 1 else it.codeWizardStep,
            codeWizardName = if (it.codeWizardName.isBlank() && display.isNotBlank()) display else it.codeWizardName,
            codeError = ""
        )
    }

    fun setCodeWizardName(name: String) = _state.update { it.copy(codeWizardName = name.take(80), codeError = "") }

    /** Moves between the three wizard steps; the name is required before confirming. */
    fun setCodeWizardStep(step: Int) = _state.update {
        val target = step.coerceIn(0, 2)
        if (target > it.codeWizardStep && it.codeWizardStep == 1 && it.codeWizardName.trim().isEmpty()) {
            it.copy(codeError = t("code.errorName"))
        } else {
            it.copy(codeWizardStep = target, codeError = "")
        }
    }

    fun createCodeProject() = viewModelScope.launch {
        val s = _state.value
        val name = s.codeWizardName.trim().take(80)
        if (name.isEmpty()) {
            _state.update { it.copy(codeError = t("code.errorName")) }
            return@launch
        }
        // Code mode is always driven by the Developer agent, never the previous one.
        val developer = s.data.agents.firstOrNull { it.id == "developer" }
        val agentId = developer?.id ?: s.agentId.ifEmpty { s.data.agents.firstOrNull()?.id.orEmpty() }
        if (agentId.isEmpty()) {
            _state.update { it.copy(codeError = t("code.errorAgent")) }
            return@launch
        }
        val connectionId = s.chosenConnectionId.ifEmpty { s.data.connections.firstOrNull()?.id }
        val model = if (s.autoModel) "" else s.manualModel
        val convId = db.createConversation(agentId, connectionId, name, model.ifBlank { null })
        val projectId = db.createCodeProject(name, s.codeWizardFolder, convId)
        load()
        _state.update {
            it.copy(
                screen = Screen.CODE, drawerOpen = false, conversationId = convId, messages = emptyList(),
                input = "", attachments = emptyList(), streaming = "", busy = false, error = "",
                agentId = agentId, chosenConnectionId = connectionId ?: "", manualModel = model,
                activeCodeProjectId = projectId,
                codeWizardOpen = false, codeWizardStep = 0, codeWizardFolder = "", codeWizardName = "",
                codeError = "", codeFiles = emptyList(), codeFilesError = "",
                codeFilesOpen = true, codeTerminalOpen = false
            )
        }
        refreshCodeFiles()
    }

    fun openCodeProject(id: String) = viewModelScope.launch {
        val project = _state.value.codeProjects.firstOrNull { it.id == id } ?: return@launch
        val conv = _state.value.data.conversations.firstOrNull { it.id == project.conversationId }
        val developer = _state.value.data.agents.firstOrNull { it.id == "developer" }
        val agentId = developer?.id ?: conv?.agentId ?: _state.value.agentId
        if (conv != null && developer != null && conv.agentId != developer.id) {
            db.setConversationAgent(project.conversationId, developer.id)
        }
        val connectionId = conv?.connectionId?.takeIf { id -> _state.value.data.connections.any { it.id == id } }
            ?: _state.value.chosenConnectionId.ifEmpty { _state.value.data.connections.firstOrNull()?.id }
        _state.update {
            it.copy(
                screen = Screen.CODE, teamMode = false, drawerOpen = false, error = "",
                conversationId = project.conversationId,
                messages = db.messages(project.conversationId),
                agentId = agentId,
                chosenConnectionId = connectionId ?: "", manualModel = conv?.model.orEmpty(),
                streaming = "", activeCodeProjectId = project.id,
                codeWizardOpen = false, codeError = "",
                codeFiles = emptyList(), codeFilesError = "",
                codeFilesOpen = true, codeTerminalOpen = false
            )
        }
        refreshCodeFiles()
    }

    fun deleteCodeProject(id: String) = viewModelScope.launch {
        val project = _state.value.codeProjects.firstOrNull { it.id == id } ?: return@launch
        db.deleteConversation(project.conversationId)
        if (_state.value.conversationId == project.conversationId) {
            _state.update {
                it.copy(
                    conversationId = "", messages = emptyList(), activeCodeProjectId = "",
                    codeFiles = emptyList(), codeFilesError = ""
                )
            }
        }
        load()
    }

    fun toggleCodeFiles() {
        val open = !_state.value.codeFilesOpen
        _state.update { it.copy(codeFilesOpen = open) }
        if (open) refreshCodeFiles()
    }

    fun toggleCodeTerminal() = _state.update { it.copy(codeTerminalOpen = !it.codeTerminalOpen) }

    /** Lists the chosen SAF folder (read-only). Empty folder = clear explanation in the panel. */
    fun refreshCodeFiles() = viewModelScope.launch(Dispatchers.IO) {
        val folder = activeCodeProject()?.folderUri.orEmpty()
        if (folder.isEmpty()) {
            _state.update { it.copy(codeFiles = emptyList(), codeFilesError = "") }
            return@launch
        }
        val result = runCatching { Workspace.list(context, listOf(folder)) }
        _state.update { current ->
            result.fold(
                onSuccess = { listing -> current.copy(codeFiles = listing, codeFilesError = "") },
                onFailure = { e ->
                    current.copy(
                        codeFiles = emptyList(),
                        codeFilesError = e.message?.takeIf { it.isNotBlank() } ?: t("code.filesReadOnly")
                    )
                }
            )
        }
    }

    // ── navigation ──────────────────────────────────────────────────────────
    fun openDrawer() = _state.update { it.copy(drawerOpen = true) }
    fun closeDrawer() = _state.update { it.copy(drawerOpen = false) }
    fun setDrawerOpen(open: Boolean) = _state.update { it.copy(drawerOpen = open) }
    fun toggleTheme() = _state.update { it.copy(light = !it.light) }

    /** Opens Paramètres on a given section, keeping the previous view for Back. */
    fun openSettings(section: String = "appearance") = _state.update { current ->
        val back = if (current.screen != Screen.SETTINGS) {
            SettingsReturn(current.screen, current.conversationId, current.activeCodeProjectId, current.teamMode)
        } else current.settingsReturn
        current.copy(
            settingsReturn = back,
            settingsSection = section.ifEmpty { "appearance" },
            screen = Screen.SETTINGS, drawerOpen = false, teamMode = false, error = ""
        )
    }

    fun setSettingsSection(section: String) = _state.update { it.copy(settingsSection = section) }

    fun go(screen: Screen) = _state.update { current ->
        val back = if (screen == Screen.SETTINGS && current.screen != Screen.SETTINGS) {
            SettingsReturn(current.screen, current.conversationId, current.activeCodeProjectId, current.teamMode)
        } else current.settingsReturn
        current.copy(
            settingsReturn = back,
            settingsSection = if (screen == Screen.SETTINGS) current.settingsSection.ifEmpty { "appearance" } else current.settingsSection,
            screen = screen, drawerOpen = false, teamMode = screen == Screen.TEAM, error = "",
            codeWizardOpen = if (screen == Screen.CODE) current.codeWizardOpen else false,
            codeError = "",
            // “Discuter” leaves code mode; the project stays in the list.
            activeCodeProjectId = if (screen == Screen.CHAT) "" else current.activeCodeProjectId,
            codeFiles = if (screen == Screen.CODE) current.codeFiles else emptyList(),
            codeFilesError = if (screen == Screen.CODE) current.codeFilesError else "",
            codeFilesOpen = if (screen == Screen.CODE) current.codeFilesOpen else false,
            codeTerminalOpen = if (screen == Screen.CODE) current.codeTerminalOpen else false
        )
    }

    /** Back from Settings: reopen exactly the view the user left. */
    fun backFromSettings() {
        val back = _state.value.settingsReturn
        if (back == null || _state.value.screen != Screen.SETTINGS) {
            go(Screen.CHAT)
            return
        }
        _state.update { it.copy(settingsReturn = null) }
        if (back.conversationId.isNotEmpty() && (back.screen == Screen.CHAT || back.screen == Screen.CODE)) {
            openConversation(back.conversationId)
            return
        }
        _state.update {
            it.copy(
                screen = back.screen, teamMode = back.teamMode, drawerOpen = false, error = "",
                activeCodeProjectId = back.activeCodeProjectId,
                codeWizardOpen = false, codeFiles = emptyList(), codeFilesError = ""
            )
        }
    }

    fun selectAgent(id: String) {
        _state.update {
            it.copy(
                agentId = id, teamMode = false, screen = Screen.CHAT, conversationId = "",
                messages = emptyList(), streaming = "", error = "", drawerOpen = false,
                manualModel = "", lastModel = "", autoPicked = "",
                chosenConnectionId = it.data.connections.firstOrNull()?.id ?: "",
                activeCodeProjectId = "", codeWizardOpen = false, codeFiles = emptyList(), codeFilesError = ""
            )
        }
        viewModelScope.launch { db.setSetting(modelKey, "") }
    }

    fun newChat() {
        _state.update {
            it.copy(
                teamMode = false, screen = Screen.CHAT, conversationId = "",
                messages = emptyList(), attachments = emptyList(),
                streaming = "", error = "", drawerOpen = false,
                manualModel = "", lastModel = "", autoPicked = "",
                chosenConnectionId = it.data.connections.firstOrNull()?.id ?: "",
                activeCodeProjectId = "", codeWizardOpen = false, codeFiles = emptyList(), codeFilesError = ""
            )
        }
        viewModelScope.launch { db.setSetting(modelKey, "") }
    }

    fun openConversation(id: String) = viewModelScope.launch {
        val conv = _state.value.data.conversations.firstOrNull { it.id == id }
        val project = db.codeProjectForConversation(id)
        _state.update {
            it.copy(
                screen = if (project != null) Screen.CODE else Screen.CHAT,
                teamMode = false, conversationId = id,
                streaming = "", error = "", drawerOpen = false,
                // A code project always runs on Developer; normal threads keep their agent.
                agentId = if (project != null) "developer" else conv?.agentId ?: it.agentId,
                chosenConnectionId = conv?.connectionId?.takeIf { cid -> it.data.connections.any { c -> c.id == cid } }
                    ?: it.data.connections.firstOrNull()?.id ?: "",
                manualModel = conv?.model.orEmpty(),
                lastModel = conv?.model.orEmpty(),
                messages = db.messages(id),
                activeCodeProjectId = project?.id ?: "",
                codeWizardOpen = false, codeError = "",
                codeFiles = emptyList(), codeFilesError = "",
                codeFilesOpen = project != null,
                codeTerminalOpen = false
            )
        }
        val currentConv = _state.value.data.conversations.firstOrNull { it.id == id }
        if (project != null && currentConv != null && currentConv.agentId != "developer") {
            db.setConversationAgent(id, "developer")
            load()
        }
        if (project != null) refreshCodeFiles()
    }

    fun deleteConversation(id: String) = viewModelScope.launch {
        db.deleteConversation(id)
        if (_state.value.conversationId == id) {
            _state.update {
                it.copy(
                    conversationId = "", messages = emptyList(),
                    activeCodeProjectId = "", codeFiles = emptyList(), codeFilesError = ""
                )
            }
        }
        load()
    }

    fun setInput(text: String) = _state.update { it.copy(input = text) }

    /**
     * Reads the files the system picker returned, on a background thread, and
     * adds them to the next message. Unsupported or oversized files are named
     * in the notice; the rest still go through.
     */
    fun addAttachments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val room = AttachmentReader.MAX_FILES - _state.value.attachments.size
            if (room <= 0) {
                setNotice(t("chat.attachmentLimit"))
                return@launch
            }
            val added = mutableListOf<Attachment>()
            val problems = mutableListOf<String>()
            for (uri in uris.take(room)) {
                try {
                    added += AttachmentReader.read(context, uri)
                } catch (e: AttachmentException) {
                    problems += when (e.reason) {
                        AttachmentException.Reason.TOO_LARGE ->
                            t("chat.attachmentTooLarge", mapOf("name" to e.fileName))
                        AttachmentException.Reason.UNSUPPORTED ->
                            t("chat.attachmentUnsupported", mapOf("name" to e.fileName))
                        AttachmentException.Reason.UNREADABLE ->
                            t("chat.attachmentUnreadable", mapOf("name" to e.fileName))
                    }
                } catch (_: Throwable) {
                    problems += t("chat.attachmentUnreadable")
                }
            }
            if (added.isNotEmpty()) _state.update { it.copy(attachments = it.attachments + added) }
            val notice = problems.firstOrNull()
                ?: if (uris.size > room) t("chat.attachmentLimit") else ""
            if (notice.isNotEmpty()) setNotice(notice)
        }
    }

    fun removeAttachment(index: Int) = _state.update {
        it.copy(attachments = it.attachments.filterIndexed { i, _ -> i != index })
    }

    fun clearAttachments() = _state.update { it.copy(attachments = emptyList()) }

    // ── study workspace ─────────────────────────────────────────────────────
    /** Reads picked files for the study form (same limits as chat attachments). */
    fun addStudyAttachments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val room = AttachmentReader.MAX_FILES - _state.value.study.attachments.size
            if (room <= 0) {
                _state.update { it.copy(study = it.study.copy(error = t("chat.attachmentLimit"))) }
                return@launch
            }
            val added = mutableListOf<Attachment>()
            val problems = mutableListOf<String>()
            for (uri in uris.take(room)) {
                try {
                    added += AttachmentReader.read(context, uri)
                } catch (e: AttachmentException) {
                    problems += when (e.reason) {
                        AttachmentException.Reason.TOO_LARGE ->
                            t("chat.attachmentTooLarge", mapOf("name" to e.fileName))
                        AttachmentException.Reason.UNSUPPORTED ->
                            t("chat.attachmentUnsupported", mapOf("name" to e.fileName))
                        AttachmentException.Reason.UNREADABLE ->
                            t("chat.attachmentUnreadable", mapOf("name" to e.fileName))
                    }
                } catch (_: Throwable) {
                    problems += t("chat.attachmentUnreadable")
                }
            }
            val notice = problems.firstOrNull()
                ?: if (uris.size > room) t("chat.attachmentLimit") else ""
            _state.update {
                it.copy(
                    study = it.study.copy(
                        attachments = if (added.isNotEmpty()) it.study.attachments + added else it.study.attachments,
                        error = notice
                    )
                )
            }
        }
    }

    fun removeStudyAttachment(index: Int) = _state.update {
        it.copy(study = it.study.copy(attachments = it.study.attachments.filterIndexed { i, _ -> i != index }))
    }

    fun clearStudyAttachments() = _state.update {
        it.copy(study = it.study.copy(attachments = emptyList()))
    }

    fun openStudyItem(item: StudyItem) = _state.update {
        it.copy(study = it.study.copy(current = item, error = "", attachments = emptyList()))
    }

    fun deleteStudyItem(id: String) = viewModelScope.launch {
        val updated = _state.value.study.history.filterNot { it.id == id }
        runCatching { db.setSetting(studyHistoryKey, Study.encodeHistory(updated)) }
        _state.update { current ->
            val cleared = current.study.current?.id == id
            current.copy(
                study = current.study.copy(
                    history = updated,
                    current = if (cleared) null else current.study.current
                )
            )
        }
    }

    /**
     * Real generation: the configured provider answers the strict JSON prompt,
     * the answer is normalised by Study, then the material joins the local
     * history (last 20, persisted in the settings table).
     */
    fun generateStudy(
        kind: StudyKind,
        topic: String,
        level: String = "",
        count: Int? = null,
        days: Int? = null,
        notes: String = "",
        connectionId: String? = null
    ) = viewModelScope.launch {
        val s = _state.value
        val cleanTopic = topic.trim().take(600)
        if (cleanTopic.isEmpty() || s.study.busy) return@launch
        val connection = connectionId?.let { id -> s.data.connections.firstOrNull { it.id == id } }
            ?: s.data.connections.firstOrNull()
        if (connection == null) {
            _state.update { it.copy(study = it.study.copy(error = t("study.noConnection"))) }
            return@launch
        }
        val files = s.study.attachments
        _state.update { it.copy(study = it.study.copy(busy = true, error = "")) }
        try {
            val provider = providerForTurn(connection.id, connection.model)
            val langCode = if (s.lang == Lang.EN) "en" else "fr"
            val prompt = Study.buildPrompt(
                kind = kind,
                topic = cleanTopic,
                level = Study.normalizeLevel(level),
                count = count ?: 10,
                days = days ?: 7,
                notes = notes,
                lang = langCode
            )
            val raw = Providers.complete(
                provider,
                listOf(
                    WireMessage("system", prompt.system),
                    WireMessage("user", prompt.user, files)
                ),
                maxTokens = 8192
            )
            val material = Study.parseResponse(kind, raw)
            val item = StudyItem(
                id = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID().toString().take(6)}",
                createdAt = java.time.Instant.now().toString(),
                topic = cleanTopic,
                level = Study.normalizeLevel(level),
                model = provider.model,
                material = material
            )
            val history = (listOf(item) + _state.value.study.history).take(Study.HISTORY_LIMIT)
            runCatching { db.setSetting(studyHistoryKey, Study.encodeHistory(history)) }
            _state.update {
                it.copy(study = it.study.copy(busy = false, error = "", current = item, history = history))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val message = if (e is StudyParseException) {
                t(e.messageKey)
            } else {
                e.message?.takeIf { it.isNotBlank() } ?: t("study.errorJson")
            }
            _state.update { it.copy(study = it.study.copy(busy = false, error = message)) }
        }
    }

    fun setLang(lang: Lang) = viewModelScope.launch {
        _state.update { it.copy(lang = lang) }
        db.setSetting(langKey, if (lang == Lang.FR) "fr" else "en")
    }

    fun setTheme(style: ThemeStyle) = viewModelScope.launch {
        _state.update { it.copy(theme = style) }
        val stored = when (style) {
            ThemeStyle.CLAUDE -> "claude"
            ThemeStyle.GPT -> "gpt"
            ThemeStyle.HARNESS -> "harness"
            ThemeStyle.MATERIAL -> "material"
            ThemeStyle.CLI -> "cli"
        }
        db.setSetting(themeKey, stored)
    }

    /** AMOLED switch, mirroring the desktop preference (`ui.amoled`). */
    fun setAmoled(enabled: Boolean) = viewModelScope.launch {
        _state.update { it.copy(amoled = enabled) }
        db.setSetting(amoledKey, if (enabled) "1" else "0")
    }

    /** Material You source colour (`ui.materialColor`, shared with desktop). Empty = wallpaper. */
    fun setMaterialColor(hex: String) = viewModelScope.launch {
        val clean = normalizeMaterialColor(hex)
        _state.update { it.copy(materialColor = clean) }
        db.setSetting(materialColorKey, clean)
    }

    // ── connections ─────────────────────────────────────────────────────────
    private fun providerFor(id: String?, modelOverride: String? = null): ProviderInput {
        val row = id?.takeIf { it.isNotBlank() }?.let { db.connection(it) }
            ?: db.firstConnectionId()?.let { db.connection(it) }
        if (row == null) throw ProviderError("Choisissez une connexion API dans les paramètres.")
        val secret = db.connectionSecret(row.id)
        val apiKey = if (secret.isNullOrEmpty()) "" else try {
            secrets.decrypt(secret)
        } catch (_: Throwable) {
            ""
        }
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() } ?: row.model
        return ProviderInput(row.type, row.baseUrl, apiKey, model)
    }

    private data class AutoPick(val model: String, val at: Long)

    /**
     * “Automatic” mode: ask the configured API which models it serves, then
     * pick the strongest general-purpose chat model (Providers.pickModel).
     * Cached per connection for ten minutes; falls back to the configured
     * Model ID whenever the listing is unavailable.
     */
    private suspend fun providerForTurn(connectionId: String?, modelOverride: String? = null): ProviderInput {
        val base = providerFor(connectionId)
        if (!_state.value.autoModel) {
            // The thread's own model wins, then the composer choice, then the provider default.
            val manual = modelOverride?.trim()?.takeIf { it.isNotEmpty() } ?: _state.value.manualModel
            return if (manual.isNotEmpty()) base.copy(model = manual) else base
        }
        val key = connectionId ?: db.firstConnectionId() ?: return base
        val cached = autoCache[key]
        val now = System.currentTimeMillis()
        if (cached != null && now - cached.at < AUTO_MODEL_TTL_MS) return base.copy(model = cached.model)
        val candidates = try {
            Providers.listModels(base)
        } catch (_: Throwable) {
            emptyList()
        }
        val picked = Providers.pickModel(candidates, base.model) ?: return base
        autoCache[key] = AutoPick(picked, now)
        _state.update { it.copy(autoPicked = picked) }
        return base.copy(model = picked)
    }

    fun toggleAutoModel() = viewModelScope.launch {
        val enabled = !_state.value.autoModel
        if (enabled && _state.value.data.connections.isEmpty()) {
            _state.update { it.copy(error = t("chat.noConnectionBanner")) }
            return@launch
        }
        _state.update { it.copy(autoModel = enabled, autoPicked = "", error = "") }
        db.setSetting(autoKey, if (enabled) "1" else "0")
        if (!enabled && _state.value.manualModel.isNotEmpty()) {
            _state.update { it.copy(lastModel = it.manualModel) }
        }
        if (!enabled) return@launch
        try {
            val chosenId = _state.value.chosenConnectionId.ifEmpty { _state.value.data.connections.firstOrNull()?.id }
            val provider = providerForTurn(chosenId)
            _state.update { it.copy(autoPicked = provider.model, lastModel = provider.model) }
        } catch (e: Throwable) {
            _state.update { it.copy(error = e.message ?: "Sélection automatique impossible.") }
        }
    }

    /** Model ids the active connection serves, for the chat model menus. */
    fun loadModels() = viewModelScope.launch {
        val connection = _state.value.data.connections.firstOrNull { it.id == _state.value.chosenConnectionId }
            ?: _state.value.data.connections.firstOrNull()
        if (connection == null) {
            _state.update { it.copy(error = t("chat.noConnectionBanner")) }
            return@launch
        }
        _state.update { it.copy(modelsLoading = true) }
        try {
            val list = Providers.listModels(providerFor(connection.id))
            _state.update { it.copy(models = list.distinct().sorted(), modelsLoading = false) }
        } catch (e: Throwable) {
            _state.update { it.copy(modelsLoading = false, models = emptyList(), error = e.message ?: "" ) }
        }
    }

    /** Pick the provider and model from the chat composer (applies to this thread at once). */
    fun selectConnectionModel(connectionId: String, model: String) = viewModelScope.launch {
        val connection = _state.value.data.connections.firstOrNull { it.id == connectionId } ?: return@launch
        val picked = model.trim().takeIf { it.isNotEmpty() } ?: connection.modelList().firstOrNull().orEmpty()
        _state.update {
            it.copy(
                chosenConnectionId = connection.id,
                manualModel = picked, autoModel = false, autoPicked = "", lastModel = picked, error = ""
            )
        }
        if (picked.isNotEmpty()) {
            db.setSetting(modelKey, picked)
            db.setSetting(autoKey, "0")
        }
        val convId = _state.value.conversationId
        if (convId.isNotEmpty()) db.setConversationModel(convId, connection.id, picked.takeIf { it.isNotEmpty() })
        setNotice(t("chat.modelSelected", mapOf("model" to (picked.ifEmpty { connection.name }))))
    }

    /** Pick a model by hand on the current provider; leaves Auto mode. */
    fun selectModel(model: String) = viewModelScope.launch {
        val id = model.trim()
        if (id.isEmpty()) return@launch
        val connection = _state.value.chosenConnectionId.ifEmpty { _state.value.data.connections.firstOrNull()?.id.orEmpty() }
        if (connection.isNotEmpty()) selectConnectionModel(connection, id)
    }

    fun saveConnection(
        name: String,
        type: String,
        baseUrl: String,
        model: String,
        apiKey: String,
        id: String? = null,
        models: List<String> = listOf(model)
    ) = viewModelScope.launch {
        try {
            require(name.isNotBlank()) { "Le nom de la connexion est requis." }
            val cleanModels = ArrayList<String>()
            val primary = model.trim()
            if (primary.isNotEmpty()) cleanModels.add(primary)
            models.forEach { raw -> val m = raw.trim(); if (m.isNotEmpty() && m !in cleanModels) cleanModels.add(m) }
            require(cleanModels.isNotEmpty()) { "Le Model ID est requis." }
            require(type in listOf("claude", "openai", "custom")) { "Type de fournisseur inconnu." }
            if (type == "custom") {
                require(baseUrl.trim().matches(Regex("^https?://.+"))) { "Base URL HTTP(S) requise pour une API personnalisée." }
            }
            val secret = if (apiKey.isNotBlank()) {
                require(secrets.isAvailable()) { "Chiffrement keystore indisponible." }
                secrets.encrypt(apiKey)
            } else ""
            val cleanBase = if (type == "custom") baseUrl.trim() else ""
            val key = db.saveConnection(name.trim(), type, cleanBase, primary, secret, id, cleanModels)
            load()
            _state.update { it.copy(chosenConnectionId = key) }
            setNotice(t("set.savedConnection"))
        } catch (e: Throwable) {
            setNotice(e.message ?: "Erreur")
        }
    }

    fun deleteConnection(id: String) = viewModelScope.launch {
        db.deleteConnection(id)
        load()
    }

    // ── integrations ────────────────────────────────────────────────────────
    private fun targetOf(item: Integration): IntegrationTarget {
        val stored = db.integrationSecret(item.id).orEmpty()
        val secret = if (stored.isEmpty()) "" else runCatching { secrets.decrypt(stored) }.getOrDefault("")
        return IntegrationTarget(item, secret) { fresh ->
            runCatching { db.updateIntegrationSecret(item.id, secrets.encrypt(fresh)) }
        }
    }

    private fun integrationTargets(): List<IntegrationTarget> =
        _state.value.data.integrations.filter { it.enabled }.map(::targetOf)

    fun saveIntegration(name: String, kind: String, primary: String, secret: String) =
        viewModelScope.launch {
            try {
                require(name.isNotBlank()) { t("set.integrationNameRequired") }
                require(kind in Integrations.kinds) { "Type d’intégration inconnu." }
                if (kind == Integrations.GITHUB) require(primary.contains("/")) { t("set.githubRepoHint") }
                if (kind == Integrations.GMAIL) require(primary.contains("@")) { t("set.gmailAddressHint") }
                if (kind == Integrations.MCP) require(primary.startsWith("http")) { t("set.mcpUrlHint") }
                val config = when (kind) {
                    Integrations.GITHUB -> JSONObject().put("repo", primary.trim())
                    Integrations.GMAIL -> JSONObject().put("email", primary.trim())
                    Integrations.MCP -> JSONObject().put("url", primary.trim())
                    else -> JSONObject()
                }
                val clean = if (kind == Integrations.GMAIL) secret.replace(" ", "") else secret.trim()
                val sealed = if (clean.isBlank()) "" else {
                    require(secrets.isAvailable()) { "Chiffrement keystore indisponible." }
                    secrets.encrypt(clean)
                }
                db.saveIntegration(name.trim(), kind, config.toString(), sealed)
                load()
                setNotice(t("set.integrationSaved"))
            } catch (e: Throwable) {
                setNotice(e.message ?: "Erreur")
            }
        }

    fun deleteIntegration(id: String) = viewModelScope.launch {
        db.deleteIntegration(id)
        load()
    }

    fun toggleIntegration(id: String, enabled: Boolean) = viewModelScope.launch {
        db.setIntegrationEnabled(id, enabled)
        load()
    }

    fun testIntegration(id: String) = viewModelScope.launch {
        _state.update { it.copy(integrationTesting = id, notice = "") }
        try {
            val item = _state.value.data.integrations.firstOrNull { it.id == id }
                ?: error("Intégration introuvable.")
            val target = targetOf(item)
            val ref = Integrations.slug(item.name)
            val result = when (item.kind) {
                Integrations.GITHUB -> Integrations.call(
                    listOf(target), "$ref.notifications", JSONObject().put("all", false)
                )
                Integrations.STACK -> Integrations.call(
                    listOf(target), "$ref.search", JSONObject().put("q", "kotlin").put("limit", 1)
                )
                Integrations.GMAIL -> Integrations.call(
                    listOf(target), "$ref.inbox", JSONObject().put("count", 1)
                )
                Integrations.GOOGLE_CALENDAR -> Integrations.call(
                    listOf(target), "$ref.list_events", JSONObject().put("days", 1).put("count", 1)
                )
                Integrations.GOOGLE_GMAIL -> Integrations.call(
                    listOf(target), "$ref.inbox", JSONObject().put("count", 1)
                )
                Integrations.MCP -> Integrations.catalogue(listOf(target))
                    .joinToString { it.name }
                    .ifBlank { error("Aucun outil MCP exposé.") }
                else -> error("Type d’intégration inconnu.")
            }
            if (result.startsWith("Échec") || result.startsWith("Erreur")) error(result)
            setNotice("✓ " + t("set.integrationOk"))
        } catch (e: Throwable) {
            setNotice(e.message?.take(300) ?: "Échec")
        } finally {
            _state.update { it.copy(integrationTesting = "") }
        }
    }

    // ── native OAuth integrations (Google Calendar, Gmail) ──────────────────
    private fun defaultNativeName(kind: String): String {
        val fr = _state.value.lang == Lang.FR
        return when (kind) {
            NativeIntegrations.GOOGLE_CALENDAR -> if (fr) "Google Agenda" else "Google Calendar"
            NativeIntegrations.GOOGLE_GMAIL -> "Gmail Google"
            else -> kind
        }
    }

    /**
     * Starts the browser OAuth flow with PKCE, waits for the loopback callback,
     * exchanges the code and stores the sealed tokens on this device.
     */
    fun connectNative(kind: String, clientId: String, clientSecret: String) {
        val provider = NativeIntegrations.provider(kind) ?: return
        oauthJob?.cancel()
        oauthJob = viewModelScope.launch {
            _state.update { it.copy(oauth = OAuthState(connectingKind = kind, status = t("oauth.waiting")), notice = "") }
            var server: LoopbackServer? = null
            try {
                val id = clientId.trim()
                val secretIn = clientSecret.trim()
                require(id.isNotEmpty()) { t("oauth.clientIdRequired") }
                if (provider.requiresClientSecret) require(secretIn.isNotEmpty()) { t("oauth.clientSecretRequired") }
                require(secrets.isAvailable()) { t("oauth.deviceKey") }
                val loopback = LoopbackServer.start()
                server = loopback
                val verifier = OAuth.newVerifier()
                val state = OAuth.newState()
                val redirect = OAuth.redirectUri(loopback.port)
                val url = OAuth.buildAuthUrl(
                    provider.authorizeEndpoint, id, redirect, provider.scopes, state, OAuth.challenge(verifier)
                )
                withContext(Dispatchers.Main) {
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (_: Throwable) {
                        error(t("oauth.noBrowser"))
                    }
                }
                val callback = loopback.await(300_000L, t("oauth.timeout"))
                if (callback.error.isNotBlank()) {
                    error(t("oauth.errorPrefix") + " " + OAuth.describeOAuthError(callback.error, callback.errorDescription))
                }
                if (callback.state != state) error(t("oauth.invalidState"))
                val code = callback.code.ifBlank { error(t("oauth.invalidState")) }
                val tokens = OAuth.exchangeCode(
                    provider.tokenEndpoint, id, secretIn, code, redirect, verifier
                )
                val email = OAuth.fetchEmail(tokens.accessToken, provider.userInfoEndpoint)
                val stored = OAuth.encodeStoredOAuth(
                    io.openharness.mobile.net.StoredOAuth(
                        clientSecret = secretIn,
                        accessToken = tokens.accessToken,
                        refreshToken = tokens.refreshToken,
                        expiresAt = tokens.expiresAt,
                        scope = tokens.scope,
                        tokenType = tokens.tokenType
                    )
                )
                val sealed = secrets.encrypt(stored)
                val config = JSONObject().put("clientId", id).put("email", email)
                val existing = _state.value.data.integrations.firstOrNull { it.kind == kind }
                val name = existing?.name?.ifBlank { null } ?: defaultNativeName(kind)
                if (existing != null) {
                    db.saveIntegration(name, kind, config.toString(), sealed, existing.id)
                } else {
                    db.saveIntegration(name, kind, config.toString(), sealed)
                }
                load()
                _state.update { it.copy(oauth = OAuthState()) }
                val account = email.ifBlank { t("oauth.accountFallback") }
                setNotice("✓ " + t("oauth.connected", mapOf("account" to account)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val message = e.message?.take(400) ?: t("oauth.failed")
                _state.update { it.copy(oauth = OAuthState(error = message)) }
                setNotice(message)
            } finally {
                server?.close()
            }
        }
    }

    fun cancelOAuth() {
        oauthJob?.cancel()
        oauthJob = null
        _state.update { it.copy(oauth = OAuthState(), notice = t("oauth.cancelled")) }
    }

    fun clearOAuthError() = _state.update { it.copy(oauth = it.oauth.copy(error = "")) }

    fun disconnectNative(id: String) = viewModelScope.launch {
        try {
            val item = _state.value.data.integrations.firstOrNull { it.id == id }
            if (item != null) {
                val target = targetOf(item)
                val stored = runCatching { OAuth.parseStoredOAuth(target.secret) }.getOrNull()
                if (stored != null) {
                    listOf(stored.refreshToken, stored.accessToken)
                        .filter { it.isNotBlank() }
                        .forEach { token -> runCatching { OAuth.revoke(token) } }
                }
                db.deleteIntegration(id)
                load()
            }
            _state.update { it.copy(oauth = OAuthState()) }
            setNotice(t("oauth.disconnected"))
        } catch (e: Throwable) {
            setNotice(e.message?.take(300) ?: t("oauth.failed"))
        }
    }

    // ── 24/7 automations ────────────────────────────────────────────────────
    fun saveAutomation(name: String, agentId: String, prompt: String, minutes: Int) =
        viewModelScope.launch {
            try {
                require(name.isNotBlank()) { t("set.automationNameRequired") }
                require(prompt.isNotBlank()) { t("set.automationPromptRequired") }
                val agent = agentId.ifEmpty { _state.value.data.agents.firstOrNull()?.id.orEmpty() }
                require(agent.isNotEmpty()) { t("set.automationAgentRequired") }
                db.saveAutomation(name.trim(), agent, prompt.trim(), minutes)
                load()
                scheduleVeille()
                setNotice(t("set.automationSaved"))
            } catch (e: Throwable) {
                setNotice(e.message ?: "Erreur")
            }
        }

    fun deleteAutomation(id: String) = viewModelScope.launch {
        db.deleteAutomation(id)
        load()
        scheduleVeille()
    }

    fun toggleAutomation(id: String, enabled: Boolean) = viewModelScope.launch {
        db.setAutomationEnabled(id, enabled)
        load()
        scheduleVeille()
    }

    fun runAutomationNow() = viewModelScope.launch {
        VeilleScheduler.runNow(context)
        setNotice(t("set.automationQueued"))
    }

    fun refreshAutomations() = viewModelScope.launch { load() }

    private fun scheduleVeille() {
        VeilleScheduler.sync(context, db.automations().any { it.enabled })
    }

    fun testConnection(payload: TestPayload) = viewModelScope.launch {
        _state.update { it.copy(testingId = payload.key, notice = "") }
        try {
            val provider = if (payload.id != null) providerFor(payload.id, payload.model) else ProviderInput(
                payload.type, payload.baseUrl, payload.apiKey, payload.model
            )
            Providers.test(provider)
            _state.update { it.copy(testResults = it.testResults + (payload.key to true)) }
        } catch (e: Throwable) {
            _state.update {
                it.copy(testResults = it.testResults + (payload.key to false), notice = e.message ?: "Échec")
            }
        } finally {
            _state.update { it.copy(testingId = "") }
        }
    }

    data class TestPayload(
        val key: String,
        val id: String? = null,
        val type: String = "claude",
        val baseUrl: String = "",
        val apiKey: String = "",
        val model: String = ""
    )

    // ── agents ──────────────────────────────────────────────────────────────
    fun saveAgent(name: String, description: String, instructions: String) = viewModelScope.launch {
        try {
            require(name.isNotBlank()) { "Le nom de l’agent est requis." }
            require(instructions.isNotBlank()) { "Les instructions système sont requises." }
            db.saveAgent(name.trim(), description, instructions, "sparkles")
            load()
            setNotice(t("set.savedAgent"))
        } catch (e: Throwable) {
            setNotice(e.message ?: "Erreur")
        }
    }

    fun deleteAgent(id: String) = viewModelScope.launch {
        db.deleteCustomAgent(id)
        load()
    }

    // ── chat ────────────────────────────────────────────────────────────────
    fun send() {
        val s = _state.value
        val files = s.attachments
        var content = s.input.trim()
        if ((content.isEmpty() && files.isEmpty()) || s.busy) return
        // Attachment-only message: keep a readable line in the history.
        if (content.isEmpty()) content = t("chat.attachmentOnly")
        val agentId = s.agentId.ifEmpty { s.data.agents.firstOrNull()?.id ?: return }
        if (!turnGate.tryEnter()) return
        _state.update { it.copy(input = "", attachments = emptyList(), error = "") }
        chatJob = viewModelScope.launch {
            try { runTurn(content, agentId, files) } finally { turnGate.leave() }
        }
    }

    /**
     * One real chat turn, shared by the phone and the remote web client so both
     * devices drive the very same conversation: the message is persisted, the
     * answer streamed into the UI, and the conversation list refreshed.
     */
    /**
     * Name a new thread from its first exchange with the model itself. Runs
     * after the answer is visible; failures fall back to a clean local title.
     */
    private suspend fun autoTitle(convId: String, userContent: String, answer: String, provider: ProviderInput) {
        val raw = runCatching {
            Providers.complete(
                provider,
                listOf(
                    WireMessage(
                        "system",
                        "Tu nommes les conversations d’une application de chat. À partir du premier message et de la réponse, donne un titre court et parlant de 2 à 5 mots, dans la langue du message de l’utilisateur. Réponds uniquement par ce titre : pas de guillemets, pas d’emoji, pas de ponctuation finale, pas de préfixe « Titre : »."
                    ),
                    WireMessage(
                        "user",
                        "Message de l’utilisateur : ${userContent.take(900)}\n\nRéponse de l’assistant : ${answer.take(600)}\n\nTitre :"
                    )
                ),
                maxTokens = 128
            )
        }.getOrDefault("")
        val title = Titles.clean(raw).ifEmpty { Titles.fallback(userContent) }
        if (title.isEmpty()) return
        runCatching { db.renameConversation(convId, title) }
    }

    private suspend fun runTurn(
        content: String,
        agentId: String,
        attachments: List<Attachment> = emptyList()
    ): String {
        val current = _state.value
        var convId = current.conversationId
        val created = convId.isEmpty()
        val defaultTitle = t("side.newChat")
        val title = if (attachments.isNotEmpty() && content == t("chat.attachmentOnly")) {
            attachments.first().name
        } else {
            content
        }
        val chosenAtStart = current.chosenConnectionId.ifEmpty { current.data.connections.firstOrNull()?.id }
        val modelAtStart = if (current.autoModel) "" else current.manualModel
        if (created) {
            convId = db.createConversation(
                agentId,
                chosenAtStart,
                defaultTitle,
                modelAtStart.takeIf { it.isNotBlank() }
            )
        }
        db.saveMessage(convId, "user", content, attachments)
        val firstMessage = created || current.messages.isEmpty()
        _state.update {
            it.copy(
                conversationId = convId,
                input = "",
                error = "",
                busy = true,
                streaming = "",
                messages = it.messages + io.openharness.mobile.data.ChatMessage("u", "user", content, attachments)
            )
        }

        val streamed = StringBuilder()
        // Code mode: the project linked to this conversation and its read-only folder.
        val codeProject = db.codeProjectForConversation(convId)
        // Code mode always uses the Developer agent, even for an older project thread.
        val agent = if (codeProject != null) {
            db.agent("developer") ?: db.agent(agentId) ?: return ""
        } else {
            db.agent(agentId) ?: return ""
        }
        val codeFolders = codeProject?.folderUri?.takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList()
        var titleProvider: ProviderInput? = null
        try {
            val conversation = _state.value.data.conversations.firstOrNull { it.id == convId }
            // The composer's choice wins over the cached conversation row.
            val chosen = chosenAtStart?.takeIf { id -> _state.value.data.connections.any { it.id == id } }
                ?: conversation?.connectionId?.takeIf { id -> _state.value.data.connections.any { it.id == id } }
            val threadModel = modelAtStart.takeIf { it.isNotBlank() } ?: conversation?.model?.takeIf { it.isNotBlank() }
            val provider = providerForTurn(chosen, threadModel)
            titleProvider = provider
            _state.update { it.copy(lastModel = provider.model) }

            // Enabled integrations (GitHub, Gmail, Stack Overflow, MCP) become
            // MTOOL calls the agent can make, up to three rounds per message.
            val targets = integrationTargets()
            val tools = try {
                Integrations.catalogue(targets)
            } catch (_: Throwable) {
                emptyList()
            }
            val widgetRule = Prompts.widgetGuide(
                androidVersion = Build.VERSION.RELEASE ?: "",
                sdkInt = Build.VERSION.SDK_INT,
                locale = java.util.Locale.getDefault().toLanguageTag(),
                is24Hour = android.text.format.DateFormat.is24HourFormat(context),
                installedNames = WidgetStore.installed(context).map { it.name }
            )
            // A design request must never end as a web page: add the priority
            // design rule and retry once if the model answers with HTML/SVG.
            val widgetRequest = Regex("\\bwidget\\b", RegexOption.IGNORE_CASE).containsMatchIn(content)
            val designRequest = !widgetRequest && Design.isDesignRequest(content)
            val codeContext = if (codeProject == null) "" else buildString {
                append("Mode code — projet « ${codeProject.name} ». ")
                if (codeFolders.isEmpty()) {
                    append("Aucun dossier local n’est sélectionné : réponds avec des extraits de code dans la conversation. ")
                    append("Les commandes et la modification de fichiers ne sont pas disponibles sur mobile.")
                } else {
                    val listing = runCatching { Workspace.list(context, codeFolders) }.getOrNull()
                    if (listing != null) {
                        append("\nFichiers du dossier du projet (lecture seule) :\n")
                        append(listing.joinToString("\n") { l ->
                            l.folder + " : " + l.entries.joinToString(", ") { e -> if (e.isFolder) e.name + "/" else e.name }
                        })
                    }
                    append("\nSi un fichier listé est utile, réponds avec une ligne \"READ: nom-du-fichier\" pour en obtenir le contenu. ")
                    append("L’écriture de fichiers et les commandes ne sont pas disponibles sur mobile : propose les modifications sous forme de code dans la réponse. ")
                    append("Relis ton code avant de répondre (imports, types, cas limites) et indique clairement que l’exécution n’a pas pu être testée sur mobile.")
                }
            }
            val codeGuide = if (agent.id == "developer" || codeProject != null) Prompts.codeGuide else ""
            val system = listOf(
                agent.instructions, Prompts.responseStyle, codeGuide,
                if (designRequest) Prompts.designTurnRule else "",
                widgetRule, Integrations.promptSection(tools), codeContext
            ).filter { it.isNotBlank() }.joinToString("\n\n")
            val history = db.messages(convId).map { WireMessage(it.role, it.content, it.attachments) }
            val messages = mutableListOf(WireMessage("system", system))
            messages += history

            var finishReason = ""
            val throttle = StreamThrottle()
            fun showStreaming(text: String = streamed.toString()) {
                _state.update {
                    it.copy(streaming = StreamPreview.visible(text))
                }
            }
            suspend fun pump(extra: List<WireMessage> = emptyList(), base: String? = null): String {
                val reply = StringBuilder()
                finishReason = ""
                throttle.reset()
                Providers.stream(
                    provider, messages + extra, maxTokens = 8192,
                    onFinish = { reason -> finishReason = reason }
                ).collect { delta ->
                    reply.append(delta)
                    if (base == null) streamed.append(delta)
                    // Coalesce tokens: the UI relayouts at most every 60 ms instead
                    // of on every token, which kept the main thread busy on long code.
                    if (throttle.shouldEmit(System.nanoTime())) {
                        if (base == null) showStreaming()
                        else showStreaming(Continuation.merge(base, reply.toString()))
                    }
                }
                // Flush the last tokens that arrived inside the throttle window.
                if (base == null) showStreaming()
                else showStreaming(Continuation.merge(base, reply.toString()))
                return reply.toString()
            }
            // A cut answer (token limit) or an unclosed code fence is continued
            // transparently so long code or pages stay complete. The continuation
            // is merged safely: exact overlap is trimmed, a restarted document
            // (second <!DOCTYPE html>, reopened block) is rejected instead of being
            // mixed with the original text.
            suspend fun answerWithContinuation(): String {
                var full = pump()
                var continuation = 0
                while (continuation < 5 && ToolCall.parse(full) == null &&
                    Continuation.shouldContinue(finishReason, full)
                ) {
                    continuation += 1
                    val next = pump(
                        listOf(
                            WireMessage("assistant", full),
                            WireMessage("user", Continuation.PROMPT)
                        ),
                        base = full
                    )
                    if (next.isEmpty()) break
                    val merged = Continuation.merge(full, next)
                    if (merged == full) {
                        // Restart or empty suffix: keep the clean original answer.
                        showStreaming()
                        break
                    }
                    full = merged
                    streamed.setLength(0)
                    streamed.append(full)
                    showStreaming()
                }
                return full
            }

            var toolRounds = 0
            var designRetried = false
            var answer = ""
            while (true) {
                val lastReply = answerWithContinuation()
                val call = ToolCall.parse(lastReply)
                if (call != null && toolRounds < 2) {
                    toolRounds += 1
                    messages += WireMessage("assistant", lastReply)
                    messages += WireMessage(
                        "user",
                        "MTOOL_RESULT ${call.first} :\n" + Integrations.call(targets, call.first, call.second)
                    )
                    continue
                }
                answer = if (toolRounds > 0) ToolCall.strip(lastReply) else lastReply
                if (designRequest && !designRetried && Design.needsDesignCorrection(answer)) {
                    designRetried = true
                    messages += WireMessage("assistant", lastReply)
                    messages += WireMessage("user", Prompts.designCorrectionPrompt)
                    streamed.setLength(0)
                    _state.update { it.copy(streaming = "") }
                    continue
                }
                break
            }
            // Code mode: up to four rounds of READ: requests on the project folder,
            // enough to inspect several existing files before writing code.
            if (codeProject != null && codeFolders.isNotEmpty()) {
                var readRound = 0
                while (readRound < 4) {
                    val matches = Workspace.parseReadRequests(answer)
                    if (matches.isEmpty()) break
                    readRound += 1
                    val results = matches.map { name ->
                        try {
                            "Contenu de $name :\n" + Workspace.read(context, codeFolders, name)
                        } catch (e: Throwable) {
                            "Lecture de $name impossible : ${e.message}"
                        }
                    }
                    messages += WireMessage("assistant", answer)
                    messages += WireMessage(
                        "user",
                        "Résultats de lecture (lecture seule, dossier du projet) :\n" + results.joinToString("\n\n")
                    )
                    streamed.setLength(0)
                    _state.update { it.copy(streaming = "") }
                    // The code written after reading files must also be continued
                    // when the provider cuts it at the token limit.
                    answer = answerWithContinuation()
                }
            }
            answer = Workspace.stripReadRequests(answer)
            db.saveMessage(convId, "assistant", answer)
            // Normal threads get an AI title from the first exchange; code
            // projects keep their chosen project name.
            if (firstMessage && codeProject == null) {
                viewModelScope.launch {
                    runCatching { autoTitle(convId, title, answer, provider) }
                    load()
                }
            }
        } catch (e: CancellationException) {
            if (streamed.isNotEmpty()) db.saveMessage(convId, "assistant", ToolCall.strip(streamed.toString()))
            throw e
        } catch (e: Throwable) {
            _state.update { it.copy(error = e.message ?: "Erreur inconnue") }
        } finally {
            // A storage read must never take the app down: keep what is shown.
            val finished = runCatching { db.messages(convId) }.getOrDefault(_state.value.messages)
            _state.update { it.copy(busy = false, streaming = "", messages = finished) }
            load()
        }
        return streamed.toString()
    }

    fun stopChat() {
        chatJob?.cancel()
        _state.update { it.copy(busy = false, streaming = "") }
    }

    // ── remote control (another device drives this conversation) ────────────
    fun startRemote() = viewModelScope.launch(Dispatchers.IO) {
        if (remoteServer != null) return@launch
        val code = (100_000..999_999).random().toString()
        val server = RemoteServer(
            port = RemoteServer.DEFAULT_PORT,
            code = code,
            lang = if (_state.value.lang == Lang.FR) "fr" else "en",
            snapshot = ::remoteSnapshot,
            onSend = ::sendFromRemote,
            onStop = { stopChat() },
            onNew = ::newChatFromRemote,
            onOpen = ::openFromRemote,
            onTouch = { clients, turns, activity ->
                _state.update {
                    it.copy(remote = it.remote.copy(clients = clients, turns = turns, lastActivity = activity))
                }
            }
        )
        val error = server.start(viewModelScope)
        if (error != null) {
            _state.update { it.copy(remote = it.remote.copy(running = false, error = error)) }
            return@launch
        }
        remoteServer = server
        _state.update {
            it.copy(
                remote = it.remote.copy(
                    running = true,
                    code = code,
                    port = RemoteServer.DEFAULT_PORT,
                    urls = RemoteServer.localUrls(RemoteServer.DEFAULT_PORT),
                    clients = 0,
                    turns = 0,
                    lastActivity = "",
                    error = ""
                )
            )
        }
    }

    fun stopRemote() = viewModelScope.launch {
        val server = remoteServer
        remoteServer = null
        server?.stop()
        _state.update {
            it.copy(
                remote = it.remote.copy(
                    running = false, code = "", urls = emptyList(), clients = 0, lastActivity = "", error = ""
                )
            )
        }
    }

    /** New pairing code: the previous one stops working immediately. */
    fun restartRemote() = viewModelScope.launch {
        val server = remoteServer
        remoteServer = null
        server?.stop()
        _state.update { it.copy(remote = it.remote.copy(running = false, code = "")) }
        startRemote()
    }

    private fun sendFromRemote(message: String): String? {
        val s = _state.value
        if (s.busy) return t("remote.busy")
        if (s.data.connections.isEmpty()) return t("remote.noConnection")
        val agentId = s.agentId.ifEmpty { s.data.agents.firstOrNull()?.id ?: return t("remote.noAgent") }
        val text = message.trim()
        if (text.isEmpty()) return t("remote.emptyMessage")
        if (!turnGate.tryEnter()) return t("remote.busy")
        chatJob = viewModelScope.launch {
            try { runTurn(text, agentId) } finally { turnGate.leave() }
        }
        return null
    }

    private fun newChatFromRemote(): String? {
        if (_state.value.busy) return t("remote.busy")
        newChat()
        return null
    }

    private fun openFromRemote(id: String): String? {
        if (_state.value.busy) return t("remote.busy")
        if (_state.value.data.conversations.none { it.id == id }) return t("remote.notFound")
        openConversation(id)
        return null
    }

    private fun remoteSnapshot(): RemoteSnapshot {
        val s = _state.value
        val conv = s.data.conversations.firstOrNull { it.id == s.conversationId }
        val connection = s.data.connections.firstOrNull {
            it.id == (conv?.connectionId ?: s.data.connections.firstOrNull()?.id)
        }
        val model = when {
            s.autoModel && s.autoPicked.isNotEmpty() -> s.autoPicked
            s.lastModel.isNotEmpty() -> s.lastModel
            else -> connection?.model ?: ""
        }
        return RemoteSnapshot(
            agent = s.data.agents.firstOrNull { it.id == s.agentId }?.name ?: "OpenHarness",
            connection = connection?.name ?: "",
            model = model,
            autoModel = s.autoModel,
            busy = s.busy,
            streaming = s.streaming,
            conversationId = s.conversationId,
            conversations = s.data.conversations.take(40).map {
                RemoteConversation(it.id, it.title.ifEmpty { t("side.newChat") })
            },
            messages = s.messages.filter { it.content.isNotEmpty() }.takeLast(120).map {
                RemoteMessage(it.role, it.content)
            },
            error = s.error
        )
    }

    // ── in-app updates ──────────────────────────────────────────────────────
    /** Asks this repository's latest release; silent checks never surface errors. */
    fun checkUpdates(silent: Boolean = false) {
        if (_state.value.update.checking) return
        updateJob?.cancel()
        _state.update { it.copy(update = it.update.copy(checking = true, error = "")) }
        updateJob = viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { Updater.latest(BuildConfig.VERSION_NAME) }
            val info = result.getOrNull()
            pendingUpdate = info
            if (info == null) updateFile = null
            _state.update { state ->
                when {
                    info != null -> state.copy(
                        update = state.update.copy(
                            checking = false, checked = true, available = info.version,
                            notes = info.notes.take(1200), size = info.size,
                            progress = 0, ready = false, needsPermission = false, error = ""
                        )
                    )
                    result.isFailure && !silent -> state.copy(
                        update = state.update.copy(
                            checking = false, checked = true,
                            error = t("set.updateFailed", mapOf("error" to messageOf(result.exceptionOrNull())))
                        )
                    )
                    else -> state.copy(
                        update = state.update.copy(
                            checking = false, checked = true, available = "", notes = "",
                            size = 0L, progress = 0, ready = false, error = ""
                        )
                    )
                }
            }
        }
    }

    fun downloadUpdate() = viewModelScope.launch(Dispatchers.IO) {
        val info = pendingUpdate ?: return@launch
        if (_state.value.update.downloading) return@launch
        _state.update {
            it.copy(update = it.update.copy(downloading = true, progress = 0, ready = false, error = ""))
        }
        val result = runCatching {
            Updater.download(context, info) { percent ->
                _state.update { it.copy(update = it.update.copy(progress = percent)) }
            }
        }
        val file = result.getOrNull()
        updateFile = file
        _state.update { state ->
            state.copy(
                update = state.update.copy(
                    downloading = false,
                    ready = file != null,
                    progress = if (file != null) 100 else state.update.progress,
                    error = if (file == null) {
                        t("set.updateFailed", mapOf("error" to messageOf(result.exceptionOrNull())))
                    } else {
                        ""
                    }
                )
            )
        }
    }

    /** Hands the APK to the system installer, asking for the app-install toggle first. */
    fun installUpdate() {
        val file = updateFile
        if (file == null || !file.exists()) {
            _state.update { it.copy(update = it.update.copy(ready = false, error = t("set.updateMissing"))) }
            return
        }
        // Installing an APK with another package name would add a second app
        // next to this one (a debug build updating to the release package).
        val apkPackage = Updater.apkPackage(context, file)
        if (apkPackage != null && apkPackage != context.packageName) {
            _state.update {
                it.copy(
                    update = it.update.copy(
                        error = t(
                            "set.updateWrongApp",
                            mapOf("current" to context.packageName, "apk" to apkPackage)
                        )
                    )
                )
            }
            return
        }
        if (!Updater.canInstall(context)) {
            _state.update {
                it.copy(update = it.update.copy(needsPermission = true, error = t("set.updateAllowInstall")))
            }
            Updater.openInstallSettings(context)
            return
        }
        val opened = runCatching { Updater.install(context, file) }
        if (opened.isFailure) {
            _state.update {
                it.copy(update = it.update.copy(error = messageOf(opened.exceptionOrNull())))
            }
        }
    }

    // ── in-app remote client: this device drives another one ────────────────
    fun setPeerAddress(value: String) = _state.update {
        it.copy(peer = it.peer.copy(address = value, error = ""))
    }

    fun setPeerCode(value: String) = _state.update {
        it.copy(peer = it.peer.copy(code = value.filter { char -> char.isDigit() }.take(6), error = ""))
    }

    fun setPeerInput(value: String) = _state.update { it.copy(peer = it.peer.copy(input = value)) }

    /** Pairs with the phone showing the same 6-digit code; no browser involved. */
    fun connectPeer() = viewModelScope.launch(Dispatchers.IO) {
        val s = _state.value
        if (s.peer.connecting || s.peer.connected) return@launch
        val target = RemoteClient.parseTarget(s.peer.address)
        if (target == null) {
            _state.update { it.copy(peer = it.peer.copy(error = t("remote.peerBadAddress"))) }
            return@launch
        }
        if (s.peer.code.length != 6) {
            _state.update { it.copy(peer = it.peer.copy(error = t("remote.peerBadCode"))) }
            return@launch
        }
        _state.update { it.copy(peer = it.peer.copy(connecting = true, error = "")) }
        val client = RemoteClient(target.first, target.second, s.peer.code)
        val opened = runCatching { client.state() }
        val snapshot = opened.getOrNull()
        if (snapshot == null) {
            _state.update {
                it.copy(
                    peer = it.peer.copy(
                        connecting = false,
                        connected = false,
                        error = messageOf(opened.exceptionOrNull()).ifEmpty { t("remote.peerOffline") }
                    )
                )
            }
            return@launch
        }
        peerClient = client
        db.setSetting(peerKey, s.peer.address.trim())
        // The code stays inside the client only: it is never kept in the form.
        _state.update {
            it.copy(
                peer = it.peer.apply(snapshot).copy(
                    connecting = false, connected = true, code = "", error = ""
                )
            )
        }
        startPeerPolling(client)
    }

    private fun startPeerPolling(client: RemoteClient) {
        peerJob?.cancel()
        peerJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive && peerClient === client) {
                delay(PEER_POLL_MS)
                val result = runCatching { client.state() }
                val snapshot = result.getOrNull()
                if (snapshot == null) {
                    peerClient = null
                    peerJob = null
                    _state.update {
                        it.copy(
                            peer = it.peer.copy(
                                connected = false,
                                connecting = false,
                                busy = false,
                                error = messageOf(result.exceptionOrNull()).ifEmpty { t("remote.peerOffline") }
                            )
                        )
                    }
                    return@launch
                }
                _state.update { it.copy(peer = it.peer.apply(snapshot)) }
            }
        }
    }

    fun peerSend() {
        val text = _state.value.peer.input.trim()
        if (text.isEmpty()) return
        _state.update { it.copy(peer = it.peer.copy(input = "", busy = true, error = "")) }
        viewModelScope.launch(Dispatchers.IO) {
            val client = peerClient ?: return@launch
            val result = runCatching { client.send(text) }
            val error = messageOf(result.exceptionOrNull())
                .ifEmpty { result.getOrNull()?.error.orEmpty() }
            _state.update { state ->
                state.copy(
                    peer = state.peer.copy(
                        busy = if (error.isEmpty()) state.peer.busy else false,
                        error = error
                    )
                )
            }
        }
    }

    fun peerStop() = peerAction { client -> client.stop() }

    fun peerNewChat() = peerAction { client -> client.newChat() }

    fun peerOpen(id: String) = peerAction { client -> client.open(id) }

    private fun peerAction(block: (RemoteClient) -> PeerSnapshot) = viewModelScope.launch(Dispatchers.IO) {
        val client = peerClient ?: return@launch
        val result = runCatching { block(client) }
        val snapshot = result.getOrNull()
        _state.update {
            if (snapshot == null) {
                it.copy(
                    peer = it.peer.copy(
                        busy = false, error = messageOf(result.exceptionOrNull()).ifEmpty { t("remote.peerOffline") }
                    )
                )
            } else {
                it.copy(peer = it.peer.apply(snapshot).copy(error = ""))
            }
        }
    }

    fun disconnectPeer() {
        peerJob?.cancel()
        peerJob = null
        peerClient = null
        _state.update {
            it.copy(
                peer = it.peer.copy(
                    connected = false, connecting = false, busy = false, streaming = "",
                    messages = emptyList(), conversations = emptyList(), conversationId = "",
                    error = "", peerError = ""
                )
            )
        }
    }

    private fun messageOf(error: Throwable?): String =
        error?.message?.trim().orEmpty()

    // ── teams ───────────────────────────────────────────────────────────────
    fun saveTeam(name: String, agentIds: List<String>, folders: List<String>, id: String? = null) =
        viewModelScope.launch {
            try {
                require(name.isNotBlank()) { "Le nom de l’équipe est requis." }
                require(agentIds.isNotEmpty()) { "Sélectionnez au moins un agent." }
                db.saveTeam(name.trim(), agentIds, folders.distinct(), id)
                load()
                setNotice(t("set.savedTeam"))
            } catch (e: Throwable) {
                setNotice(e.message ?: "Erreur")
            }
        }

    fun deleteTeam(id: String) = viewModelScope.launch {
        db.deleteTeam(id)
        load()
    }

    /** Called with a SAF tree URI the user granted. Persisted as team folder. */
    fun addFolderToTeam(teamId: String?, uri: String) = viewModelScope.launch {
        val existing = teamId?.let { db.team(it) }
        val folders = (existing?.folders?.let(::parseFolders) ?: emptyList()).toMutableList()
        if (!folders.contains(uri)) folders.add(uri)
        db.saveTeam(
            existing?.name ?: "Équipe",
            existing?.agentIds?.let(::parseIds) ?: _state.value.data.agents.take(1).map { it.id },
            folders,
            teamId
        )
        load()
        setNotice(t("set.savedFolder"))
    }

    fun removeFolderFromTeam(teamId: String, uri: String) = viewModelScope.launch {
        val team = db.team(teamId) ?: return@launch
        val folders = parseFolders(team.folders).filter { it != uri }
        db.saveTeam(team.name, parseIds(team.agentIds), folders, teamId)
        load()
    }

    fun selectTeam(id: String) {
        _state.update { it.copy(selectedTeamId = id) }
        refreshWorkspace()
    }

    fun setMissionTask(text: String) = _state.update { it.copy(missionTask = text) }

    fun refreshWorkspace() = viewModelScope.launch {
        val teamId = _state.value.selectedTeamId.ifEmpty { _state.value.data.teams.firstOrNull()?.id ?: "" }
        if (teamId.isEmpty()) {
            _state.update { it.copy(workspace = emptyList()) }
            return@launch
        }
        val team = db.team(teamId)
        val folders = parseFolders(team?.folders)
        if (folders.isEmpty()) {
            _state.update { it.copy(workspace = emptyList()) }
            return@launch
        }
        val listing = try {
            Workspace.list(context, folders)
        } catch (_: Throwable) {
            emptyList()
        }
        _state.update { it.copy(workspace = listing) }
    }

    fun stopMission() {
        missionJob?.cancel()
        _state.update { it.copy(missionRunning = false) }
    }

    /**
     * Sequential delegation: each team agent is really invoked, in order, with
     * the previous results folded into the next prompt. Real provider calls
     * only — nothing is mocked. Assigned folders are read through the SAF
     * grants, one READ round per turn, exactly like the desktop orchestrator.
     */
    fun startMission() {
        val s = _state.value
        val teamId = s.selectedTeamId.ifEmpty { s.data.teams.firstOrNull()?.id ?: "" }
        val task = s.missionTask.trim()
        if (teamId.isEmpty() || task.isEmpty() || s.missionRunning) return
        val team: Team = db.team(teamId) ?: return
        val ids = parseIds(team.agentIds)
        if (ids.isEmpty()) {
            _state.update { it.copy(error = "L’équipe est vide.") }
            return
        }
        val folders = parseFolders(team.folders)

        val missionId = db.startMission(teamId, task)
        _state.update {
            it.copy(missionRunning = true, missionDone = "", missionEvents = emptyList(), error = "")
        }

        missionJob = viewModelScope.launch {
            val record = { agentId: String, text: String ->
                db.recordEvent(missionId, agentId, text)
                _state.update { current ->
                    current.copy(
                        missionEvents = current.missionEvents +
                            io.openharness.mobile.data.MissionEvent(missionId, agentId, text)
                    )
                }
            }

            var workspaceContext = ""
            if (folders.isNotEmpty()) {
                workspaceContext = try {
                    val listing = Workspace.list(context, folders)
                    "\n\nDossiers assignés à l’équipe (lecture seule) :\n" + listing.joinToString("\n") { l ->
                        "${l.folder} → " + (l.entries.map { e -> e.name }.joinToString(", ").ifEmpty { "(vide)" })
                    }
                } catch (e: Throwable) {
                    if (!Workspace.isPolicy(e)) throw e
                    "\n\nDossiers assignés illisibles : ${e.message}"
                }
            }

            var context = "Mission: $task"
            try {
                for (agentId in ids) {
                    val agent = db.agent(agentId) ?: continue
                    record(agent.id, "${agent.name} démarre son analyse.")

                    val conv = db.createConversation(agent.id, null, "Mission — ${task.take(40)}")
                    db.saveMessage(
                        conv, "user",
                        "Mission globale: $task\n\nContexte et résultats des agents précédents:\n$context" +
                            (if (workspaceContext.isNotEmpty())
                                "\n$workspaceContext\n\nSi un fichier listé est utile, répondez avec une ligne \"READ: nom-du-fichier\" pour en obtenir le contenu."
                            else "")
                    )

                    val result = runAgentTurn(conv, agent.instructions, folders)
                    context += "\n\n${agent.name}: $result"
                    record(agent.id, result)
                }
                db.finishMission(missionId, "completed", context)
                _state.update { it.copy(missionRunning = false, missionDone = "completed") }
            } catch (e: CancellationException) {
                db.finishMission(missionId, "cancelled", context)
                _state.update { it.copy(missionRunning = false, missionDone = "cancelled") }
                throw e
            } catch (e: Throwable) {
                db.finishMission(missionId, "failed", context)
                _state.update { it.copy(missionRunning = false, error = e.message ?: "Échec de la mission.") }
            }
        }
    }

    /** Up to three rounds, one real file read per round. */
    private suspend fun runAgentTurn(conversationId: String, instructions: String, folders: List<String>): String {
        var content = ""
        var round = 0
        while (round < 3) {
            round += 1
            val provider = providerFor(db.firstConnectionId())
            val history = db.messages(conversationId).map { WireMessage(it.role, it.content) }
            content = ""
            Providers.stream(provider, listOf(WireMessage("system", instructions)) + history).collect { delta ->
                content += delta
            }
            db.saveMessage(conversationId, "assistant", content)
            val matches = Workspace.parseReadRequests(content)
            if (matches.isEmpty() || round >= 3) return content
            val results = matches.map { name ->
                try {
                    "Contenu de $name :\n" + Workspace.read(context, folders, name)
                } catch (e: Throwable) {
                    "Lecture de $name impossible : ${e.message}"
                }
            }
            db.saveMessage(
                conversationId, "user",
                "Résultats de lecture (lecture seule, dossiers assignés) :\n${results.joinToString("\n\n")}"
            )
        }
        return content
    }

    private fun parseIds(raw: String): List<String> = try {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { arr.getString(it) }
    } catch (_: Throwable) {
        emptyList()
    }

    private fun parseFolders(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun agentName(id: String): String =
        _state.value.data.agents.firstOrNull { it.id == id }?.name ?: t("team.orchestrator")

    override fun onCleared() {
        remoteServer?.stop()
        remoteServer = null
        peerJob?.cancel()
        peerJob = null
        peerClient = null
        updateJob?.cancel()
        updateJob = null
        super.onCleared()
    }

    private companion object {
        const val AUTO_MODEL_TTL_MS = 10 * 60 * 1000L
        const val PEER_POLL_MS = 1_200L
    }
}
