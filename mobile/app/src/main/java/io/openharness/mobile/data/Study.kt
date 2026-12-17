package io.openharness.mobile.data

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.math.roundToInt

/**
 * Study workspace for Android: same request prompt, response normalisation,
 * local history and Markdown export as `shared/study.ts` on the desktop build.
 * Every field coming from the model is bounded and typed before it reaches
 * Compose, so a malformed answer shows a clear error instead of breaking the UI.
 */
enum class StudyKind(val wire: String) {
    SHEET("sheet"),
    QUIZ("quiz"),
    FLASHCARDS("flashcards"),
    PLAN("plan");

    companion object {
        fun fromWire(value: String?): StudyKind = entries.firstOrNull { it.wire == value } ?: SHEET
    }
}

sealed class StudyMaterial {
    abstract val kind: StudyKind
    abstract val title: String
    abstract val subject: String
}

data class StudySheetSection(
    val heading: String,
    val points: List<String>,
    val formula: String? = null,
    val tip: String? = null
)

data class StudyTerm(val term: String, val definition: String)

data class StudySheet(
    override val title: String,
    override val subject: String,
    val summary: String,
    val sections: List<StudySheetSection>,
    val keyTerms: List<StudyTerm>,
    val remember: List<String>
) : StudyMaterial() {
    override val kind: StudyKind get() = StudyKind.SHEET
}

data class StudyQuizQuestion(
    val question: String,
    val options: List<String>,
    val answer: Int,
    val explanation: String
)

data class StudyQuiz(
    override val title: String,
    override val subject: String,
    val questions: List<StudyQuizQuestion>
) : StudyMaterial() {
    override val kind: StudyKind get() = StudyKind.QUIZ
}

data class StudyCard(val front: String, val back: String)

data class StudyFlashcards(
    override val title: String,
    override val subject: String,
    val cards: List<StudyCard>
) : StudyMaterial() {
    override val kind: StudyKind get() = StudyKind.FLASHCARDS
}

data class StudyPlanDay(
    val day: Int,
    val title: String,
    val duration: String,
    val goal: String,
    val tasks: List<String>
)

data class StudyPlan(
    override val title: String,
    override val subject: String,
    val days: List<StudyPlanDay>
) : StudyMaterial() {
    override val kind: StudyKind get() = StudyKind.PLAN
}

/** One generated material kept in the local history (last 20). */
data class StudyItem(
    val id: String,
    val createdAt: String,
    val topic: String,
    val level: String,
    val model: String,
    val material: StudyMaterial
)

data class StudyPrompt(val system: String, val user: String)

/** Parser failure carrying an i18n key the ViewModel resolves in the UI language. */
class StudyParseException(val messageKey: String) : Exception(messageKey)

object Study {
    const val HISTORY_LIMIT = 20

    /** Unaccented spellings and old broad levels mapped to a readable saved value. */
    private val LEVEL_ALIASES = mapOf(
        "6eme" to "6ème",
        "5eme" to "5ème",
        "4eme" to "4ème",
        "3eme" to "3ème",
        "1ere" to "1ère",
        "collège" to "Collège",
        "college" to "Collège",
        "middle school" to "Collège",
        "lycée" to "Lycée",
        "lycee" to "Lycée",
        "high school" to "Lycée"
    )

    /** Convert a saved level to its stable value; old lycée/collège values stay readable. */
    fun normalizeLevel(raw: String): String {
        val level = raw.trim().take(80)
        if (level.isEmpty()) return ""
        val lower = level.lowercase()
        val canonical = listOf(
            "6ème", "5ème", "4ème", "3ème", "2nde", "1ère", "Terminale",
            "Licence", "Master", "Concours ou examen"
        ).firstOrNull { it.lowercase() == lower }
        return canonical ?: LEVEL_ALIASES[lower] ?: level
    }

    private val studySystem = listOf(
        "Tu es un professeur particulier expérimenté. Tu crées des supports de révision exacts, clairs et adaptés au niveau demandé.",
        "Tu réponds UNIQUEMENT par un objet JSON valide : aucun texte avant ou après, aucune balise Markdown, aucun commentaire.",
        "Toutes les chaînes sont rédigées dans la langue demandée.",
        "N’invente jamais un fait, une date ou une formule. Si une information est incertaine, reste général et exact.",
        "Pour les formules, utilise une notation texte lisible (ex. E = mc², a² + b² = c²)."
    ).joinToString("\n")

