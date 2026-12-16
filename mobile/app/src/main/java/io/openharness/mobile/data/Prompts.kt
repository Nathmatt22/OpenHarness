package io.openharness.mobile.data

/**
 * Rules appended to every agent's system prompt, mirroring RESPONSE_STYLE in
 * electron/main.ts. The artifact rule is deliberately narrow: an artifact is
 * only produced when the user explicitly asks for a page, a visual or a
 * preview; a normal answer stays text. Home-screen widgets have their own
 * format (a ```widget JSON block) and are only produced on explicit request.
 */
object Prompts {
    val responseStyle: String = listOf(
        "Un artefact est un bloc ```html (ou ```svg) que l’application affiche avec un aperçu. " +
            "Ne produis un artefact que si l’utilisateur demande explicitement une page, une interface, " +
            "un visuel ou un aperçu. Pour tout le reste — question, explication, calcul, texte, analyse, " +
            "code à intégrer dans un projet — réponds normalement en texte, sans bloc ```html ni ```svg.",
        "Quand l’utilisateur demande explicitement une interface, une page, un visuel ou un petit outil " +
            "(chronomètre, calculatrice, tableau de bord, jeu simple…), réponds avec UN seul bloc ```html " +
            "autonome : HTML, CSS et JavaScript dans le même fichier. N’utilise ni React, ni JSX/TSX, " +
            "ni Tailwind CDN, ni aucune dépendance externe. Un court texte autour du bloc suffit.",
        "Si l’utilisateur demande explicitement du React, fournis le composant en ```jsx ; n’ajoute un " +
            "aperçu ```html que s’il le demande.",
        "Un widget d’écran d’accueil Android suit la règle « Widget Android » ci-dessous " +
            "(bloc ```widget) : ne le remplace jamais par un bloc ```html."
    ).joinToString("\n")

