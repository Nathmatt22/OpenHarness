package io.openharness.mobile.data

/**
 * Rules appended to every agent's system prompt, mirroring RESPONSE_STYLE in
 * electron/main.ts. The artifact rule is deliberately narrow: an artifact is
 * only produced when the user explicitly asks for a design, a page or an
 * interactive tool; a normal answer stays text. A design request always goes
 * to the ```ohdesign pipeline, never to a generated web page. Home-screen
 * widgets have their own format (a ```widget JSON block) and are only produced
 * on explicit request.
 */
object Prompts {
    /** Mandatory code contract (desktop CODE_GUIDE), added for Developer and code mode. */
    val codeGuide: String = listOf(
        "Contrat de code (obligatoire) :",
        "- Fournis toujours du code complet, syntaxiquement valide et directement exécutable : aucune troncature, aucun placeholder, aucun « … » ni commentaire « reste du code ».",
        "- HTML/CSS/JS : balises équilibrées, chaque règle CSS ouverte est fermée, chaque couleur est valide (#111111, rgb(...) ou nom) — jamais #text. Relis ton code avant de répondre.",
        "- Pour une page ou une démo visuelle, réponds avec UN seul bloc ```html autonome (HTML, CSS et JS ensemble), sans dépendance externe.",
        "- Préfère un code concis mais complet à un code long qui serait coupé.",
        "- La règle de brièveté ne s’applique pas au code : il doit être entier.",
        "- Décris en une ou deux phrases ce que tu vas faire avant d’écrire le code, puis donne le code.",
        "- Sur mobile, tu ne peux pas écrire de fichiers ni lancer de commandes : ne prétends jamais l’avoir fait et n’émets pas de lignes WRITE:, RUN: ou shell. Le protocole READ: ne sert que si un dossier de projet est fourni."
    ).joinToString("\n")

    val responseStyle: String = listOf(
        "Un artefact est un bloc ```ohdesign (design vectoriel), ```svg ou ```html (page ou outil " +
            "interactif) que l’application affiche avec un aperçu. " +
            "Ne produis un artefact que si l’utilisateur demande explicitement un visuel, un design, " +
            "une page ou un outil. Pour tout le reste — question, explication, calcul, texte, analyse, " +
            "code à intégrer dans un projet — réponds normalement en texte, sans bloc ```ohdesign, " +
            "```svg ni ```html.",
        "PRIORITÉ DESIGN : dès que l’utilisateur demande un design, un visuel ou une maquette — logo, " +
            "icône, illustration, affiche, poster, motif, bannière, identité visuelle, croquis, " +
            "wireframe, maquette ou mockup d’interface, d’écran, d’application, de site web ou de " +
            "boutique (jeu, Minecraft, etc.) — réponds avec UN seul bloc ```ohdesign : du JSON " +
            "OpenHarness Design, jamais une page, un site web, du HTML/CSS/JS, un SVG monolithique ni " +
            "une image aplatie. C’est vrai même si la demande contient les mots « interface », " +
            "« site », « page », « application », « écran », « boutique » ou « accueil » : un croquis " +
            "ou une maquette d’interface reste un design. Chaque forme, tracé, texte et couleur est un " +
            "élément séparé et modifiable.",
        "Format ```ohdesign : {\"format\":\"openharness-design\",\"version\":1,\"title\":\"…\"," +
            "\"canvas\":{\"width\":512,\"height\":512,\"background\":null},\"elements\":[…]}. " +
            "background null = fond transparent. Choisis un canvas adapté au sujet : 512×512 pour un " +
            "logo, 390×844 pour un écran de téléphone, 1280×800 pour une page ou une interface. " +
            "Chaque élément a un id unique et un type : " +
            "\"rect\" (x, y = coin haut gauche, width, height), \"ellipse\" (x, y = centre, rx, ry), " +
            "\"path\" (d en coordonnées locales, x, y = translation) ou \"text\" (x, y, text, fontSize, " +
            "fontWeight, fontFamily, textAnchor start|middle|end). Champs communs : fill, stroke, " +
            "strokeWidth, opacity, name. Exemple : {\"id\":\"fond\",\"type\":\"rect\",\"x\":0,\"y\":0," +
            "\"width\":512,\"height\":512,\"fill\":\"#f4efe6\"} ; {\"id\":\"titre\",\"type\":\"text\"," +
            "\"x\":256,\"y\":430,\"text\":\"CHAUSSETTES\",\"fontSize\":36,\"fontWeight\":700," +
            "\"textAnchor\":\"middle\",\"fill\":\"#1f2937\"}. Utilise des couleurs hexadécimales, " +
            "des ids lisibles et des formes simples bien séparées. Un court texte autour du bloc suffit.",
        "Le bloc ```html est réservé aux pages et outils réellement interactifs demandés comme tels " +
            "(page web fonctionnelle, chronomètre, calculatrice, tableau de bord, jeu simple…) — " +
            "jamais pour un design, un logo, une affiche, un croquis, une maquette, un wireframe ou un " +
            "mockup d’interface. Dans ce cas, réponds avec UN seul bloc ```html autonome : HTML, CSS " +
            "et JavaScript dans le même fichier. N’utilise ni React, ni JSX/TSX, ni Tailwind CDN, ni " +
            "aucune dépendance externe. Un court texte autour du bloc suffit.",
        "Si l’utilisateur demande explicitement du React, fournis le composant en ```jsx ; n’ajoute un " +
            "aperçu ```html que s’il le demande.",
        "Un widget d’écran d’accueil Android suit la règle « Widget Android » ci-dessous " +
            "(bloc ```widget) : ne le remplace jamais par un bloc ```html.",
        "Exception brièveté : quand tu écris du code, un fichier ou une page, réponds avec du code complet et entier, même si la réponse est longue."
    ).joinToString("\n")

