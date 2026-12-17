/**
 * Central Supabase configuration for the in-app feedback form.
 *
 * Create a NEW Supabase project (never reuse another project), run
 * `supabase/feedback.sql` in its SQL Editor, then copy the project URL and
 * the `anon` public key from Project Settings → API and paste them below.
 * Both values are public by design (the anon key is shipped in the app);
 * the RLS policy in `supabase/feedback.sql` limits it to INSERT only.
 */
export const SUPABASE_CONFIG = {
  /** e.g. 'https://abcdefghijklmnop.supabase.co' */
  url: 'https://thubwfgpbjqndwugfxzi.supabase.co',
  /** Project Settings → API → Project API keys → `anon` `public` */
  anonKey: 'sb_publishable_H8QsovcS0s9dLdbLvvZ1wg_NkxCPssZ'
};

/** True only when both values look filled in (not empty, not placeholders). */
export function supabaseConfigured(): boolean {
  const url = SUPABASE_CONFIG.url.trim();
  const key = SUPABASE_CONFIG.anonKey.trim();
  if (!/^https:\/\/[^\s/]+$/i.test(url)) return false;
  if (!key || key.length < 20) return false;
  if (/VOTRE|YOUR_|PLACEHOLDER|XXXX/i.test(key) || /VOTRE|YOUR_|PLACEHOLDER|XXXX/i.test(url)) return false;
  return true;
}
