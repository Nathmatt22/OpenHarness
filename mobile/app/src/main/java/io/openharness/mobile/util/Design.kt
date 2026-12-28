package io.openharness.mobile.util

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Design projects — same document model as `shared/design.ts` on the desktop
 * build. A design is JSON (fence ```ohdesign) made of SEPARATE vector elements
 * (rect, ellipse, path, text) with their own position, fill, stroke and — for
 * texts — content. Nothing is flattened: the file stays editable by hand, in
 * the in-app editor (ui/DesignEditor.kt) or in another tool after an SVG
 * export (Design.toSvg).
 *
 * NOTE (future photo editor): the model is deliberately extensible. A bitmap
 * layer can be added later as a new element type `image`
 * ({ type: "image", x, y, width, height, src }): parsing, the element list,
 * move/update/remove and SVG/PNG export already work on a heterogeneous list.
 * Only normalizeElement, elementToSvg and the editor toolbar need an `image`
 * case.
 */
object Design {
    const val FORMAT = "openharness-design"
    const val VERSION = 1
    const val FENCE = "ohdesign"

    private val designStrong = Regex(
        "\\b(?:logos?|wireframes?|mock-?ups?|maquettes?|croquis|design|illustrations?|" +
            "identit[ée]\\s+visuelle|charte\\s+graphique|posters?|flyers?|stickers?|autocollants?|" +
            "embl[eè]mes?|mascottes?|banni[eè]res?|banners?|avatars?|badges?)\\b|" +
            "\\b(?:une?|cette|la|ma|ta|sa|mon|ton|son)\\s+affiche\\b",
        RegexOption.IGNORE_CASE
    )
    private val designObject = Regex(
        "\\b(?:ic[oô]nes?|icons?|banni[eè]res?|banners?|affiches?|posters?|cartes?\\s+de\\s+visite|" +
            "flyers?|stickers?|autocollants?|avatars?|badges?|embl[eè]mes?|mascottes?|motifs?|" +
            "patterns?|visuels?|illustrations?)\\b",
        RegexOption.IGNORE_CASE
    )
    private val designCreate = Regex(
        "\\b(?:fais(?:[\\s-]moi)?|faire|cr[ée]e|cr[ée]er|cr[ée]ez|g[ée]n[èe]re|g[ée]n[ée]rer|" +
            "dessine(?:[\\s-]moi)?|dessiner|con[çc]ois|concevoir|imagine|imaginer|refais|refaire|" +
            "propose|proposer|make|create|generate|draw)\\b",
        RegexOption.IGNORE_CASE
    )

    /** True when the user's message asks for a visual design, not a working page. */
    fun isDesignRequest(text: String): Boolean {
        if (text.isBlank()) return false
        if (designStrong.containsMatchIn(text)) return true
        return designCreate.containsMatchIn(text) && designObject.containsMatchIn(text)
    }

    /** True when a design answer holds an HTML/SVG artifact but no design block. */
    fun needsDesignCorrection(answer: String): Boolean {
        val langs = Artifacts.artifactLanguages(answer)
        return langs.isNotEmpty() && "design" !in langs
    }

    private const val MAX_ELEMENTS = 500
    private const val MAX_COORD = 100_000f
    private const val MAX_DIMENSION = 20_000f
    private const val MAX_PATH_LENGTH = 40_000
    private const val MAX_TEXT_LENGTH = 1_000

    private val idRegex = Regex("^[A-Za-z][A-Za-z0-9_-]*$")
    private val hexColor = Regex("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
    private val cssFnColor = Regex("^(rgb|rgba|hsl|hsla)\\(\\s*[0-9.%\\s,/+-]+\\)$", RegexOption.IGNORE_CASE)
    private val namedColor = Regex("^[a-zA-Z]{3,20}$")
    private val safePath = Regex("^[MmLlHhVvCcSsQqTtAaZz0-9eE.,+\\-\\s]*$")
    private val safeFamily = Regex("^[A-Za-z0-9 ,\\-_']+$")

    /** Keep only colours that cannot break out of an SVG attribute. */
    fun safeColor(value: Any?, fallback: String): String {
        if (value !is String) return fallback
        val color = value.trim()
        if (color.isEmpty() || color.length > 64) return fallback
        if (color.equals("none", true) || color.equals("transparent", true) || color.equals("currentcolor", true)) {
            return color.lowercase()
        }
        if (hexColor.matches(color)) return color
        if (cssFnColor.matches(color)) return color
        if (namedColor.matches(color)) return color
        return fallback
    }

    fun escapeXml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun numberIn(value: Any?, min: Float, max: Float, fallback: Float): Float {
        val n = when (value) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        } ?: return fallback
        if (n.isNaN() || n.isInfinite()) return fallback
        return min(max, max(min, n.toFloat()))
    }

    private fun round2(value: Float): Float = (value * 100f).roundToInt() / 100f

    private fun cleanId(value: Any?): String {
        if (value !is String) return ""
        val id = value.trim().take(64)
        return if (idRegex.matches(id)) id else ""
    }

    private fun cleanPath(value: Any?): String {
        if (value !is String) return ""
        val d = value.trim().take(MAX_PATH_LENGTH)
        return if (d.isNotEmpty() && safePath.matches(d)) d else ""
    }

    private fun cleanFamily(value: Any?): String {
        if (value !is String) return "sans-serif"
        val family = value.trim().take(80)
        return if (family.isNotEmpty() && safeFamily.matches(family)) family else "sans-serif"
    }

    private fun normalizeElement(raw: Any?, index: Int, usedIds: MutableSet<String>): DesignElement? {
        if (raw !is JSONObject) return null
        val type = raw.optString("type")
        if (type !in setOf("rect", "ellipse", "path", "text")) return null
        var id = cleanId(raw.opt("id"))
        if (id.isEmpty() || id in usedIds) {
            var n = index + 1
            while ("el-$n" in usedIds) n += 1
            id = "el-$n"
        }
        usedIds.add(id)

        val name = raw.optString("name").trim().take(100)
        val x = round2(numberIn(raw.opt("x"), -MAX_COORD, MAX_COORD, 0f))
        val y = round2(numberIn(raw.opt("y"), -MAX_COORD, MAX_COORD, 0f))
        val fill = safeColor(raw.opt("fill"), "#000000")
        val rawStroke = raw.opt("stroke")
        val stroke = if (rawStroke != null && rawStroke != JSONObject.NULL && rawStroke !in listOf("", "none")) {
            safeColor(rawStroke, "none").let { if (it == "none") null else it }
        } else null
        val strokeWidth = round2(numberIn(raw.opt("strokeWidth"), 0f, 200f, 1f))
        val opacity = round2(numberIn(raw.opt("opacity"), 0f, 1f, 1f))

        return when (type) {
            "rect" -> DesignElement(
                id = id, type = type, name = name, x = x, y = y,
                width = round2(numberIn(raw.opt("width"), 0f, MAX_DIMENSION, 100f)),
                height = round2(numberIn(raw.opt("height"), 0f, MAX_DIMENSION, 100f)),
                fill = fill, stroke = stroke, strokeWidth = strokeWidth, opacity = opacity
            )
            "ellipse" -> DesignElement(
                id = id, type = type, name = name, x = x, y = y,
                rx = round2(numberIn(raw.opt("rx"), 0f, MAX_DIMENSION, 50f)),
                ry = round2(numberIn(raw.opt("ry"), 0f, MAX_DIMENSION, 50f)),
                fill = fill, stroke = stroke, strokeWidth = strokeWidth, opacity = opacity
            )
            "path" -> {
                val d = cleanPath(raw.opt("d"))
                if (d.isEmpty()) return null
                DesignElement(
                    id = id, type = type, name = name, x = x, y = y, d = d,
                    fill = fill, stroke = stroke, strokeWidth = strokeWidth, opacity = opacity
                )
            }
            else -> {
                val anchor = raw.optString("textAnchor")
                DesignElement(
                    id = id, type = type, name = name, x = x, y = y,
                    text = raw.optString("text").take(MAX_TEXT_LENGTH),
                    fontSize = round2(numberIn(raw.opt("fontSize"), 1f, 1000f, 24f)),
                    fontWeight = numberIn(raw.opt("fontWeight"), 100f, 900f, 400f).roundToInt(),
                    fontFamily = cleanFamily(raw.opt("fontFamily")),
                    textAnchor = if (anchor == "middle" || anchor == "end") anchor else "start",
                    fill = fill, stroke = stroke, strokeWidth = strokeWidth, opacity = opacity
                )
            }
        }
    }

    /** Parse a design project. Throws IllegalArgumentException on invalid input. */
    fun parse(code: String): DesignProject {
        val raw = try {
            JSONObject(code)
        } catch (_: Exception) {
            throw IllegalArgumentException("Design invalide : le texte n’est pas un JSON lisible.")
        }
        if (raw.has("format") && raw.optString("format") != FORMAT) {
            throw IllegalArgumentException("Design invalide : format inconnu.")
        }
        val elementsRaw = raw.optJSONArray("elements")
            ?: throw IllegalArgumentException("Design invalide : la liste « elements » est manquante.")
        if (elementsRaw.length() > MAX_ELEMENTS) {
            throw IllegalArgumentException("Design trop complexe : $MAX_ELEMENTS éléments maximum.")
        }
        val canvasRaw = raw.optJSONObject("canvas") ?: JSONObject()
        val width = numberIn(canvasRaw.opt("width"), 1f, MAX_DIMENSION, 512f).roundToInt()
        val height = numberIn(canvasRaw.opt("height"), 1f, MAX_DIMENSION, 512f).roundToInt()
        val bgRaw = canvasRaw.opt("background")
        val background = if (bgRaw == null || bgRaw == JSONObject.NULL) null else safeColor(bgRaw, "#000000")
        val used = mutableSetOf<String>()
        val elements = mutableListOf<DesignElement>()
        for (i in 0 until elementsRaw.length()) {
            normalizeElement(elementsRaw.opt(i), i, used)?.let { elements.add(it) }
        }
        if (elements.isEmpty() && elementsRaw.length() > 0) {
            throw IllegalArgumentException("Design invalide : aucun élément reconnu (rect, ellipse, path, text).")
        }
        val title = raw.optString("title").trim().take(120).ifEmpty { "Sans titre" }
        return DesignProject(title = title, canvas = DesignCanvas(width, height, background), elements = elements)
    }

    fun tryParse(code: String): DesignProject? = runCatching { parse(code) }.getOrNull()

    /** Readable title from a design JSON block ("" when unreadable). */
    fun title(code: String): String {
        val project = tryParse(code) ?: return ""
        return if (project.title == "Sans titre") "" else project.title
    }

    private fun elementJson(element: DesignElement): JSONObject {
        val json = JSONObject()
        json.put("id", element.id)
        json.put("type", element.type)
        if (element.name.isNotEmpty()) json.put("name", element.name)
        json.put("x", element.x.toDouble())
        json.put("y", element.y.toDouble())
        when (element.type) {
            "rect" -> {
                json.put("width", element.width.toDouble())
                json.put("height", element.height.toDouble())
            }
            "ellipse" -> {
                json.put("rx", element.rx.toDouble())
                json.put("ry", element.ry.toDouble())
            }
            "path" -> json.put("d", element.d)
            "text" -> {
                json.put("text", element.text)
                json.put("fontSize", element.fontSize.toDouble())
                json.put("fontWeight", element.fontWeight)
                json.put("fontFamily", element.fontFamily)
                json.put("textAnchor", element.textAnchor)
            }
        }
        json.put("fill", element.fill)
        if (element.stroke != null && element.stroke != "none") {
            json.put("stroke", element.stroke)
            json.put("strokeWidth", element.strokeWidth.toDouble())
        }
        if (element.opacity < 1f) json.put("opacity", element.opacity.toDouble())
        return json
    }

    /** Stable JSON text stored in the message fence / exported project file. */
    fun serialize(project: DesignProject): String {
        val root = JSONObject()
        root.put("format", FORMAT)
        root.put("version", VERSION)
        root.put("title", project.title)
        val canvas = JSONObject()
        canvas.put("width", project.canvas.width)
        canvas.put("height", project.canvas.height)
        if (project.canvas.background != null) canvas.put("background", project.canvas.background) else canvas.put("background", JSONObject.NULL)
        root.put("canvas", canvas)
        val elements = JSONArray()
        project.elements.forEach { elements.put(elementJson(it)) }
        root.put("elements", elements)
        return root.toString(2)
    }

    private fun paintAttributes(element: DesignElement): String {
        val parts = mutableListOf("fill=\"${escapeXml(element.fill)}\"")
        val stroke = element.stroke
        if (!stroke.isNullOrEmpty() && stroke != "none") {
            parts.add("stroke=\"${escapeXml(stroke)}\"")
            parts.add("stroke-width=\"${formatNumber(element.strokeWidth)}\"")
        }
        if (element.opacity < 1f) parts.add("opacity=\"${formatNumber(element.opacity)}\"")
        return parts.joinToString(" ")
    }

    private fun formatNumber(value: Float): String {
        return if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()
    }

    /** One SVG element for a design element, tagged with data-oh-el for selection. */
    fun elementToSvg(element: DesignElement): String {
        val tag = "data-oh-el=\"${escapeXml(element.id)}\""
        val paint = paintAttributes(element)
        return when (element.type) {
            "rect" -> "<rect $tag x=\"${formatNumber(element.x)}\" y=\"${formatNumber(element.y)}\" " +
                "width=\"${formatNumber(element.width)}\" height=\"${formatNumber(element.height)}\" $paint />"
            "ellipse" -> "<ellipse $tag cx=\"${formatNumber(element.x)}\" cy=\"${formatNumber(element.y)}\" " +
                "rx=\"${formatNumber(element.rx)}\" ry=\"${formatNumber(element.ry)}\" $paint />"
            "path" -> {
                val transform = if (element.x != 0f || element.y != 0f) {
                    " transform=\"translate(${formatNumber(element.x)} ${formatNumber(element.y)})\""
                } else ""
                "<path $tag d=\"${escapeXml(element.d)}\"$transform $paint />"
            }
            else -> "<text $tag x=\"${formatNumber(element.x)}\" y=\"${formatNumber(element.y)}\" " +
                "font-size=\"${formatNumber(element.fontSize)}\" font-weight=\"${element.fontWeight}\" " +
                "font-family=\"${escapeXml(element.fontFamily)}\" text-anchor=\"${element.textAnchor}\" " +
                "$paint>${escapeXml(element.text)}</text>"
        }
    }

    /** Standalone SVG export (transparent unless the canvas has a background). */
    fun toSvg(project: DesignProject): String {
        val width = project.canvas.width
        val height = project.canvas.height
        val lines = mutableListOf<String>()
        lines.add("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"$width\" height=\"$height\" viewBox=\"0 0 $width $height\">")
        lines.add("  <title>${escapeXml(project.title)}</title>")
        val bg = project.canvas.background
        if (bg != null) lines.add("  <rect width=\"$width\" height=\"$height\" fill=\"${escapeXml(bg)}\" />")
        project.elements.forEach { lines.add("  ${elementToSvg(it)}") }
        lines.add("</svg>")
        return lines.joinToString("\n")
    }

    /** Checkerboard preview page used by the inline preview and the editor. */
    fun previewDocument(project: DesignProject): String {
        return "<!doctype html><html><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<style>html,body{margin:0;height:100%;display:grid;place-items:center;" +
            "background:#fff;background-image:linear-gradient(45deg,#ececec 25%,transparent 25%)," +
            "linear-gradient(-45deg,#ececec 25%,transparent 25%),linear-gradient(45deg,transparent 75%,#ececec 75%)," +
            "linear-gradient(-45deg,transparent 75%,#ececec 75%);background-size:16px 16px;" +
            "background-position:0 0,0 8px,8px -8px,-8px 0}" +
            "svg{max-width:100%;max-height:100%;box-shadow:0 1px 8px #0002}</style></head><body>" +
            toSvg(project) +
            "</body></html>"
    }

    /** File slug for exports: "logo-chaussettes.ohdesign.json", ".svg", ".png". */
    fun fileBase(title: String): String {
        val base = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFD)
            .replace(Regex("[\\u0300-\\u036f]"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(48)
        return base.ifEmpty { "design" }
    }

    fun fileName(project: DesignProject, ext: String): String = "${fileBase(project.title)}.$ext"

    /** Human label for the element list. */
    fun elementLabel(element: DesignElement): String {
        if (element.name.isNotEmpty()) return element.name
        if (element.type == "text") return "“${element.text.take(24)}”"
        return element.type
    }

    /* ── pure editing operations ── */

    fun updateElement(project: DesignProject, id: String, transform: (DesignElement) -> DesignElement): DesignProject =
        project.copy(elements = project.elements.map { if (it.id == id) transform(it).copy(id = it.id) else it })

    fun moveElement(project: DesignProject, id: String, dx: Float, dy: Float): DesignProject =
        updateElement(project, id) { it.copy(x = round2(it.x + dx), y = round2(it.y + dy)) }

    fun removeElement(project: DesignProject, id: String): DesignProject =
        project.copy(elements = project.elements.filterNot { it.id == id })
}

data class DesignElement(
    val id: String,
    val type: String,
    val name: String = "",
    val x: Float,
    val y: Float,
    val width: Float = 100f,
    val height: Float = 100f,
    val rx: Float = 50f,
    val ry: Float = 50f,
    val d: String = "",
    val text: String = "",
    val fontSize: Float = 24f,
    val fontWeight: Int = 400,
    val fontFamily: String = "sans-serif",
    val textAnchor: String = "start",
    val fill: String = "#000000",
    val stroke: String? = null,
    val strokeWidth: Float = 1f,
    val opacity: Float = 1f
)

data class DesignCanvas(val width: Int, val height: Int, val background: String? = null)

data class DesignProject(
    val title: String,
    val canvas: DesignCanvas,
    val elements: List<DesignElement>
)
