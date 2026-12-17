package io.openharness.mobile.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openharness.mobile.data.Study
import io.openharness.mobile.data.StudyFlashcards
import io.openharness.mobile.data.StudyItem
import io.openharness.mobile.data.StudyKind
import io.openharness.mobile.data.StudyPlan
import io.openharness.mobile.data.StudyQuiz
import io.openharness.mobile.data.StudySheet
import io.openharness.mobile.ui.theme.LocalTokens
import io.openharness.mobile.ui.theme.Tokens
import io.openharness.mobile.util.Lang
import kotlinx.coroutines.delay

private data class StudyExample(
    val kind: StudyKind,
    val labelKey: String,
    val topicKey: String,
    val count: Int? = null,
    val days: Int? = null
)

private val STUDY_LEVELS = listOf(
    "" to "study.levelAny",
    "6ème" to "study.level6eme",
    "5ème" to "study.level5eme",
    "4ème" to "study.level4eme",
    "3ème" to "study.level3eme",
    "2nde" to "study.level2nde",
    "1ère" to "study.level1ere",
    "Terminale" to "study.levelTerminale",
    "Licence" to "study.levelLicence",
    "Master" to "study.levelMaster",
    "Concours ou examen" to "study.levelConcours"
)

/** Old broad levels kept readable when a saved history item uses them. */
private fun legacyLevelKey(level: String): String? = when (level.lowercase()) {
    "collège", "college", "middle school" -> "study.levelCollege"
    "lycée", "lycee", "high school" -> "study.levelLycee"
    else -> null
}

private val STUDY_EXAMPLES = listOf(
    StudyExample(StudyKind.SHEET, "study.example1Label", "study.example1Topic"),
    StudyExample(StudyKind.QUIZ, "study.example2Label", "study.example2Topic", count = 10),
    StudyExample(StudyKind.FLASHCARDS, "study.example3Label", "study.example3Topic", count = 10),
    StudyExample(StudyKind.PLAN, "study.example4Label", "study.example4Topic", days = 7)
)

private fun kindIcon(kind: StudyKind): String = when (kind) {
    StudyKind.SHEET -> "study"
    StudyKind.QUIZ -> "quiz"
    StudyKind.FLASHCARDS -> "cards"
    StudyKind.PLAN -> "plan"
}

private fun kindLabelKey(kind: StudyKind): String = when (kind) {
    StudyKind.SHEET -> "study.kindSheet"
    StudyKind.QUIZ -> "study.kindQuiz"
    StudyKind.FLASHCARDS -> "study.kindFlashcards"
    StudyKind.PLAN -> "study.kindPlan"
}

private fun kindHintKey(kind: StudyKind): String = when (kind) {
    StudyKind.SHEET -> "study.kindSheetHint"
    StudyKind.QUIZ -> "study.kindQuizHint"
    StudyKind.FLASHCARDS -> "study.kindFlashcardsHint"
    StudyKind.PLAN -> "study.kindPlanHint"
}

private fun kindActionKey(kind: StudyKind): String = when (kind) {
    StudyKind.SHEET -> "study.generateSheet"
    StudyKind.QUIZ -> "study.generateQuiz"
    StudyKind.FLASHCARDS -> "study.generateFlashcards"
    StudyKind.PLAN -> "study.generatePlan"
}

/**
 * Study workspace for Android: the same four materials as the desktop build.
 * Sheets, quizzes, flashcards and plans are generated by the configured
 * provider; the last 20 stay in the local history.
 */
