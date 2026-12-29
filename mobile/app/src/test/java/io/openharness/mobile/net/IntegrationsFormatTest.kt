package io.openharness.mobile.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntegrationsFormatTest {
    @Test
    fun slugIsAsciiAndKeepsAccentedLettersAsLetters() {
        assertEquals("mon_integration", Integrations.slug("Mon Intégration !"))
        assertEquals("equipe_ete", Integrations.slug("Équipe été"))
    }

    @Test
    fun notificationsParseTheBareGitHubArray() {
        val body = """[
            {"subject":{"type":"Issue","title":"Bug corrigé"},"repository":{"full_name":"lucas76-max/OpenHarness"},"reason":"mention"}
        ]"""
        val text = Integrations.formatNotifications(body)
        assertTrue(text.contains("Bug corrigé"))
        assertTrue(text.contains("lucas76-max/OpenHarness"))
    }

    @Test
    fun notificationsStillAcceptWrappedObjectsAndEmptyArrays() {
        val wrapped = """{"notifications":[{"subject":{"type":"PullRequest","title":"Correctif"},"repository":{"full_name":"a/b"},"reason":"review_requested"}]}"""
        assertTrue(Integrations.formatNotifications(wrapped).contains("Correctif"))
        assertEquals("Aucune notification GitHub non lue.", Integrations.formatNotifications("[]"))
    }
}
