package io.openharness.mobile.data

/**
 * Central Supabase configuration for the in-app feedback form.
 *
 * Use the SAME project as the desktop app (the one where `supabase/feedback-all.sql`
 * was run). Leave both values empty until the project exists: the feedback card
 * then shows a clear "not configured" message.
 *
 * Both values are public by design (the anon key ships in the app). The RLS
 * policy allows INSERT only on `public.feedback`.
 */
object SupabaseConfig {
    const val URL = "https://thubwfgpbjqndwugfxzi.supabase.co"
    const val ANON_KEY = "sb_publishable_H8QsovcS0s9dLdbLvvZ1wg_NkxCPssZ"

    fun isConfigured(): Boolean {
        val url = URL.trim()
        val key = ANON_KEY.trim()
        if (!Regex("^https://[^\\s/]+$", RegexOption.IGNORE_CASE).matches(url)) return false
        if (key.length < 20) return false
        val placeholder = Regex("VOTRE|YOUR_|PLACEHOLDER|XXXX", RegexOption.IGNORE_CASE)
        return !placeholder.containsMatchIn(url) && !placeholder.containsMatchIn(key)
    }

    fun endpoint(): String = URL.trim().trimEnd('/') + "/rest/v1/feedback"
}