    /** Build the system + user prompt for one study material request. */
    fun buildPrompt(
        kind: StudyKind,
        topic: String,
        level: String = "",
        count: Int = 10,
        days: Int = 7,
        notes: String = "",
        lang: String = "fr"
    ): StudyPrompt {
        val cleanTopic = topic.trim().take(600)
        val cleanLevel = level.trim().take(80)
        val cleanNotes = notes.trim().take(30_000)
        val cleanCount = count.coerceIn(3, 20)
        val cleanDays = days.coerceIn(1, 30)
        val english = lang == "en"
        val language = if (english) "English" else "français"
        val levelLabel = cleanLevel.ifEmpty { if (english) "not specified" else "non précisé" }
        val lines = mutableListOf<String>()
        lines += "Langue de rédaction : $language."
        lines += "Niveau : $levelLabel."
        lines += "Sujet / demande de l’élève : $cleanTopic"
        if (cleanNotes.isNotEmpty()) {
            lines += ""
            lines += "Notes ou cours fournis par l’élève (à respecter en priorité) :"
            lines += cleanNotes
        }
        lines += ""
        when (kind) {
            StudyKind.SHEET -> {
                lines += "Crée une fiche de révision complète et mémorisable."
                lines += "Format JSON attendu :"
                lines += "{"
                lines += "  \"title\": \"Titre clair du chapitre\","
                lines += "  \"subject\": \"Matière\","
                lines += "  \"summary\": \"Résumé en 2 à 3 phrases\","
                lines += "  \"sections\": ["
                lines += "    { \"heading\": \"Titre de la partie\", \"points\": [\"Point essentiel expliqué\", \"...\"], \"tip\": \"Astuce ou piège fréquent (facultatif)\", \"formula\": \"Formule à retenir (facultatif, uniquement si utile)\" }"
                lines += "  ],"
                lines += "  \"keyTerms\": [ { \"term\": \"Mot clé\", \"definition\": \"Définition courte\" } ],"
                lines += "  \"remember\": [\"À retenir 1\", \"À retenir 2\"]"
                lines += "}"
                lines += "Contraintes : 4 à 6 sections, 3 à 5 points par section, 5 à 8 mots clés, 3 à 5 éléments dans « remember ». Les points doivent expliquer, pas seulement lister. Ajoute des moyens mnémotechniques ou des pièges quand c’est pertinent."
            }
            StudyKind.QUIZ -> {
                lines += "Crée un QCM de $cleanCount questions pour tester la compréhension et la mémorisation."
                lines += "Format JSON attendu :"
                lines += "{"
                lines += "  \"title\": \"Titre du quiz\","
                lines += "  \"subject\": \"Matière\","
                lines += "  \"questions\": ["
                lines += "    { \"question\": \"Énoncé clair\", \"options\": [\"Réponse A\", \"Réponse B\", \"Réponse C\", \"Réponse D\"], \"answer\": 0, \"explanation\": \"Explication courte\" }"
                lines += "  ]"
                lines += "}"
                lines += "Contraintes : exactement $cleanCount questions, exactement 4 options par question, une seule bonne réponse. « answer » est l’index de la bonne réponse (0 pour la première option, 1 pour la deuxième, etc.). Les mauvaises réponses doivent être plausibles. Varie la difficulté et les angles. Chaque explication dit pourquoi la bonne réponse est correcte et pourquoi le piège principal est faux."
            }
            StudyKind.FLASHCARDS -> {
                lines += "Crée $cleanCount flashcards recto-verso pour une révision active."
                lines += "Format JSON attendu :"
                lines += "{"
                lines += "  \"title\": \"Titre du paquet\","
                lines += "  \"subject\": \"Matière\","
                lines += "  \"cards\": [ { \"front\": \"Question ou terme au recto\", \"back\": \"Réponse claire au verso\" } ]"
                lines += "}"
                lines += "Contraintes : exactement $cleanCount cartes, sans doublon. Le recto pose une question précise ou donne un terme ; le verso répond en 1 à 3 phrases (ou une formule). Couvre les notions essentielles et les confusions fréquentes."
            }
            StudyKind.PLAN -> {
                lines += "Crée un plan de révision réaliste sur $cleanDays jour(s)."
                lines += "Format JSON attendu :"
                lines += "{"
                lines += "  \"title\": \"Titre du plan\","
                lines += "  \"subject\": \"Matière\","
                lines += "  \"days\": ["
                lines += "    { \"day\": 1, \"title\": \"Thème du jour\", \"duration\": \"45 min\", \"goal\": \"Ce que l’élève doit savoir faire à la fin\", \"tasks\": [\"Tâche concrète 1\", \"Tâche concrète 2\"] }"
                lines += "  ]"
                lines += "}"
                lines += "Contraintes : exactement $cleanDays jour(s), numérotés à partir de 1. Durée réaliste (30 à 90 min par jour). 2 à 4 tâches concrètes par jour (relire, refaire un exercice, s’auto-tester…). Alterne découverte, entraînement actif et révision espacée. Le dernier jour doit inclure un test ou un bilan sans support."
            }
        }
        return StudyPrompt(studySystem, lines.joinToString("\n"))
    }

