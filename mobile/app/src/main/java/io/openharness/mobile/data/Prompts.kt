package io.openharness.mobile.data

/**
 * Rules appended to every agent's system prompt, mirroring RESPONSE_STYLE in
 * electron/main.ts. The artifact rule is deliberately narrow: an artifact is
 * only produced when the user explicitly asks for a page, a visual or a
 * preview; a normal answer stays text.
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
            "aperçu ```html que s’il le demande."
    ).joinToString("\n")
}