@Composable
fun StudyScreen(state: UiState, vm: AppViewModel) {
    val tokens = LocalTokens.current
    val scroll = rememberScrollState()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val lang = if (state.lang == Lang.EN) "en" else "fr"

    var kind by rememberSaveable { mutableStateOf(StudyKind.SHEET) }
    var topic by rememberSaveable { mutableStateOf("") }
    var level by rememberSaveable { mutableStateOf("") }
    var count by rememberSaveable { mutableStateOf(10) }
    var days by rememberSaveable { mutableStateOf(7) }
    var notes by rememberSaveable { mutableStateOf("") }
    var connectionId by rememberSaveable { mutableStateOf("") }
    var copiedId by remember { mutableStateOf<String?>(null) }
    var resultY by remember { mutableStateOf(0) }
    var lastAutoScroll by remember { mutableStateOf("") }

    val connections = state.data.connections
    val activeConnectionId = connectionId.takeIf { id -> connections.any { it.id == id } }
        ?: connections.firstOrNull()?.id.orEmpty()
    val busy = state.study.busy
    val current = state.study.current

    LaunchedEffect(copiedId) {
        if (copiedId != null) {
            delay(1800)
            copiedId = null
        }
    }

    // On a phone the result sits below the form: bring it into view once a
    // generation starts and when a material is opened or received.
    LaunchedEffect(busy, current?.id) {
        val token = if (busy) "busy" else current?.id.orEmpty()
        if (token.isNotEmpty() && token != lastAutoScroll) {
            lastAutoScroll = token
            delay(140)
            scroll.animateScrollTo(resultY.coerceIn(0, scroll.maxValue))
        }
    }

    val levelOptions = buildList {
        STUDY_LEVELS.forEach { (value, key) -> add(value to vm.t(key)) }
        if (level.isNotEmpty() && STUDY_LEVELS.none { it.first == level }) {
            val key = legacyLevelKey(level)
            add(level to if (key != null) vm.t(key) else level)
        }
    }
    val countOptions = remember { listOf(5, 10, 15, 20).map { it.toString() to it.toString() } }
    val dayOptions = listOf(3, 5, 7, 14, 21).map {
        it.toString() to vm.t("study.daysValue", mapOf("count" to it.toString()))
    }
    val connectionOptions = connections.map { it.id to "${it.name} · ${it.model}" }

    Column(
        Modifier
            .fillMaxSize()
            .background(tokens.bg)
            .verticalScroll(scroll)
            .padding(horizontal = 14.dp)
            .padding(top = 14.dp, bottom = 28.dp)
    ) {
        PageTitle(vm.t("study.pageTitle"), tokens)
        Spacer(Modifier.height(4.dp))
        Text(vm.t("study.pageSub"), color = tokens.text2, fontSize = 12.5.sp, lineHeight = 18.sp)
        Spacer(Modifier.height(14.dp))

        // ── form ────────────────────────────────────────────────────────────
        HarnessCard(tokens) {
            Text(
                vm.t("study.formEyebrow").uppercase(),
                color = tokens.text3, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp
            )
            Spacer(Modifier.height(4.dp))
            Text(
                vm.t("study.formTitle"),
                color = tokens.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                fontFamily = if (tokens.serifTitles) FontFamily.Serif else FontFamily.Default
            )
            Spacer(Modifier.height(10.dp))

            KindRow(listOf(StudyKind.SHEET, StudyKind.QUIZ), kind, tokens, vm) { kind = it }
            Spacer(Modifier.height(8.dp))
            KindRow(listOf(StudyKind.FLASHCARDS, StudyKind.PLAN), kind, tokens, vm) { kind = it }

            Spacer(Modifier.height(12.dp))
            FieldLabel(vm.t("study.topic"), tokens)
            Spacer(Modifier.height(5.dp))
            OutlinedTextField(
                value = topic,
                onValueChange = { topic = it.take(600) },
                placeholder = { Text(vm.t("study.topicPlaceholder"), color = tokens.text3, fontSize = 13.sp) },
                maxLines = 4,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
                colors = studyFieldColors(tokens)
            )

            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StudyDropdown(
                    label = vm.t("study.level"),
                    selected = level,
                    options = levelOptions,
                    onSelect = { level = it },
                    tokens = tokens,
                    modifier = Modifier.weight(1f)
                )
                when (kind) {
                    StudyKind.PLAN -> StudyDropdown(
                        label = vm.t("study.days"),
                        selected = days.toString(),
                        options = dayOptions,
                        onSelect = { days = it.toIntOrNull() ?: 7 },
                        tokens = tokens,
                        modifier = Modifier.weight(1f)
                    )
                    StudyKind.QUIZ, StudyKind.FLASHCARDS -> StudyDropdown(
                        label = if (kind == StudyKind.QUIZ) vm.t("study.count") else vm.t("study.cardsCount"),
                        selected = count.toString(),
                        options = countOptions,
                        onSelect = { count = it.toIntOrNull() ?: 10 },
                        tokens = tokens,
                        modifier = Modifier.weight(1f)
                    )
                    StudyKind.SHEET -> Unit
                }
            }

            Spacer(Modifier.height(10.dp))
            FieldLabel(vm.t("study.notes"), tokens)
            Spacer(Modifier.height(5.dp))
            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it.take(30_000) },
                placeholder = { Text(vm.t("study.notesPlaceholder"), color = tokens.text3, fontSize = 13.sp) },
                maxLines = 6,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
                colors = studyFieldColors(tokens)
            )

            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                AttachButton(
                    vm, tokens,
                    label = vm.t("study.attachments"),
                    onPicked = vm::addStudyAttachments
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    vm.t("study.attachmentsHint"),
                    color = tokens.text3, fontSize = 10.5.sp, lineHeight = 14.sp,
                    modifier = Modifier.weight(1f)
                )
            }
            if (state.study.attachments.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                AttachmentChips(state.study.attachments, tokens) { index -> vm.removeStudyAttachment(index) }
            }

            Spacer(Modifier.height(10.dp))
            if (connections.isNotEmpty()) {
                StudyDropdown(
                    label = vm.t("study.connection"),
                    selected = activeConnectionId,
                    options = connectionOptions,
                    onSelect = { connectionId = it },
                    tokens = tokens,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(tokens.danger.copy(alpha = 0.10f))
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            HarnessIcons.of("shield"), contentDescription = null,
                            tint = tokens.danger, modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            vm.t("study.noConnection"),
                            color = tokens.danger, fontSize = 12.sp, lineHeight = 17.sp
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    HarnessButton(
                        vm.t("study.openSettings"), tokens,
                        onClick = { vm.go(Screen.SETTINGS) }
                    )
                }
            }

            if (state.study.error.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(tokens.danger.copy(alpha = 0.12f))
                        .padding(11.dp)
                ) {
                    Text(state.study.error, color = tokens.danger, fontSize = 12.sp, lineHeight = 17.sp)
                }
            }

            Spacer(Modifier.height(12.dp))
            HarnessButton(
                label = if (busy) vm.t("study.generating") else vm.t(kindActionKey(kind)),
                tokens = tokens,
                icon = HarnessIcons.of(if (busy) "sparkles" else kindIcon(kind)),
                primary = true,
                enabled = topic.isNotBlank() && !busy && activeConnectionId.isNotEmpty(),
                onClick = {
                    vm.generateStudy(
                        kind = kind,
                        topic = topic,
                        level = level,
                        count = if (kind == StudyKind.QUIZ || kind == StudyKind.FLASHCARDS) count else null,
                        days = if (kind == StudyKind.PLAN) days else null,
                        notes = notes,
                        connectionId = activeConnectionId
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(Modifier.height(14.dp))

        // ── result ──────────────────────────────────────────────────────────
        Column(
            Modifier
                .fillMaxWidth()
                .onGloballyPositioned { resultY = it.positionInParent().y.toInt() }
        ) {
            when {
                busy -> LoadingCard(tokens, vm, kind)
                current != null -> {
                    val item = current
                    key(item.id) {
                        ResultCard(
                            item = item,
                            vm = vm,
                            tokens = tokens,
                            lang = lang,
                            copied = copiedId == item.id,
                            onCopy = {
                                clipboard.setText(AnnotatedString(Study.toMarkdown(item.material, lang)))
                                copiedId = item.id
                            },
                            onExport = {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, item.material.title)
                                    putExtra(Intent.EXTRA_TEXT, Study.toMarkdown(item.material, lang))
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(share, vm.t("study.export")))
                                }
                            },
                            onQuiz = {
                                val quizTopic = item.topic.ifBlank { item.material.title }
                                kind = StudyKind.QUIZ
                                topic = quizTopic
                                level = Study.normalizeLevel(item.level)
                                vm.generateStudy(
                                    kind = StudyKind.QUIZ,
                                    topic = quizTopic,
                                    level = Study.normalizeLevel(item.level),
                                    count = 10,
                                    notes = notes,
                                    connectionId = activeConnectionId
                                )
                            }
                        )
                    }
                }
                else -> EmptyStudy(tokens, vm) { example ->
                    kind = example.kind
                    topic = vm.t(example.topicKey)
                    example.count?.let { count = it }
                    example.days?.let { days = it }
                    level = ""
                    notes = ""
                    vm.clearStudyAttachments()
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        // ── history ─────────────────────────────────────────────────────────
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(vm.t("study.history"), tokens, Modifier.weight(1f))
            if (state.study.history.isNotEmpty()) {
                Text(
                    state.study.history.size.toString(),
                    color = tokens.text3, fontSize = 10.sp, fontFamily = FontFamily.Monospace
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        if (state.study.history.isEmpty()) {
            Text(vm.t("study.noHistory"), color = tokens.text3, fontSize = 12.sp)
        } else {
            state.study.history.forEach { item ->
                val active = state.study.current?.id == item.id
                StudyHistoryRow(item, active, lang, tokens, vm) {
                    kind = item.material.kind
                    topic = item.topic.ifBlank { item.material.title }
                    level = Study.normalizeLevel(item.level)
                    notes = ""
                    copiedId = null
                    vm.openStudyItem(item)
                }
            }
        }
    }
}

@Composable
private fun studyFieldColors(tokens: Tokens): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = tokens.surface2,
    unfocusedContainerColor = tokens.surface2,
    focusedBorderColor = tokens.accent,
    unfocusedBorderColor = tokens.line,
    focusedTextColor = tokens.text,
    unfocusedTextColor = tokens.text,
    cursorColor = tokens.accent
)

@Composable
private fun FieldLabel(text: String, tokens: Tokens) {
    Text(text, color = tokens.text2, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
}

@Composable
private fun KindRow(
    items: List<StudyKind>,
    selected: StudyKind,
    tokens: Tokens,
    vm: AppViewModel,
    onSelect: (StudyKind) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items.forEach { item ->
            KindCard(item, item == selected, tokens, vm, Modifier.weight(1f).fillMaxHeight()) {
                onSelect(item)
            }
        }
    }
}

@Composable
private fun KindCard(
    kind: StudyKind,
    selected: Boolean,
    tokens: Tokens,
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .clip(shape)
            .background(if (selected) tokens.accentSoft else tokens.surface2)
            .border(1.dp, if (selected) tokens.accent else tokens.line, shape)
            .clickable { onClick() }
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) tokens.accent.copy(alpha = 0.18f) else tokens.surface3),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    HarnessIcons.of(kindIcon(kind)), contentDescription = null,
                    tint = if (selected) tokens.accent else tokens.text2,
                    modifier = Modifier.size(14.dp)
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                vm.t(kindLabelKey(kind)),
                color = if (selected) tokens.text else tokens.text2,
                fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                lineHeight = 15.sp, maxLines = 2, modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(vm.t(kindHintKey(kind)), color = tokens.text3, fontSize = 10.sp, lineHeight = 13.5.sp)
    }
}