    /**
     * Widget rule for the phone app. Device facts are passed in so the model
     * picks formats that fit the phone (Android version, language, 12/24 h)
     * instead of guessing.
     */
    fun widgetGuide(
        androidVersion: String,
        sdkInt: Int,
        locale: String,
        is24Hour: Boolean,
        installedNames: List<String> = emptyList()
    ): String {
        val hour = if (is24Hour) "24 h" else "12 h"
        val installedRule = if (installedNames.isEmpty()) "" else
            "Widgets déjà enregistrés sur ce téléphone : " +
                installedNames.joinToString(", ") { "« $it »" } +
                ". Pour modifier l’un d’eux, reprends exactement son name."
        val example = """
            {"name":"Journée","background":{"colors":["#14161D","#0E1015"],"direction":"vertical"},"radius":20,"border":{"color":"#2A2E37","width":1},"padding":12,"blocks":[{"type":"lines","lines":[{"type":"time","format":"HH:mm","size":34,"color":"#FFFFFF","bold":true},{"type":"date","format":"EEE d MMM","size":11,"color":"#9FB7FF","gap":4}]},{"type":"field","key":"note","label":"Note du jour","placeholder":"Écrire…","color":"#E6E8EC","accentColor":"#4FD8BF"},{"type":"counter","key":"water","label":"Verres d’eau","value":0,"min":0,"max":12,"step":1,"color":"#FFFFFF","accentColor":"#4FD8BF"},{"type":"todo","title":"À faire","items":["Acheter du pain","Appeler Léa"],"titleColor":"#FFFFFF","itemColor":"#E6E8EC","doneColor":"#7A8291","accentColor":"#4FD8BF","textSize":13}]}
        """.trimIndent()
        return listOf(
            "Widget Android : si l’utilisateur demande explicitement un widget pour l’écran d’accueil " +
                "du téléphone, ne produis ni bloc ```html ni ```svg. Réponds avec UN seul bloc ```widget " +
                "dont le contenu est un objet JSON pur, sans commentaire ni texte dans le bloc.",
            "Appareil : Android $androidVersion (API $sdkInt), langue $locale, heure affichée au format " +
                "$hour. L’application dessine le widget et rafraîchit l’heure chaque minute : n’utilise " +
                "pas de secondes.",
            installedRule,
            "Un widget peut réunir PLUSIEURS fonctionnalités dans un même widget : ne le limite pas à " +
                "une seule horloge ou une seule to-do. Structure : {name, background, radius, border, " +
                "padding, blocks}. blocks est un tableau de 1 à 6 blocs, affichés de haut en bas dans " +
                "cet ordre : lines (au plus 1), field (au plus 2), counter (au plus 2), todo (au plus 1). " +
                "Demande plusieurs choses (horloge, note, compteur, tâches…) : mets-les dans les blocs " +
                "du même widget.",
            "Types de blocs :\n" +
                "1) lines — lignes en lecture seule (heure, date, texte). Le bloc est " +
                "{\"type\":\"lines\",\"align\":\"center\",\"lines\":[...]}. Chaque ligne : type " +
                "\"time\" (heure actuelle), \"date\" (date actuelle) ou \"text\" (texte fixe dans text) ; " +
                "format : motif SimpleDateFormat sans secondes (ex. \"HH:mm\", \"EEE d MMM\") ; size en sp ; " +
                "color et glow (halo optionnel) en #RRGGBB ou #AARRGGBB ; font \"sans\", \"light\", " +
                "\"condensed\", \"serif\", \"mono\" ou \"cursive\" ; bold, italic ; letterSpacing en em ; " +
                "gap en dp au-dessus de la ligne. 1 à 6 lignes par bloc.\n" +
                "2) field — champ de texte. {\"type\":\"field\",\"key\":\"note\",\"label\":\"Note\", " +
                "\"placeholder\":\"Écrire…\",\"value\":\"\",\"color\":\"#E6E8EC\",\"accentColor\":\"#4FD8BF\"," +
                "\"font\":\"sans\",\"textSize\":14}. Un widget Android ne peut pas contenir de champ " +
                "éditable directement : toucher le champ ouvre une petite fenêtre de saisie de " +
                "l’application, et le texte tapé est enregistré et affiché dans le widget. key : " +
                "identifiant court unique (a-z, 0-9, _) ; label : titre au-dessus du texte ; value : " +
                "texte initial.\n" +
                "3) counter — compteur avec boutons − et +. {\"type\":\"counter\",\"key\":\"water\"," +
                "\"label\":\"Verres d’eau\",\"value\":0,\"min\":0,\"max\":12,\"step\":1,\"unit\":\"\", " +
                "\"color\":\"#FFFFFF\",\"accentColor\":\"#4FD8BF\",\"font\":\"sans\",\"textSize\":14}. " +
                "Chaque appui sur − ou + change le nombre (step, borné par min et max), enregistré dans " +
                "le widget ; unit est affiché après le nombre (ex. \"%\", \"ml\").\n" +
                "4) todo — liste de tâches défilante. {\"type\":\"todo\",\"title\":\"À faire\",\"items\": " +
                "[\"Tâche 1\",\"Tâche 2\"],\"titleColor\":\"#FFFFFF\",\"itemColor\":\"#E6E8EC\"," +
                "\"doneColor\":\"#7A8291\",\"accentColor\":\"#4FD8BF\",\"font\":\"sans\",\"textSize\":14}. " +
                "Le bouton + ouvre la fenêtre de saisie pour ajouter une tâche ; toucher une tâche la " +
                "coche ou la décoche. items : 0 à 20 tâches initiales courtes. Le bloc todo prend la " +
                "place restante en bas du widget.",
            "Règles générales :\n" +
                "- background : une couleur \"#RRGGBB\", ou {\"colors\":[1 à 3 couleurs]," +
                "\"direction\":\"vertical\"|\"horizontal\"|\"diagonal\"}.\n" +
                "- radius : coins arrondis en dp (999 = cercle ou pilule) ; padding : marge intérieure en " +
                "dp ; border optionnel (color, width en dp).\n" +
                "- align (\"start\"|\"center\"|\"end\"), valign (\"top\"|\"center\"|\"bottom\"), font, " +
                "textSize, itemColor, titleColor, doneColor et accentColor au niveau racine servent de " +
                "valeurs par défaut aux blocs.\n" +
                "- Le widget fait environ 250×110 dp et peut être redimensionné : reste lisible et " +
                "compact. Plusieurs blocs : réduis les tailles (horloge 28–34 sp, textes 11–14 sp) et " +
                "limite lines à 2 ou 3 lignes.\n" +
                "- N’invente pas d’autres types de blocs que lines, field, counter et todo, ni de code : " +
                "seuls ces blocs existent dans l’application. Pour une saisie, utilise field ; pour une " +
                "valeur qui change, counter ; pour une liste, todo ; pour un affichage, lines.",
            "Exemple complet (horloge + champ de texte + compteur + to-do dans un seul widget) :\n" + example,
            "Quand l’utilisateur demande de modifier un widget existant (couleurs, taille, texte, heure, " +
                "tâches, blocs…), réponds avec un nouveau bloc ```widget complet du même widget : garde " +
                "EXACTEMENT le même name que le widget d’origine, même si son apparence ou son titre " +
                "change. L’application écrase alors l’ancien widget au lieu d’en créer un autre. Pour un " +
                "widget vraiment nouveau (autre rôle), choisis un nouveau name. Un court texte autour du " +
                "bloc suffit."
        ).filter { it.isNotBlank() }.joinToString("\n\n")
    }
}