    // ── response normalisation ──────────────────────────────────────────────

    private fun cleanText(value: Any?, max: Int = 4000): String = when (value) {
        null, JSONObject.NULL -> ""
        is String -> value.trim().take(max)
        is Number -> if (value.toDouble().isFinite()) value.toString().take(max) else ""
        is Boolean -> value.toString()
        else -> ""
    }

    private fun firstValue(obj: JSONObject, vararg keys: String): Any? {
        for (key in keys) {
            if (obj.has(key) && !obj.isNull(key)) return obj.opt(key)
        }
        return null
    }

    private fun firstText(obj: JSONObject, vararg keys: String, max: Int = 4000): String {
        for (key in keys) {
            if (obj.has(key) && !obj.isNull(key)) {
                val text = cleanText(obj.opt(key), max)
                if (text.isNotEmpty()) return text
            }
        }
        return ""
    }

    private fun textList(value: Any?, maxItems: Int = 16, maxLen: Int = 1200): List<String> {
        val items: List<Any?> = when (value) {
            is JSONArray -> (0 until value.length()).map { value.opt(it) }
            is String, is Number -> listOf(value)
            else -> emptyList()
        }
        val out = mutableListOf<String>()
        for (item in items) {
            val text = when (item) {
                is String, is Number -> cleanText(item, maxLen)
                is JSONObject -> firstText(item, "text", "content", "task", "point", "label", max = maxLen)
                else -> ""
            }
            if (text.isNotEmpty()) out += text
            if (out.size >= maxItems) break
        }
        return out
    }