    /** Extra system rule for a turn whose request is a design (never a web page). */
    val designTurnRule: String = listOf(
        "Règle prioritaire pour cette demande : l’utilisateur demande un DESIGN (logo, illustration, " +
            "affiche, motif, icône, croquis ou maquette d’interface, wireframe, mockup, design " +
            "d’application, de page ou de site web, etc.).",
        "Réponds avec UN seul bloc ```ohdesign au format OpenHarness Design, jamais avec un bloc " +
            "```html, ```svg, du CSS ou une page/un site web, même fonctionnel. Un croquis ou une " +
            "maquette d’interface se dessine avec des éléments séparés (rect, ellipse, path, text) " +
            "dans un canvas adapté (par exemple 390×844 pour un écran de téléphone, 1280×800 pour " +
            "une page).",
        "Un court texte autour du bloc suffit."
    ).joinToString("\n")

    /** Sent once when a design turn produced HTML/SVG instead of ```ohdesign. */
    const val designCorrectionPrompt: String = "Correction obligatoire : ta réponse précédente n’est " +
        "pas au format design. La demande de l’utilisateur porte sur un design. Ne produis ni page " +
        "HTML, ni site web, ni SVG monolithique. Réponds uniquement avec UN bloc ```ohdesign complet " +
        "en JSON OpenHarness Design, éditable dans l’éditeur de designs."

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
        val canvasGuide = """
            6) canvas — dessin libre et animation personnalisée. C’est le bloc le plus libre : utilise-le pour tout ce que les autres blocs ne savent pas faire (personnage, fusée, planète, étoiles, néon, jauge, graphique, cadre dessiné, scène animée, texte stylé, logo…). N’aie pas peur de l’utiliser : tu peux dessiner ce que tu veux et l’animer. Forme : {"type":"canvas","key":"art","height":60,"box":[100,40],"frames":12,"interval":110,"draw":[...]}.
            - box : [largeur, hauteur] du repère de dessin (défaut [100,40]) ; le dessin est mis à l’échelle et centré dans le bloc, sans déformation. x, y et les tailles utilisent ce repère (pas des dp).
            - height : hauteur du bloc en dp (24 à 220, défaut 60) ; frames : nombre d’images de la boucle (1 à 24, défaut 12 ; 1 = image fixe) ; interval : millisecondes entre deux images (60 à 1000, défaut 110 ; plus petit = plus rapide).
            - draw : 1 à 80 formes. Propriétés communes : shape, color (remplissage), stroke (contour), strokeWidth, alpha, rot ou rotation (degrés), dx, dy (déplacement), s ou scale (échelle), fade, hue (décalage de teinte en degrés). Couleurs #RRGGBB ou #AARRGGBB.
            - Formes : "rect" ou "roundrect" : x,y = centre (défaut centre du box), w, h, radius ou corner ; "circle" : x,y = centre, r ; "oval" : x,y = centre, w, h ; "line" : x1,y1,x2,y2 ; "arc" : x,y = centre, r, start, sweep (degrés) ; "text" : x,y = centre, text, size (défaut 12), color, font, bold, italic, align ("start"|"center"|"end") ; "path" : soit "path":"M x y L x y C ... Z" (commandes M,L,H,V,C,Q,Z ; majuscules = absolu, minuscules = relatif), soit "points":[[x,y],...] avec "closed":true/false ; remplissage avec color, contour avec stroke.
            - Animation : ajoute "anim":{...} sur une forme pour animer ses propriétés en boucle. Chaque canal : [départ, arrivée] (interpolation linéaire sur la boucle) ou [[temps 0..1, valeur], ...] pour des images clés (ex. rebond : "dy":[[0,0],[0.5,-8],[1,0]]). Canaux animables : x, y, x1, y1, x2, y2, w, h, r, size, start, sweep, alpha, rot, dx, dy, s, fade, hue. Un canvas avec des formes animées boucle tout seul dans le widget.
            - Exemple de canvas animé (fusée qui décolle, lune qui change de couleur) : {"type":"canvas","key":"space","height":84,"box":[100,40],"frames":12,"interval":100,"draw":[{"shape":"circle","x":84,"y":12,"r":6,"color":"#FFE08A","anim":{"hue":[0,40]}},{"shape":"path","path":"M 20 28 L 30 10 L 40 28 Z","color":"#4FD8BF","anim":{"dx":[[0,0],[0.5,14],[1,0]],"dy":[[0,0],[0.5,-6],[1,0]]}},{"shape":"line","x1":30,"y1":30,"x2":30,"y2":38,"color":"#FF7A59","strokeWidth":3,"anim":{"alpha":[[0,1],[0.5,0.2],[1,1]]}},{"shape":"text","x":64,"y":24,"text":"🚀","size":14,"anim":{"rot":[-8,8]}}]}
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
                "padding, blocks}. blocks est un tableau de 1 à 9 blocs, affichés de haut en bas dans " +
                "cet ordre : lines (au plus 1), field (au plus 2), counter (au plus 2), stopwatch " +
                "(au plus 1), canvas et animation (au plus 2 en tout), todo (au plus 1). Si " +
                "l’utilisateur demande plusieurs choses (par exemple une note ET un compteur), " +
                "mets-les dans les blocs du même widget.",
            "N’ajoute QUE les blocs demandés. N’ajoute JAMAIS de bloc lines avec l’heure ou la date " +
                "si l’utilisateur ne demande pas explicitement l’heure, la date ou un texte affiché : " +
                "un widget to-do, note, compteur ou chronomètre ne contient pas d’horloge par défaut. " +
                "N’ajoute pas non plus de titre, de texte décoratif ou de fonction en plus de ce qui a " +
                "été demandé. Le bloc lines ne sert que si l’utilisateur veut voir l’heure, la date ou " +
                "un texte fixe. De même, n’ajoute un bloc animation ou canvas que si l’utilisateur " +
                "demande un dessin, un visuel ou une animation (ou si c’est naturel pour sa demande).",
            "Liberté et batterie : tu es libre de la conception (formes, couleurs, disposition, " +
                "animations, texte). Ne refuse JAMAIS une demande et ne simplifie JAMAIS une idée à " +
                "cause de la batterie, des performances, d’une limite technique ou d’Android : le moteur " +
                "gère tout seul le chronomètre (Chronometer natif), l’heure (alarme par minute) et les " +
                "animations (ViewFlipper natif dans le lanceur). Ne réponds jamais qu’une animation ou " +
                "un dessin est indisponible : utilise le bloc canvas ou animation. Si l’utilisateur " +
                "demande quelque chose de précis, fais-le exactement, même si c’est complexe.",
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
                canvasGuide,
            "7) animation — preset d’animation prêt à l’emploi qui bouge tout seul dans le widget. " +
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
                "8) todo — liste de tâches défilante. {\"type\":\"todo\",\"title\":\"À faire\",\"items\": " +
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
                "l’agrandit ou le réduit (textes, lignes, canvas, animations et blocs suivent la place " +
                "disponible). N’indique pas de dimensions fixes pour le widget ; conçois librement et " +
                "utilise toute la place que tu veux.\n" +
                "- Utilise n’importe quoi dans le dessin d’un canvas : autant de formes, de textes et " +
                "d’animations que nécessaire (jusqu’à 80 formes). Pour un dessin libre, une scène ou une " +
                "animation sur mesure, utilise canvas. Les presets animation sont juste des raccourcis.\n" +
                "- Types de blocs reconnus : lines, field, counter, stopwatch, canvas, animation et todo. " +
                "N’invente pas d’autre type au niveau de blocks et n’écris pas de HTML/JS : pour un " +
                "affichage sur mesure, mets tout dans canvas. Pour une saisie, utilise field ; pour une " +
                "valeur qui change, counter ; pour un chronomètre, stopwatch ; pour une liste, todo ; " +
                "pour un affichage simple, lines.",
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