@Composable
private fun StudyDropdown(
    label: String,
    selected: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
    tokens: Tokens,
    modifier: Modifier = Modifier
) {
    var open by remember { mutableStateOf(false) }
    val display = options.firstOrNull { it.first == selected }?.second ?: options.firstOrNull()?.second.orEmpty()
    Column(modifier) {
        FieldLabel(label, tokens)
        Spacer(Modifier.height(5.dp))
        Box {
            val shape = RoundedCornerShape(10.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(tokens.surface2)
                    .border(1.dp, tokens.line, shape)
                    .clickable { open = true }
                    .padding(horizontal = 11.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    display, color = tokens.text, fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                Icon(
                    HarnessIcons.of("chevron"), contentDescription = null,
                    tint = tokens.text3, modifier = Modifier.size(16.dp)
                )
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (id, text) ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text,
                                color = if (id == selected) tokens.accent else tokens.text,
                                fontSize = 13.5.sp
                            )
                        },
                        onClick = {
                            open = false
                            onSelect(id)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun LoadingCard(tokens: Tokens, vm: AppViewModel, kind: StudyKind) {
    HarnessCard(tokens) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier.size(52.dp).clip(CircleShape).background(tokens.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    HarnessIcons.of(kindIcon(kind)), contentDescription = null,
                    tint = tokens.accent, modifier = Modifier.size(24.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(vm.t("study.generating"), color = tokens.text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(5.dp))
            Text(
                vm.t("study.generatingHint"),
                color = tokens.text3, fontSize = 12.sp, lineHeight = 17.sp, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(12.dp))
            ThinkingDots(tokens, size = 6.dp)
        }
    }
}

@Composable
private fun EmptyStudy(tokens: Tokens, vm: AppViewModel, onExample: (StudyExample) -> Unit) {
    HarnessCard(tokens) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(50.dp).clip(CircleShape).background(tokens.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    HarnessIcons.of("study"), contentDescription = null,
                    tint = tokens.accent, modifier = Modifier.size(24.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                vm.t("study.emptyTitle"),
                color = tokens.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                fontFamily = if (tokens.serifTitles) FontFamily.Serif else FontFamily.Default,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(4.dp))
            Text(
                vm.t("study.emptySub"),
                color = tokens.text3, fontSize = 12.sp, lineHeight = 17.sp, textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(14.dp))
        Eyebrow(vm.t("study.tryTitle"), tokens)
        Spacer(Modifier.height(8.dp))
        STUDY_EXAMPLES.forEach { example ->
            val shape = RoundedCornerShape(10.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(shape)
                    .background(tokens.surface2)
                    .clickable { onExample(example) }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    HarnessIcons.of(kindIcon(example.kind)), contentDescription = null,
                    tint = tokens.accent, modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    vm.t(example.labelKey), color = tokens.text2, fontSize = 12.5.sp,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ResultCard(
    item: StudyItem,
    vm: AppViewModel,
    tokens: Tokens,
    lang: String,
    copied: Boolean,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    onQuiz: () -> Unit
) {
    val material = item.material
    HarnessCard(tokens) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                HarnessIcons.of(kindIcon(material.kind)), contentDescription = null,
                tint = tokens.accent, modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                vm.t(kindLabelKey(material.kind)).uppercase(),
                color = tokens.accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp, modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            material.title,
            color = tokens.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 25.sp,
            fontFamily = if (tokens.serifTitles) FontFamily.Serif else FontFamily.Default
        )
        if (material.subject.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(material.subject, color = tokens.text2, fontSize = 12.5.sp)
        }
        if (item.model.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                vm.t("study.createdWith", mapOf("model" to item.model)),
                color = tokens.text3, fontSize = 10.5.sp
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HarnessButton(
                if (copied) vm.t("study.copied") else vm.t("study.copy"),
                tokens,
                icon = HarnessIcons.of(if (copied) "check" else "copy"),
                onClick = onCopy
            )
            HarnessButton(
                vm.t("study.export"), tokens,
                icon = HarnessIcons.of("share"),
                onClick = onExport
            )
        }
        Spacer(Modifier.height(14.dp))
        when (material) {
            is StudySheet -> SheetView(material, vm, tokens, onQuiz)
            is StudyQuiz -> QuizView(material, vm, tokens)
            is StudyFlashcards -> FlashcardsView(material, vm, tokens)
            is StudyPlan -> PlanView(material, vm, tokens)
        }
    }
}

// ── sheet ─────────────────────────────────────────────────────────────────

@Composable
private fun SheetView(material: StudySheet, vm: AppViewModel, tokens: Tokens, onQuiz: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        if (material.summary.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.accentSoft)
                    .padding(12.dp)
            ) {
                Text(
                    vm.t("study.summary").uppercase(),
                    color = tokens.accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.9.sp
                )
                Spacer(Modifier.height(4.dp))
                MarkdownText(material.summary, tokens, 13.5.sp, 20.sp)
            }
            Spacer(Modifier.height(14.dp))
        }

        material.sections.forEachIndexed { index, section ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text(
                    (index + 1).toString().padStart(2, '0'),
                    color = tokens.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 3.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    MarkdownText("### ${section.heading}", tokens, 15.sp, 20.sp)
                    Spacer(Modifier.height(6.dp))
                    section.points.forEach { point ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
                            Text("•", color = tokens.accent, fontSize = 13.5.sp, modifier = Modifier.width(14.dp))
                            MarkdownText(point, tokens, 13.5.sp, 19.sp, Modifier.weight(1f))
                        }
                    }
                    section.formula?.let { formula ->
                        Spacer(Modifier.height(6.dp))
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(tokens.surface2)
                                .padding(10.dp)
                        ) {
                            Text(
                                vm.t("study.formula").uppercase(),
                                color = tokens.text3, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(formula, color = tokens.text, fontSize = 13.5.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                    section.tip?.let { tip ->
                        Spacer(Modifier.height(6.dp))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(tokens.accentSoft.copy(alpha = 0.6f))
                                .padding(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                HarnessIcons.of("sparkles"), contentDescription = null,
                                tint = tokens.accent, modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(7.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${vm.t("study.tip")} :",
                                    color = tokens.accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold
                                )
                                Spacer(Modifier.height(2.dp))
                                MarkdownText(tip, tokens, 12.5.sp, 18.sp)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        if (material.keyTerms.isNotEmpty()) {
            Text(vm.t("study.keyTerms"), color = tokens.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            material.keyTerms.forEach { term ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(tokens.surface2)
                        .padding(10.dp)
                ) {
                    Text(term.term, color = tokens.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(2.dp))
                    MarkdownText(term.definition, tokens, 12.sp, 17.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (material.remember.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.ok.copy(alpha = 0.10f))
                    .padding(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        HarnessIcons.of("check"), contentDescription = null,
                        tint = tokens.ok, modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(vm.t("study.remember"), color = tokens.ok, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))
                material.remember.forEach { line ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
                        Text("•", color = tokens.ok, fontSize = 13.sp, modifier = Modifier.width(14.dp))
                        MarkdownText(line, tokens, 12.5.sp, 18.sp, Modifier.weight(1f))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        HarnessButton(
            vm.t("study.quizFromSheet"), tokens,
            icon = HarnessIcons.of("quiz"),
            primary = true,
            onClick = onQuiz,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

// ── quiz ──────────────────────────────────────────────────────────────────

@Composable
private fun StudyProgress(fraction: Float, tokens: Tokens) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(99.dp))
            .background(tokens.surface3)
    ) {
        val safe = fraction.coerceIn(0f, 1f)
        if (safe > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(safe)
                    .height(6.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(tokens.accent)
            )
        }
    }
}

@Composable
private fun QuizView(material: StudyQuiz, vm: AppViewModel, tokens: Tokens) {
    var answers by remember { mutableStateOf<Map<Int, Int>>(emptyMap()) }
    val total = material.questions.size
    val answered = answers.size
    val score = material.questions.withIndex().count { (index, question) -> answers[index] == question.answer }
    val completed = total > 0 && answered == total
    val percent = if (total == 0) 0 else score * 100 / total

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    vm.t("study.quizProgress", mapOf("answered" to answered.toString(), "total" to total.toString())),
                    color = tokens.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    vm.t("study.scoreLabel", mapOf("score" to score.toString(), "total" to total.toString())),
                    color = tokens.text3, fontSize = 11.5.sp
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        StudyProgress(if (total == 0) 0f else answered.toFloat() / total, tokens)
        Spacer(Modifier.height(14.dp))

        material.questions.forEachIndexed { questionIndex, question ->
            val selected = answers[questionIndex]
            val revealed = selected != null
            val correct = selected == question.answer
            val shape = RoundedCornerShape(14.dp)
            val border = when {
                !revealed -> tokens.line
                correct -> tokens.ok.copy(alpha = 0.55f)
                else -> tokens.danger.copy(alpha = 0.55f)
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(tokens.surface2)
                    .border(1.dp, border, shape)
                    .padding(12.dp)
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(tokens.accentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            (questionIndex + 1).toString(),
                            color = tokens.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    MarkdownText(question.question, tokens, 14.sp, 20.sp, Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))

                question.options.forEachIndexed { optionIndex, option ->
                    val isCorrectOption = revealed && optionIndex == question.answer
                    val isWrongSelected = revealed && selected == optionIndex && optionIndex != question.answer
                    val optionShape = RoundedCornerShape(10.dp)
                    val optionBg = when {
                        isCorrectOption -> tokens.ok.copy(alpha = 0.14f)
                        isWrongSelected -> tokens.danger.copy(alpha = 0.14f)
                        selected == optionIndex -> tokens.accentSoft
                        else -> tokens.surface
                    }
                    val optionBorder = when {
                        isCorrectOption -> tokens.ok
                        isWrongSelected -> tokens.danger
                        selected == optionIndex -> tokens.accent
                        else -> tokens.line
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clip(optionShape)
                            .background(optionBg)
                            .border(1.dp, optionBorder, optionShape)
                            .clickable(enabled = !revealed) {
                                answers = answers + (questionIndex to optionIndex)
                            }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        val letter = ('A'.code + optionIndex).toChar().toString()
                        Box(
                            Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isCorrectOption -> tokens.ok.copy(alpha = 0.22f)
                                        isWrongSelected -> tokens.danger.copy(alpha = 0.22f)
                                        else -> tokens.surface3
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                letter,
                                color = when {
                                    isCorrectOption -> tokens.ok
                                    isWrongSelected -> tokens.danger
                                    else -> tokens.text2
                                },
                                fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        MarkdownText(option, tokens, 13.sp, 18.sp, Modifier.weight(1f))
                        if (isCorrectOption) {
                            Spacer(Modifier.width(6.dp))
                            Text("✓", color = tokens.ok, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                        if (isWrongSelected) {
                            Spacer(Modifier.width(6.dp))
                            Text("×", color = tokens.danger, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if (revealed) {
                    Spacer(Modifier.height(8.dp))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background((if (correct) tokens.ok else tokens.danger).copy(alpha = 0.10f))
                            .padding(10.dp)
                    ) {
                        Text(
                            if (correct) vm.t("study.correct") else vm.t("study.wrong"),
                            color = if (correct) tokens.ok else tokens.danger,
                            fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold
                        )
                        if (!correct) {
                            Spacer(Modifier.height(4.dp))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                Text(
                                    vm.t("study.correctAnswer", mapOf("answer" to (('A'.code + question.answer).toChar().toString() + "."))),
                                    color = tokens.text2, fontSize = 12.5.sp
                                )
                                Spacer(Modifier.width(5.dp))
                                MarkdownText(
                                    question.options.getOrElse(question.answer) { "" },
                                    tokens, 12.5.sp, 18.sp, Modifier.weight(1f)
                                )
                            }
                        }
                        if (question.explanation.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            MarkdownText(question.explanation, tokens, 12.5.sp, 18.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (completed) {
            HarnessCard(tokens) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        score.toString(),
                        color = tokens.accent, fontSize = 42.sp, fontWeight = FontWeight.Bold, lineHeight = 44.sp
                    )
                    Text(
                        "/$total", color = tokens.text3, fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            percent >= 80 -> vm.t("study.scoreGreat")
                            percent >= 50 -> vm.t("study.scoreGood")
                            else -> vm.t("study.scoreRetry")
                        },
                        color = tokens.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        vm.t("study.scoreLabel", mapOf("score" to score.toString(), "total" to total.toString())) + " · $percent%",
                        color = tokens.text3, fontSize = 12.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    HarnessButton(
                        vm.t("study.restart"), tokens,
                        icon = HarnessIcons.of("refresh"),
                        primary = true,
                        onClick = { answers = emptyMap() },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

// ── flashcards ────────────────────────────────────────────────────────────

@Composable
private fun FlashcardsView(material: StudyFlashcards, vm: AppViewModel, tokens: Tokens) {
    val total = material.cards.size
    if (total == 0) return
    var index by remember { mutableStateOf(0) }
    var flipped by remember { mutableStateOf(false) }
    var known by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var done by remember { mutableStateOf(false) }

    fun advance(mastered: Boolean) {
        known = if (mastered) known + index else known - index
        flipped = false
        if (index < total - 1) index += 1 else done = true
    }

    fun restart() {
        index = 0
        flipped = false
        known = emptySet()
        done = false
    }

    fun reviewUnknown() {
        val firstUnknown = material.cards.indices.firstOrNull { it !in known } ?: 0
        index = firstUnknown
        flipped = false
        done = false
    }

    if (done) {
        val mastered = known.size
        val unknown = total - mastered
        HarnessCard(tokens) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(52.dp).clip(CircleShape).background(tokens.accentSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        HarnessIcons.of("cards"), contentDescription = null,
                        tint = tokens.accent, modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(vm.t("study.finishCards"), color = tokens.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    vm.t("study.mastered", mapOf("known" to mastered.toString(), "total" to total.toString())),
                    color = tokens.text2, fontSize = 12.5.sp
                )
                Spacer(Modifier.height(8.dp))
                StudyProgress(mastered.toFloat() / total, tokens)
                Spacer(Modifier.height(8.dp))
                Text(
                    if (unknown > 0) vm.t("study.reviewHint", mapOf("count" to unknown.toString()))
                    else vm.t("study.allKnown"),
                    color = tokens.text3, fontSize = 12.sp, textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(14.dp))
                if (unknown > 0) {
                    HarnessButton(
                        vm.t("study.reviewUnknown", mapOf("count" to unknown.toString())), tokens,
                        icon = HarnessIcons.of("cards"),
                        primary = true,
                        onClick = { reviewUnknown() },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                }
                HarnessButton(
                    vm.t("study.again"), tokens,
                    primary = unknown == 0,
                    onClick = { restart() },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        return
    }

    val card = material.cards[index.coerceIn(0, total - 1)]
    val mastered = known.size
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                vm.t("study.cardOf", mapOf("current" to (index + 1).toString(), "total" to total.toString())),
                color = tokens.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                vm.t("study.mastered", mapOf("known" to mastered.toString(), "total" to total.toString())),
                color = tokens.text3, fontSize = 11.5.sp
            )
        }
        Spacer(Modifier.height(7.dp))
        StudyProgress(mastered.toFloat() / total, tokens)
        Spacer(Modifier.height(12.dp))

        val cardShape = RoundedCornerShape(16.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 176.dp)
                .clip(cardShape)
                .background(if (flipped) tokens.accentSoft else tokens.surface2)
                .border(1.dp, if (flipped) tokens.accent.copy(alpha = 0.55f) else tokens.line, cardShape)
                .clickable { flipped = !flipped }
                .padding(16.dp)
        ) {
            Text(
                if (flipped) vm.t("study.back") else vm.t("study.front"),
                color = tokens.accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp
            )
            Spacer(Modifier.height(10.dp))
            MarkdownText(
                if (flipped) card.back else card.front,
                tokens, 16.sp, 23.sp
            )
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    HarnessIcons.of("cards"), contentDescription = null,
                    tint = tokens.text3, modifier = Modifier.size(13.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(vm.t("study.flipHint"), color = tokens.text3, fontSize = 10.5.sp)
            }
        }
        Spacer(Modifier.height(10.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HarnessButton(
                vm.t("study.previous"), tokens,
                enabled = index > 0,
                onClick = { if (index > 0) { index -= 1; flipped = false } },
                modifier = Modifier.weight(1f)
            )
            HarnessButton(
                vm.t("study.next"), tokens,
                enabled = index < total - 1,
                onClick = { if (index < total - 1) { index += 1; flipped = false } },
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(8.dp))
        HarnessButton(
            vm.t("study.flip"), tokens,
            icon = HarnessIcons.of("refresh"),
            onClick = { flipped = !flipped },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HarnessButton(
                vm.t("study.review"), tokens,
                onClick = { advance(false) },
                modifier = Modifier.weight(1f)
            )
            HarnessButton(
                vm.t("study.known"), tokens,
                icon = HarnessIcons.of("check"),
                primary = true,
                onClick = { advance(true) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

// ── study plan ────────────────────────────────────────────────────────────

@Composable
private fun PlanView(material: StudyPlan, vm: AppViewModel, tokens: Tokens) {
    var done by remember { mutableStateOf<Set<String>>(emptySet()) }
    val total = material.days.sumOf { it.tasks.size }
    val count = done.size
    val percent = if (total == 0) 0 else count * 100 / total

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                vm.t("study.tasksDone", mapOf("done" to count.toString(), "total" to total.toString())),
                color = tokens.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text("$percent%", color = tokens.text3, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.height(7.dp))
        StudyProgress(percent / 100f, tokens)
        Spacer(Modifier.height(14.dp))

        material.days.forEachIndexed { dayIndex, day ->
            val shape = RoundedCornerShape(14.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(tokens.surface2)
                    .border(1.dp, tokens.line, shape)
                    .padding(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    Modifier
                        .width(66.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(tokens.accentSoft)
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        vm.t("study.day", mapOf("day" to day.day.toString())),
                        color = tokens.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(day.duration, color = tokens.text3, fontSize = 9.5.sp, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    MarkdownText("### ${day.title}", tokens, 14.5.sp, 20.sp)
                    if (day.goal.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            Text(
                                "${vm.t("study.goal")} : ",
                                color = tokens.text2, fontSize = 11.5.sp, fontWeight = FontWeight.Medium
                            )
                            MarkdownText(day.goal, tokens, 11.5.sp, 16.sp, Modifier.weight(1f))
                        }
                    }
                    if (day.tasks.isNotEmpty()) Spacer(Modifier.height(6.dp))
                    day.tasks.forEachIndexed { taskIndex, task ->
                        val key = "$dayIndex-$taskIndex"
                        val checked = key in done
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { done = if (checked) done - key else done + key }
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            val boxShape = RoundedCornerShape(5.dp)
                            Box(
                                Modifier
                                    .padding(top = 2.dp)
                                    .size(18.dp)
                                    .clip(boxShape)
                                    .background(if (checked) tokens.accent else Color.Transparent)
                                    .border(1.5.dp, if (checked) tokens.accent else tokens.lineStrong, boxShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (checked) {
                                    Text("✓", color = tokens.accentInk, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            MarkdownText(
                                task, tokens, 12.5.sp, 18.sp,
                                Modifier.weight(1f).alpha(if (checked) 0.55f else 1f)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (total > 0 && count == total) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.ok.copy(alpha = 0.12f))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    HarnessIcons.of("check"), contentDescription = null,
                    tint = tokens.ok, modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(vm.t("study.planDone"), color = tokens.ok, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

// ── history ───────────────────────────────────────────────────────────────

@Composable
private fun StudyHistoryRow(
    item: StudyItem,
    active: Boolean,
    lang: String,
    tokens: Tokens,
    vm: AppViewModel,
    onOpen: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(shape)
            .background(if (active) tokens.accentSoft else tokens.surface)
            .border(1.dp, if (active) tokens.accent.copy(alpha = 0.4f) else tokens.line, shape)
            .clickable { onOpen() }
            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            HarnessIcons.of(kindIcon(item.material.kind)), contentDescription = null,
            tint = if (active) tokens.accent else tokens.text3, modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.material.title,
                color = tokens.text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 16.sp
            )
            Spacer(Modifier.height(1.dp))
            val date = studyDate(item.createdAt, lang)
            Text(
                vm.t(kindLabelKey(item.material.kind)) + if (date.isNotEmpty()) " · $date" else "",
                color = tokens.text3, fontSize = 10.sp
            )
        }
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable { vm.deleteStudyItem(item.id) },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                HarnessIcons.of("delete"), contentDescription = vm.t("study.delete"),
                tint = tokens.text3, modifier = Modifier.size(15.dp)
            )
        }
    }
}

private fun studyDate(iso: String, lang: String): String {
    if (iso.isBlank()) return ""
    return runCatching {
        val date = java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val locale = if (lang == "en") java.util.Locale.ENGLISH else java.util.Locale.FRENCH
        date.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", locale))
    }.getOrElse { iso.take(10) }
}
