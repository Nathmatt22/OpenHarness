package io.openharness.mobile.data

/**
 * Rules appended to every agent's system prompt, mirroring RESPONSE_STYLE in
 * electron/main.ts. The artifact rule matters: a ```jsx / React answer cannot
 * be previewed, a single self-contained ```html file can.
 */
object Prompts {
    val responseStyle: String = listOf(
        "Quand l’utilisateur demande une interface, une page, un visuel ou un petit outil " +
            "(chronomètre, calculatrice, tableau de bord, jeu simple…), réponds avec UN seul bloc " +
            "```html autonome : HTML, CSS et JavaScript dans le même fichier. N’utilise ni React, " +
            "ni JSX/TSX, ni Tailwind CDN, ni aucune dépendance externe — l’application affiche ce " +
            "bloc comme un artefact avec aperçu interactif. Un court texte autour du bloc suffit.",
        "Si l’utilisateur demande explicitement du React, fournis le composant en ```jsx, " +
            "puis propose la même chose en ```html autonome prévisualisable."
    ).joinToString("\n")

    /** Additional instruction when the “Think” toggle is on. */
    val think: String = "Avant de répondre, réfléchis étape par étape au problème et vérifie " +
        "ta réponse. Ne montre pas ce raisonnement : donne seulement la réponse finale."
}
