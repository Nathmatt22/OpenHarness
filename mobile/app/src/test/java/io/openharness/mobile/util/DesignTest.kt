package io.openharness.mobile.util

import io.openharness.mobile.data.Prompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the vector design format shared with the desktop build. */
class DesignTest {
    private val sample = """
        {
          "format": "openharness-design",
          "version": 1,
          "title": "Logo Chaussettes",
          "canvas": { "width": 512, "height": 512, "background": null },
          "elements": [
            { "id": "fond", "name": "Fond", "type": "rect", "x": 0, "y": 0, "width": 512, "height": 512, "fill": "#f4efe6" },
            { "id": "chaussette", "type": "path", "x": 40, "y": 60, "d": "M0 0 L120 0 L120 200 L0 200 Z", "fill": "#d97757" },
            { "id": "boule", "type": "ellipse", "x": 300, "y": 120, "rx": 42, "ry": 42, "fill": "#1f2937", "opacity": 0.5 },
            { "id": "titre", "type": "text", "x": 256, "y": 430, "text": "CHAUSSETTES & Cie", "fontSize": 36, "fontWeight": 700, "textAnchor": "middle", "fill": "#1f2937" }
          ]
        }
    """.trimIndent()

    @Test
    fun readsEveryElementSeparately() {
        val project = Design.parse(sample)
        assertEquals("Logo Chaussettes", project.title)
        assertEquals(512, project.canvas.width)
        assertNull(project.canvas.background)
        assertEquals(listOf("fond", "chaussette", "boule", "titre"), project.elements.map { it.id })
        assertEquals("#1f2937", project.elements[2].fill)
        assertEquals("CHAUSSETTES & Cie", project.elements[3].text)
    }

    @Test
    fun roundTripsThroughSerialize() {
        val project = Design.parse(sample)
        assertEquals(project, Design.parse(Design.serialize(project)))
    }

    @Test
    fun rejectsInvalidDocuments() {
        assertNull(Design.tryParse("pas du json"))
        assertNull(Design.tryParse("[]"))
        assertNull(Design.tryParse("""{"format":"autre","elements":[]}"""))
        assertNull(Design.tryParse("""{"format":"openharness-design"}"""))
        assertNull(Design.tryParse("""{"elements":[{"type":"path"}]}"""))
    }

    @Test
    fun repairsMissingOrDuplicateIds() {
        val project = Design.parse(
            """{"elements":[{"type":"rect","x":10,"y":20},{"id":"dup","type":"rect","x":1,"y":2,"width":3,"height":4},{"id":"dup","type":"ellipse","x":5,"y":6},{"type":"image","src":"x.png"}]}"""
        )
        assertEquals("Sans titre", project.title)
        assertEquals(512, project.canvas.width)
        assertEquals(listOf("el-1", "dup", "el-3"), project.elements.map { it.id })
        assertEquals("#000000", project.elements[0].fill)
        assertEquals(100f, project.elements[0].width)
    }

    @Test
    fun sanitisesColoursAndPaths() {
        assertEquals("#ff00aa", Design.safeColor("#ff00aa", "#000"))
        assertEquals("rgb(10, 20, 30)", Design.safeColor("rgb(10, 20, 30)", "#000"))
        assertEquals("rebeccapurple", Design.safeColor("rebeccapurple", "#000"))
        assertEquals("#000", Design.safeColor("\" onload=\"alert(1)", "#000"))
        val project = Design.parse(
            """{"canvas":{"width":100,"height":100,"background":"red; x"},"elements":[{"id":"bad","type":"path","d":"\"><script>x</script>"},{"id":"a","type":"rect","fill":"\" onmouseover=\"x","stroke":"javascript:1"}]}"""
        )
        assertEquals("#000000", project.elements[0].fill)
        assertNull(project.elements[0].stroke)
        assertEquals("#000000", project.canvas.background)
        assertFalse(Design.toSvg(project).contains("onmouseover"))
    }

    @Test
    fun movesUpdatesAndRemovesOneElement() {
        val project = Design.parse(sample)
        val moved = Design.moveElement(project, "boule", 10f, -5f)
        assertEquals(310f, moved.elements[2].x)
        assertEquals(115f, moved.elements[2].y)
        assertEquals(project.elements[0], moved.elements[0])

        val recoloured = Design.updateElement(moved, "boule") { it.copy(fill = "#ff0000") }
        assertEquals("#ff0000", recoloured.elements[2].fill)

        val retitled = Design.updateElement(recoloured, "titre") { it.copy(text = "NOUVEAU") }
        assertEquals("NOUVEAU", retitled.elements[3].text)
        assertEquals("“NOUVEAU”", Design.elementLabel(retitled.elements[3]))

        val removed = Design.removeElement(retitled, "fond")
        assertEquals(listOf("chaussette", "boule", "titre"), removed.elements.map { it.id })
        assertEquals("Fond", Design.elementLabel(retitled.elements[0]))
    }