    /** Find the JSON payload in a model answer (fenced block, prefixed prose or plain). */
    fun extractJson(raw: String): Any {
        var text = raw.removePrefix("\uFEFF").trim()
        val fenced = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE).find(text)
        if (fenced != null) text = fenced.groupValues[1].trim()
        fun parse(candidate: String): Any? = runCatching {
            val value = JSONTokener(candidate).nextValue()
            if (value is JSONObject || value is JSONArray) value else null
        }.getOrNull()
        parse(text)?.let { return it }
        val open = text.indexOf('{')
        val close = text.lastIndexOf('}')
        if (open >= 0 && close > open) parse(text.substring(open, close + 1))?.let { return it }
        val arrayOpen = text.indexOf('[')
        val arrayClose = text.lastIndexOf(']')
        if (arrayOpen >= 0 && arrayClose > arrayOpen) parse(text.substring(arrayOpen, arrayClose + 1))?.let { return it }
        throw StudyParseException("study.errorJson")
    }

    private fun parseSheet(data: Any?, raw: String): StudySheet {
        val record = data as? JSONObject
        if (record == null) {
            // Last resort for a model that ignored JSON: keep a readable Markdown sheet.
            val text = raw.trim()
            if (text.isEmpty()) throw StudyParseException("study.errorEmptySheet")
            val title = Regex("^#\\s+(.+)$", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)?.trim()
                ?.takeIf { it.isNotEmpty() } ?: "Fiche de révision"
            val sections = mutableListOf<StudySheetSection>()
            val chunks = text.split(Regex("^##+\\s+", RegexOption.MULTILINE)).drop(1)
            for (chunk in chunks) {
                val lines = chunk.split("\n")
                val heading = lines.firstOrNull()?.trim().orEmpty()
                val points = lines.drop(1)
                    .map { it.replace(Regex("^\\s*[-*•]\\s+"), "").trim() }
                    .filter { it.isNotEmpty() }
                    .take(8)
                val fallback = lines.drop(1).joinToString(" ").trim()
                sections += StudySheetSection(
                    heading = heading.ifEmpty { "Points clés" },
                    points = points.ifEmpty { listOf(fallback).filter { it.isNotEmpty() } }
                )
            }
            if (sections.isEmpty()) {
                val points = text.lines()
                    .map { it.replace(Regex("^\\s*[-*•]\\s+"), "").trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .take(10)
                sections += StudySheetSection(
                    heading = "Essentiel",
                    points = points.ifEmpty { listOf(text.take(1000)) }
                )
            }
            return StudySheet(
                title = title,
                subject = "",
                summary = sections.firstOrNull()?.points?.firstOrNull().orEmpty(),
                sections = sections,
                keyTerms = emptyList(),
                remember = emptyList()
            )
        }

        val sections = mutableListOf<StudySheetSection>()
        val rawSections = record.optJSONArray("sections") ?: JSONArray()
        for (index in 0 until rawSections.length()) {
            val section = rawSections.optJSONObject(index) ?: continue
            val heading = firstText(section, "heading", "title", "name", max = 180)
            val rawPoints = firstValue(section, "points", "content", "items", "bullets")
            var points = textList(rawPoints, 10, 1500)
            if (heading.isEmpty() && points.isEmpty()) continue
            if (points.isEmpty()) {
                val content = firstText(section, "content", max = 1500)
                if (content.isNotEmpty()) points = listOf(content)
            }
            sections += StudySheetSection(
                heading = heading.ifEmpty { "Points clés" },
                points = points,
                formula = firstText(section, "formula", "formule", max = 400).takeIf { it.isNotEmpty() },
                tip = firstText(section, "tip", "astuce", "warning", "pitfall", max = 600).takeIf { it.isNotEmpty() }
            )
        }
        if (sections.isEmpty()) {
            val flat = textList(firstValue(record, "points", "content", "keyPoints"), 12, 1500)
            if (flat.isNotEmpty()) sections += StudySheetSection("Essentiel", flat)
        }
        if (sections.isEmpty()) throw StudyParseException("study.errorNoSections")

        val keyTerms = mutableListOf<StudyTerm>()
        val rawTerms = firstValue(record, "keyTerms", "key_terms", "terms", "glossary") as? JSONArray ?: JSONArray()
        for (index in 0 until rawTerms.length()) {
            val term = rawTerms.optJSONObject(index) ?: continue
            val name = firstText(term, "term", "name", "word", max = 140)
            val definition = firstText(term, "definition", "meaning", "text", max = 600)
            if (name.isNotEmpty() && definition.isNotEmpty()) keyTerms += StudyTerm(name, definition)
        }

        return StudySheet(
            title = firstText(record, "title", "titre", max = 160).ifEmpty { "Fiche de révision" },
            subject = firstText(record, "subject", "matter", "matiere", "matière", max = 80),
            summary = firstText(record, "summary", "intro", "introduction", max = 1200),
            sections = sections.take(10),
            keyTerms = keyTerms.take(12),
            remember = textList(firstValue(record, "remember", "aRetenir", "keyTakeaways", "toRemember"), 8, 600)
        )
    }

    private fun resolveAnswer(raw: Any?, options: List<String>): Int {
        if (raw is Number) {
            val value = raw.toDouble()
            if (!value.isFinite()) return -1
            val index = value.toInt()
            if (value != index.toDouble()) return -1
            return if (index in options.indices) index else -1
        }
        if (raw is String) {
            val value = raw.trim()
            if (Regex("^[A-Fa-f]$").matches(value)) {
                val index = value.uppercase()[0].code - 'A'.code
                return if (index in options.indices) index else -1
            }
            if (Regex("^\\d+$").matches(value)) {
                val index = value.toIntOrNull() ?: return -1
                return if (index in options.indices) index else -1
            }
            val exact = options.indexOfFirst { it.trim().equals(value, ignoreCase = true) }
            if (exact >= 0) return exact
            val letter = Regex("^([A-Fa-f])\\s*[).:-]").find(value)?.groupValues?.get(1)
            if (letter != null) {
                val index = letter.uppercase()[0].code - 'A'.code
                return if (index in options.indices) index else -1
            }
        }
        return -1
    }

    private fun parseQuiz(data: Any?): StudyQuiz {
        val record = data as? JSONObject
        val array: JSONArray = when (data) {
            is JSONArray -> data
            is JSONObject -> data.optJSONArray("questions") ?: JSONArray()
            else -> JSONArray()
        }
        val questions = mutableListOf<StudyQuizQuestion>()
        for (index in 0 until array.length()) {
            val q = array.optJSONObject(index) ?: continue
            val question = firstText(q, "question", "prompt", "q", "text", max = 1000)
            val options = textList(firstValue(q, "options", "choices", "answers", "propositions"), 6, 500)
            if (question.isEmpty() || options.size < 2) continue
            val rawAnswer = firstValue(q, "answer", "answerIndex", "correct", "correctAnswer", "correct_index", "index")
            val answer = resolveAnswer(rawAnswer, options)
            if (answer < 0) continue
            questions += StudyQuizQuestion(
                question = question,
                options = options,
                answer = answer,
                explanation = firstText(q, "explanation", "rationale", "justification", "why", max = 1000)
            )
        }
        if (questions.isEmpty()) throw StudyParseException("study.errorEmptyQuiz")
        return StudyQuiz(
            title = firstText(record ?: JSONObject(), "title", "titre", max = 160).ifEmpty { "Quiz de révision" },
            subject = firstText(record ?: JSONObject(), "subject", "matiere", "matière", max = 80),
            questions = questions.take(30)
        )
    }

    private fun parseFlashcards(data: Any?): StudyFlashcards {
        val record = data as? JSONObject
        val array: JSONArray = when (data) {
            is JSONArray -> data
            is JSONObject -> (firstValue(data, "cards", "flashcards") as? JSONArray) ?: JSONArray()
            else -> JSONArray()
        }
        val cards = mutableListOf<StudyCard>()
        for (index in 0 until array.length()) {
            val card = array.optJSONObject(index) ?: continue
            val front = firstText(card, "front", "question", "term", "recto", max = 800)
            val back = firstText(card, "back", "answer", "definition", "verso", max = 1500)
            if (front.isNotEmpty() && back.isNotEmpty()) cards += StudyCard(front, back)
        }
        if (cards.isEmpty()) throw StudyParseException("study.errorEmptyCards")
        return StudyFlashcards(
            title = firstText(record ?: JSONObject(), "title", "titre", max = 160).ifEmpty { "Flashcards" },
            subject = firstText(record ?: JSONObject(), "subject", "matiere", "matière", max = 80),
            cards = cards.take(40)
        )
    }

    private fun parsePlan(data: Any?): StudyPlan {
        val record = data as? JSONObject
        val array: JSONArray = when (data) {
            is JSONArray -> data
            is JSONObject -> (firstValue(data, "days", "plan", "schedule") as? JSONArray) ?: JSONArray()
            else -> JSONArray()
        }
        val days = mutableListOf<StudyPlanDay>()
        for (index in 0 until array.length()) {
            val day = array.optJSONObject(index) ?: continue
            val durationRaw = firstValue(day, "duration", "time", "duree", "durée")
            val duration = when (durationRaw) {
                is Number -> {
                    val value = durationRaw.toDouble()
                    if (value.isFinite()) "${value.roundToInt()} min" else ""
                }
                else -> cleanText(durationRaw, 60)
            }.ifEmpty { "45 min" }
            val tasks = textList(firstValue(day, "tasks", "actions", "steps", "activities", "items"), 8, 600)
            val goal = firstText(day, "goal", "objective", "objectif", max = 500)
            val title = firstText(day, "title", "topic", "theme", "focus", max = 200)
            if (title.isEmpty() && tasks.isEmpty() && goal.isEmpty()) continue
            val number = (firstValue(day, "day") as? Number)?.toDouble()
                ?.takeIf { it.isFinite() }?.roundToInt()?.coerceAtLeast(1) ?: (index + 1)
            days += StudyPlanDay(
                day = number,
                title = title.ifEmpty { "Jour ${index + 1}" },
                duration = duration,
                goal = goal,
                tasks = tasks.ifEmpty { if (goal.isNotEmpty()) listOf(goal) else emptyList() }
            )
        }
        if (days.isEmpty()) throw StudyParseException("study.errorEmptyPlan")
        return StudyPlan(
            title = firstText(record ?: JSONObject(), "title", "titre", max = 160).ifEmpty { "Plan de révision" },
            subject = firstText(record ?: JSONObject(), "subject", "matiere", "matière", max = 80),
            days = days.take(30)
        )
    }

    /** Parse and normalise a model answer into a typed study material. */
    fun parseResponse(kind: StudyKind, raw: String): StudyMaterial = when (kind) {
        StudyKind.SHEET -> {
            val data = try {
                extractJson(raw)
            } catch (_: StudyParseException) {
                null
            }
            parseSheet(data, raw)
        }
        StudyKind.QUIZ -> parseQuiz(extractJson(raw))
        StudyKind.FLASHCARDS -> parseFlashcards(extractJson(raw))
        StudyKind.PLAN -> parsePlan(extractJson(raw))
    }

    // ── persistence ─────────────────────────────────────────────────────────

    private fun stringsJson(values: List<String>): JSONArray {
        val array = JSONArray()
        values.forEach { array.put(it) }
        return array
    }

    private fun materialToJson(material: StudyMaterial): JSONObject {
        val root = JSONObject()
            .put("kind", material.kind.wire)
            .put("title", material.title)
            .put("subject", material.subject)
        when (material) {
            is StudySheet -> {
                root.put("summary", material.summary)
                root.put(
                    "sections",
                    JSONArray().apply {
                        material.sections.forEach { section ->
                            put(
                                JSONObject()
                                    .put("heading", section.heading)
                                    .put("points", stringsJson(section.points))
                                    .also { obj ->
                                        section.formula?.let { obj.put("formula", it) }
                                        section.tip?.let { obj.put("tip", it) }
                                    }
                            )
                        }
                    }
                )
                root.put(
                    "keyTerms",
                    JSONArray().apply {
                        material.keyTerms.forEach { term ->
                            put(JSONObject().put("term", term.term).put("definition", term.definition))
                        }
                    }
                )
                root.put("remember", stringsJson(material.remember))
            }
            is StudyQuiz -> {
                root.put(
                    "questions",
                    JSONArray().apply {
                        material.questions.forEach { question ->
                            put(
                                JSONObject()
                                    .put("question", question.question)
                                    .put("options", stringsJson(question.options))
                                    .put("answer", question.answer)
                                    .put("explanation", question.explanation)
                            )
                        }
                    }
                )
            }
            is StudyFlashcards -> {
                root.put(
                    "cards",
                    JSONArray().apply {
                        material.cards.forEach { card ->
                            put(JSONObject().put("front", card.front).put("back", card.back))
                        }
                    }
                )
            }
            is StudyPlan -> {
                root.put(
                    "days",
                    JSONArray().apply {
                        material.days.forEach { day ->
                            put(
                                JSONObject()
                                    .put("day", day.day)
                                    .put("title", day.title)
                                    .put("duration", day.duration)
                                    .put("goal", day.goal)
                                    .put("tasks", stringsJson(day.tasks))
                            )
                        }
                    }
                )
            }
        }
        return root
    }

    private fun parseMaterial(kind: StudyKind, json: JSONObject): StudyMaterial = when (kind) {
        StudyKind.SHEET -> parseSheet(json, json.toString())
        StudyKind.QUIZ -> parseQuiz(json)
        StudyKind.FLASHCARDS -> parseFlashcards(json)
        StudyKind.PLAN -> parsePlan(json)
    }

    /** Encode the history for the settings table; never throws on odd cached entries. */
    fun encodeHistory(items: List<StudyItem>): String {
        val array = JSONArray()
        items.take(HISTORY_LIMIT).forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("createdAt", item.createdAt)
                    .put("topic", item.topic)
                    .put("level", item.level)
                    .put("model", item.model)
                    .put("material", materialToJson(item.material))
            )
        }
        return array.toString()
    }

    fun decodeHistory(raw: String?): List<StudyItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val out = mutableListOf<StudyItem>()
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                val materialJson = obj.optJSONObject("material") ?: continue
                val kind = StudyKind.fromWire(materialJson.optString("kind"))
                val material = runCatching { parseMaterial(kind, materialJson) }.getOrNull() ?: continue
                out += StudyItem(
                    id = obj.optString("id").ifEmpty { "study-$index" },
                    createdAt = obj.optString("createdAt"),
                    topic = obj.optString("topic"),
                    level = normalizeLevel(obj.optString("level")),
                    model = obj.optString("model"),
                    material = material
                )
                if (out.size >= HISTORY_LIMIT) break
            }
            out
        }.getOrDefault(emptyList())
    }

    // ── Markdown export ─────────────────────────────────────────────────────

    fun toMarkdown(material: StudyMaterial, lang: String = "fr"): String {
        val fr = lang != "en"
        val out = mutableListOf<String>()
        out += "# ${material.title}"
        out += ""
        if (material.kind == StudyKind.SHEET) {
            val sheet = material as StudySheet
            val subjectLine = if (sheet.subject.isNotEmpty()) "*${sheet.subject}*\n\n" else ""
            out += subjectLine + (if (sheet.summary.isNotEmpty()) "${sheet.summary}\n" else "")
            for (section in sheet.sections) {
                out += "## ${section.heading}"
                for (point in section.points) out += "- $point"
                section.formula?.let {
                    out += ""
                    out += "> ${if (fr) "Formule" else "Formula"} : $it"
                }
                section.tip?.let {
                    out += ""
                    out += "> ${if (fr) "Astuce" else "Tip"} : $it"
                }
                out += ""
            }
            if (sheet.keyTerms.isNotEmpty()) {
                out += "## ${if (fr) "Mots clés" else "Key terms"}"
                for (item in sheet.keyTerms) out += "- **${item.term}** : ${item.definition}"
                out += ""
            }
            if (sheet.remember.isNotEmpty()) {
                out += "## ${if (fr) "À retenir" else "Remember"}"
                for (line in sheet.remember) out += "- $line"
                out += ""
            }
            return out.joinToString("\n").trim() + "\n"
        }
        out += (if (material.subject.isNotEmpty()) "*${material.subject}*" else "")
        when (material) {
            is StudyQuiz -> {
                material.questions.forEachIndexed { index, question ->
                    out += "## ${if (fr) "Question" else "Question"} ${index + 1}"
                    out += ""
                    out += question.question
                    out += ""
                    question.options.forEachIndexed { optionIndex, option ->
                        out += "- ${('A'.code + optionIndex).toChar()}. $option"
                    }
                    out += ""
                    val answerLetter = ('A'.code + question.answer).toChar()
                    out += "**${if (fr) "Réponse" else "Answer"} :** $answerLetter" +
                        (if (question.explanation.isNotEmpty()) " — ${question.explanation}" else "")
                    out += ""
                }
            }
            is StudyFlashcards -> {
                material.cards.forEachIndexed { index, card ->
                    out += "## ${if (fr) "Carte" else "Card"} ${index + 1}"
                    out += ""
                    out += "**${if (fr) "Recto" else "Front"} :** ${card.front}"
                    out += ""
                    out += "**${if (fr) "Verso" else "Back"} :** ${card.back}"
                    out += ""
                }
            }
            is StudyPlan -> {
                for (day in material.days) {
                    out += "## ${if (fr) "Jour" else "Day"} ${day.day} — ${day.title} (${day.duration})"
                    out += ""
                    if (day.goal.isNotEmpty()) {
                        out += "**${if (fr) "Objectif" else "Goal"} :** ${day.goal}"
                        out += ""
                    }
                    for (task in day.tasks) out += "- [ ] $task"
                    out += ""
                }
            }
            is StudySheet -> Unit // handled above
        }
        return out.joinToString("\n").trim() + "\n"
    }
}
