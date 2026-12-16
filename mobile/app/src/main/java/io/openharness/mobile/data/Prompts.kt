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
        return listOf(
            "Widget Android : si l’utilisateur demande explicitement un widget pour l’écran d’accueil " +
                "du téléphone (par exemple une horloge), ne produis ni bloc ```html ni ```svg. Réponds avec " +
                "UN seul bloc ```widget dont le contenu est un objet JSON pur, sans commentaire ni texte " +
                "dans le bloc.",
            "Appareil : Android $androidVersion (API $sdkInt), langue $locale, heure affichée au format " +
                "$hour. L’application dessine le widget et rafraîchit l’heure chaque minute : n’utilise " +
                "pas de secondes.",
            installedRule,
            "Deux sortes de widgets :\n" +
                "1) Affichage (kind absent ou \"display\", seuls name et lines sont obligatoires) : " +
                "{\"kind\":\"display\",\"name\":\"Nom court\",\"background\":{\"colors\":[\"#0B1026\"," +
                "\"#1B2A5E\"],\"direction\":\"vertical\"},\"radius\":20,\"border\":{\"color\":\"#4FF5FF\"," +
                "\"width\":2},\"padding\":12,\"align\":\"center\",\"valign\":\"center\",\"lines\":[" +
                "{\"type\":\"time\",\"format\":\"HH:mm\",\"size\":42,\"color\":\"#FFFFFF\",\"font\":\"sans\"," +
                "\"bold\":true,\"glow\":\"#4FF5FF\"},{\"type\":\"date\",\"format\":\"EEE d MMM\"," +
                "\"size\":12,\"color\":\"#9FB7FF\",\"gap\":6}]}\n" +
                "2) Liste de tâches interactive (kind \"todo\", lines inutile) : " +
                "{\"kind\":\"todo\",\"name\":\"Ma to-do\",\"title\":\"À faire\"," +
                "\"items\":[\"Acheter du pain\",\"Appeler Léa\"],\"background\":{\"colors\":[\"#14161D\"," +
                "\"#0E1015\"],\"direction\":\"vertical\"},\"radius\":20,\"border\":{\"color\":\"#2A2E37\"," +
                "\"width\":1},\"titleColor\":\"#FFFFFF\",\"itemColor\":\"#E6E8EC\"," +
                "\"doneColor\":\"#7A8291\",\"accentColor\":\"#4FD8BF\",\"font\":\"sans\",\"textSize\":14}",
            "Règles pour display :\n" +
                "- background : une couleur \"#RRGGBB\", ou {\"colors\":[1 à 3 couleurs]," +
                "\"direction\":\"vertical\"|\"horizontal\"|\"diagonal\"}.\n" +
                "- radius : coins arrondis en dp (999 = cercle ou pilule) ; padding : marge intérieure en dp ; " +
                "border optionnel (color, width en dp).\n" +
                "- align : \"start\"|\"center\"|\"end\" ; valign : \"top\"|\"center\"|\"bottom\".\n" +
                "- lines : 1 à 6 lignes empilées. type : \"time\" (heure actuelle), \"date\" (date actuelle) " +
                "ou \"text\" (texte fixe dans text).\n" +
                "- format : motif SimpleDateFormat, sans secondes (ex. \"HH:mm\", \"h:mm a\", " +
                "\"EEEE d MMMM\", \"dd/MM/yyyy\").\n" +
                "- size en sp ; color et glow (halo optionnel) en #RRGGBB ou #AARRGGBB ; font : \"sans\", " +
                "\"light\", \"condensed\", \"serif\", \"mono\" ou \"cursive\" ; bold, italic ; " +
                "letterSpacing en em (ex. 0.1) ; gap en dp au-dessus de la ligne.\n" +
                "- Le widget s’affiche dans environ 250×110 dp et peut être redimensionné : garde le rendu " +
                "lisible, ne dépasse pas 6 lignes.",
            "Règles pour todo (widget interactif) :\n" +
                "- L’utilisateur ajoute une tâche avec le bouton + (une petite fenêtre de saisie s’ouvre) et " +
                "touche une tâche pour la cocher ou la décocher ; la liste défile.\n" +
                "- items : 0 à 20 tâches initiales courtes (chaque tâche est un texte). title : en-tête court.\n" +
                "- titleColor, itemColor, doneColor (tâches cochées), accentColor (bouton +), font et textSize " +
                "(10 à 28 sp) règlent le style ; background, radius et border fonctionnent comme pour display.\n" +
                "- N’invente pas d’autres genres de widgets interactifs (curseur, saisie directe, etc.) : " +
                "propose un widget todo ou un widget display.",
            "Quand l’utilisateur demande de modifier un widget existant (couleurs, taille, texte, heure, " +
                "tâches…), réponds avec un nouveau bloc ```widget complet du même widget : garde EXACTEMENT " +
                "le même name que le widget d’origine, même si son apparence ou son titre change. " +
                "L’application écrase alors l’ancien widget au lieu d’en créer un autre. Pour un widget " +
                "vraiment nouveau (autre rôle), choisis un nouveau name. Un court texte autour du bloc suffit."
        ).filter { it.isNotBlank() }.joinToString("\n\n")
    }
}