    @Test
    fun exportsStandaloneSvgWithOneNodePerElement() {
        val svg = Design.toSvg(Design.parse(sample))
        assertTrue(svg.contains("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"512\" height=\"512\" viewBox=\"0 0 512 512\">"))
        assertTrue(svg.contains("data-oh-el=\"fond\" x=\"0\" y=\"0\" width=\"512\" height=\"512\" fill=\"#f4efe6\""))
        assertTrue(svg.contains("data-oh-el=\"chaussette\" d=\"M0 0 L120 0 L120 200 L0 200 Z\" transform=\"translate(40 60)\" fill=\"#d97757\""))
        assertTrue(svg.contains("data-oh-el=\"boule\" cx=\"300\" cy=\"120\" rx=\"42\" ry=\"42\" fill=\"#1f2937\" opacity=\"0.5\""))
        assertTrue(svg.contains(">CHAUSSETTES &amp; Cie</text>"))
    }

    @Test
    fun drawsBackgroundOnlyWhenSet() {
        val base = Design.parse(sample)
        val project = base.copy(canvas = DesignCanvas(200, 100, "#ffffff"))
        val svg = Design.toSvg(project)
        assertTrue(svg.contains("<rect width=\"200\" height=\"100\" fill=\"#ffffff\" />"))
        assertTrue(svg.contains("viewBox=\"0 0 200 100\""))
        assertFalse(Design.toSvg(project.copy(canvas = DesignCanvas(200, 100, null))).contains("<rect width=\"200\" height=\"100\""))
    }

    @Test
    fun escapesTextAndBuildsFileNames() {
        val project = Design.parse(sample)
        val escaped = Design.toSvg(Design.updateElement(project, "titre") { it.copy(text = "<b>\"x\" & y</b>") })
        assertTrue(escaped.contains("&lt;b&gt;&quot;x&quot; &amp; y&lt;/b&gt;"))
        assertFalse(escaped.contains("<b>"))

        assertEquals("logo-chaussettes.ohdesign.json", Design.fileName(project, "ohdesign.json"))
        assertEquals("logo-chaussettes.svg", Design.fileName(project, "svg"))
        assertEquals("logo-chaussettes.png", Design.fileName(project, "png"))
        assertEquals("ete-2026.svg", Design.fileName(project.copy(title = "Été ★ 2026"), "svg"))
        assertEquals("design.svg", Design.fileName(project.copy(title = ""), "svg"))
    }

    @Test
    fun previewDocumentIsScriptFree() {
        val html = Design.previewDocument(Design.parse(sample))
        assertTrue(html.contains("<!doctype html>"))
        assertTrue(html.contains("<svg xmlns=\"http://www.w3.org/2000/svg\""))
        assertFalse(html.contains("<script"))
    }

    @Test
    fun artifactsDetectDesignBlocks() {
        val answer = "Voici un logo :\n```ohdesign\n$sample\n```\n"
        val parts = Artifacts.extract(answer)
        val artifact = parts.filterIsInstance<MessagePart.Artifact>().firstOrNull()
        assertNotNull(artifact)
        artifact!!
        assertEquals("design", artifact.lang)
        assertEquals("Logo Chaussettes", artifact.title)
        val doc = Artifacts.document(artifact)
        assertTrue(doc.contains("data-oh-el=\"boule\""))
        assertFalse(doc.contains("<script"))
        val broken = Artifacts.document(artifact.copy(code = "pas du json"))
        assertTrue(broken.contains("Design invalide"))
    }

    @Test
    fun detectsEveryKindOfDesignRequest() {
        val designs = listOf(
            "fais un logo pour une marque de chaussettes",
            "fais-moi un croquis d’interface de shop Minecraft",
            "génère une maquette de site web pour une boutique",
            "draw a wireframe of a mobile shop ui",
            "crée une bannière pour ma chaîne",
            "fais une affiche de concert",
            "Make a UI mockup for a dashboard"
        )
        designs.forEach { assertTrue(it, Design.isDesignRequest(it)) }
    }

    @Test
    fun ignoresNormalQuestionsToolsAndCodeTasks() {
        val others = listOf(
            "explique-moi le fonctionnement de HTTP",
            "écris un script Python qui trie une liste",
            "fais une calculatrice en HTML",
            "crée un site web avec un formulaire de contact",
            "affiche le contenu du dossier",
            "ajoute une icône au bouton"
        )
        others.forEach { assertFalse(it, Design.isDesignRequest(it)) }
    }

    @Test
    fun flagsHtmlOrSvgAnswersForDesignCorrection() {
        val html = "Voici la boutique :\n```html\n<h1>Shop</h1>\n```"
        val svg = "```svg\n<svg></svg>\n```"
        val design = "```ohdesign\n$sample\n```"
        assertEquals(listOf("html"), Artifacts.artifactLanguages(html))
        assertTrue(Design.needsDesignCorrection(html))
        assertTrue(Design.needsDesignCorrection(svg))
        assertFalse(Design.needsDesignCorrection(design))
        assertFalse(Design.needsDesignCorrection("Réponse en texte seul."))
    }

    @Test
    fun promptsRouteInterfaceSketchesToDesign() {
        assertTrue(Prompts.responseStyle.contains("PRIORITÉ DESIGN"))
        assertTrue(Prompts.responseStyle.contains("croquis"))
        assertTrue(Prompts.responseStyle.contains("jamais pour un design"))
        assertTrue(Prompts.designTurnRule.contains("jamais avec un bloc ```html"))
        assertTrue(Prompts.designCorrectionPrompt.contains("```ohdesign"))
    }
}
