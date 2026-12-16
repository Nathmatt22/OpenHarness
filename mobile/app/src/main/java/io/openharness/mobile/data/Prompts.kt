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
                "une seule fonction. Structure : {name, background, radius, border, " +
                "padding, blocks}. blocks est un tableau de 1 à 8 blocs, affichés de haut en bas dans " +
                "cet ordre : lines (au plus 1), field (au plus 2), counter (au plus 2), stopwatch " +
                "(au plus 1), animation (au plus 1), todo (au plus 1). Si l’utilisateur demande " +
                "plusieurs choses (par exemple une note ET un compteur), mets-les dans les blocs du " +
                "même widget.",
            "N’ajoute QUE les blocs demandés. N’ajoute JAMAIS de bloc lines avec l’heure ou la date " +
                "si l’utilisateur ne demande pas explicitement l’heure, la date ou un texte affiché : " +
                "un widget to-do, note, compteur ou chronomètre ne contient pas d’horloge par défaut. " +
                "N’ajoute pas non plus de titre, de texte décoratif ou de fonction en plus de ce qui a " +
                "été demandé. Le bloc lines ne sert que si l’utilisateur veut voir l’heure, la date ou " +
                "un texte fixe. De même, n’ajoute le bloc animation que si l’utilisateur demande une " +
                "animation ou un widget animé.",
            "Batterie : ne refuse jamais une fonctionnalité parce qu’elle pourrait consommer de la " +
                "batterie (chronomètre, compteur qui change souvent, heure qui défile…). L’application " +
                "met à jour les widgets de façon économe : le bloc stopwatch utilise le composant natif " +
                "Chronometer d’Android, qui défile chaque seconde dans le lanceur sans réveiller " +
                "l’application ; l’heure des blocs lines est rafraîchie par une alarme exacte une fois " +
                "par minute. Fais ce que l’utilisateur demande.",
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
                "4) stopwatch — chronomètre avec boutons ▶/II (démarrer ou mettre en pause) et ↺ (remise " +
                "à zéro). {\"type\":\"stopwatch\",\"key\":\"chrono\",\"label\":\"Chrono\"," +
                "\"color\":\"#FFFFFF\",\"accentColor\":\"#4FD8BF\",\"font\":\"sans\",\"textSize\":14}. " +
                "Le temps défile tout seul à la seconde grâce au composant natif Chronometer d’Android, " +
                "sans réveiller l’application. Pour un chronomètre ou un temps qui s’écoule à la seconde, " +
                "utilise toujours ce bloc, même si l’utilisateur demande aussi d’autres fonctions.\n" +
                "5) animation — bloc animé qui bouge tout seul dans le widget. Les widgets Android " +
                "PEUVENT être animés : ne dis jamais que les animations sont indisponibles, et ne " +
                "refuse jamais une demande de widget animé. Utilise ce bloc : l’application dessine " +
                "des images et le lanceur les fait défiler avec le composant natif ViewFlipper d’Android, " +
                "sans réveiller l’application (Android 12 et plus ; sur Android 7 à 11, une image fixe " +
                "est affichée). Forme : {\"type\":\"animation\",\"preset\":\"rainbow\",\"text\":\"Bonjour\"," +
                "\"color\":\"#FFFFFF\",\"accentColor\":\"#4FD8BF\",\"font\":\"sans\",\"textSize\":22," +
                "\"height\":52,\"interval\":110}. presets : \"pulse\" (texte ou point qui grossit et " +
                "rétrécit), \"heartbeat\" (cœur qui bat), \"bounce\" (texte qui rebondit), \"blink\" " +
                "(texte ou point qui clignote), \"rainbow\" (texte dont la couleur change), \"wave\" " +
                "(barres qui ondulent), \"spinner\" (cercle qui tourne), \"progress\" (barre qui avance), " +
                "\"dots\" (points qui sautent), \"sparkle\" (texte avec des étoiles qui scintillent). " +
                "text : texte ou emoji affiché par pulse, bounce, blink, rainbow et sparkle (facultatif) ; " +
                "height : hauteur du bloc en dp (28 à 140, défaut 52) ; interval : millisecondes entre " +
                "deux images (60 à 1000, défaut 110 ; plus petit = plus rapide). N’ajoute ce bloc que si " +
                "l’utilisateur demande une animation, un effet animé, quelque chose qui bouge ou un " +
                "widget animé.\n" +
                "6) todo — liste de tâches défilante. {\"type\":\"todo\",\"title\":\"À faire\",\"items\": " +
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
                "- Le widget est responsive : il s’adapte tout seul à sa taille quand l’utilisateur " +
                "l’agrandit ou le réduit (textes, lignes et blocs suivent la place disponible). N’indique " +
                "pas de dimensions fixes ; garde des tailles raisonnables (horloge 28–36 sp, textes " +
                "11–15 sp) et limite lines à 2 ou 3 lignes quand il y a plusieurs blocs.\n" +
                "- N’invente pas d’autres types de blocs que lines, field, counter, stopwatch, animation " +
                "et todo, ni de code : seuls ces blocs existent dans l’application. Pour une saisie, " +
                "utilise field ; pour une valeur qui change, counter ; pour un chronomètre, stopwatch ; " +
                "pour une animation, animation ; pour une liste, todo ; pour un affichage, lines.",
            "Exemple complet, pour le format uniquement (il contient un bloc lines parce que l’exemple " +
                "demande l’heure ; dans un autre widget, n’ajoute lines que si l’utilisateur demande " +
                "l’heure, la date ou un texte fixe) :\n" + example,
            "Quand l’utilisateur demande de modifier un widget existant (couleurs, taille, texte, heure, " +
                "tâches, blocs…), réponds avec un nouveau bloc ```widget complet du même widget : garde " +
                "EXACTEMENT le même name que le widget d’origine, même si son apparence ou son titre " +
                "change. L’application écrase alors l’ancien widget au lieu d’en créer un autre. Pour un " +
                "widget vraiment nouveau (autre rôle), choisis un nouveau name. Un court texte autour du " +
                "bloc suffit."
        ).filter { it.isNotBlank() }.joinToString("\n\n")
    }
}
