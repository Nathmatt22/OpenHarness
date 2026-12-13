//! Pure helpers for the agent browser: URL policy, human-challenge detection
//! and snapshot rendering. No transport, no async — fully unit tested.

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::error::{Error, Result};

/// Page text kept in one snapshot.
pub const MAX_TEXT: usize = 14_000;
/// Interactive elements kept in one snapshot.
pub const MAX_ELEMENTS: usize = 120;

/// Portable browser status shown in settings and in the handoff banner.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BrowserStatus {
    pub open: bool,
    pub visible: bool,
    pub url: String,
    pub title: String,
}

/// One page snapshot, as read from the browser.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SnapshotData {
    pub url: String,
    pub title: String,
    pub text: String,
    pub interactive: Vec<String>,
    pub challenge: Option<String>,
}

/// Normalize a user or model URL to http(s), refusing anything else.
pub fn normalize_browser_url(raw: &str) -> Result<String> {
    let value = raw.trim();
    if value.is_empty() {
        return Err(Error::policy("URL vide."));
    }
    let candidate = if has_scheme(value) { value.to_string() } else { format!("https://{value}") };
    let url = reqwest::Url::parse(&candidate)
        .map_err(|_| Error::policy(format!("URL invalide : {raw}")))?;
    if url.scheme() != "http" && url.scheme() != "https" {
        return Err(Error::policy(
            "Seules les URL http(s) sont autorisées dans le navigateur.",
        ));
    }
    if !url.username().is_empty() || url.password().is_some() {
        return Err(Error::policy("Les identifiants dans l’URL sont refusés."));
    }
    Ok(url.to_string())
}

/// True when the value starts with a `scheme:` prefix.
fn has_scheme(value: &str) -> bool {
    let Some((scheme, _)) = value.split_once(':') else { return false };
    let mut chars = scheme.chars();
    match chars.next() {
        Some(first) if first.is_ascii_alphabetic() => {}
        _ => return false,
    }
    chars.all(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '.' | '-'))
}

/// Host allowlist check. An empty list allows every host.
pub fn host_allowed(url: &str, domains: &[String]) -> bool {
    let list: Vec<String> = domains
        .iter()
        .map(|entry| entry.trim().to_lowercase())
        .filter(|entry| !entry.is_empty())
        .collect();
    if list.is_empty() {
        return true;
    }
    let Ok(parsed) = reqwest::Url::parse(url) else { return false };
    let Some(host) = parsed.host_str() else { return false };
    let host = host.to_lowercase();
    list.iter()
        .any(|entry| host == *entry || host.ends_with(&format!(".{entry}")))
}

/// True when a click or typing target looks like a challenge a human must solve.
///
/// Returns the French label of the detected challenge, or an empty string.
pub fn detect_challenge(text: &str, html: &str) -> String {
    // Scripts and styles mention captcha libraries on ordinary pages.
    let script = Regex::new(r"(?is)<script[\s\S]*?</script>").expect("valid regex");
    let style = Regex::new(r"(?is)<style[\s\S]*?</style>").expect("valid regex");
    let without_scripts = script.replace_all(html, " ").to_string();
    let visible_html = style.replace_all(&without_scripts, " ");
    let haystack = format!("{}\n{}", text, visible_html).to_lowercase();

    let rules: [(&str, &str); 5] = [
        (r"recaptcha|hcaptcha|turnstile|captcha", "captcha"),
        (
            r"cloudflare|checking your browser|just a moment\.\.\.",
            "vérification Cloudflare",
        ),
        (
            r"verify (that )?you are (a )?human|are you a robot|not a robot",
            "vérification anti-robot",
        ),
        (
            r"unusual traffic|automated (queries|requests)|access denied",
            "blocage anti-bot",
        ),
        (
            r"two-factor authentication|enter (your )?2fa code|2fa code|verification code (sent|required)",
            "vérification en deux étapes",
        ),
    ];
    for (pattern, label) in rules {
        if Regex::new(pattern).expect("valid regex").is_match(&haystack) {
            return label.to_string();
        }
    }
    String::new()
}

/// Render one page snapshot for the model: bounded, with stable element refs.
pub fn format_snapshot(data: &SnapshotData) -> String {
    let text: String = data.text.chars().take(MAX_TEXT).collect();
    let truncated = data.text.chars().count() >= MAX_TEXT;
    let elements: Vec<&String> = data.interactive.iter().take(MAX_ELEMENTS).collect();

    let mut lines: Vec<String> = vec![
        format!("Page : {}", if data.title.is_empty() { "(sans titre)" } else { &data.title }),
        format!("URL : {}", data.url),
    ];
    if let Some(challenge) = &data.challenge {
        lines.push(format!(
            "⚠ INTERVENTION HUMAINE PROBABLE : {challenge}. Utilise browser_request_user et demande à l’utilisateur de résoudre la vérification dans la fenêtre du navigateur."
        ));
    }
    lines.push(String::new());
    lines.push(
        "Éléments interactifs (utilise la référence entre crochets avec browser_click / browser_type) :"
            .to_string(),
    );
    if elements.is_empty() {
        lines.push("(aucun élément interactif détecté)".to_string());
    } else {
        lines.extend(elements.into_iter().cloned());
    }
    lines.push(String::new());
    lines.push("Texte de la page :".to_string());
    lines.push(if text.is_empty() { "(page vide)".to_string() } else { text });
    if truncated {
        lines.push("… (texte tronqué, utilise browser_scroll pour lire la suite)".to_string());
    }
    // The Electron build drops blank lines, so the prompt stays compact.
    lines.into_iter().filter(|line| !line.is_empty()).collect::<Vec<String>>().join("\n")
}

/// Validate an element reference like `e12`.
pub fn clean_ref(reference: &str) -> Result<String> {
    let value = reference.trim();
    let valid = !value.is_empty()
        && value.len() <= 16
        && value
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-');
    if valid {
        Ok(value.to_string())
    } else {
        Err(Error::policy("Référence d’élément invalide (ex. e12)."))
    }
}

/// Format one interactive element line, like the page script does.
pub fn format_element(reference: &str, role: &str, label: &str, href: &str) -> String {
    let label: String = label.split_whitespace().collect::<Vec<&str>>().join(" ");
    let label: String = label.chars().take(160).collect();
    let href: String = href.chars().take(200).collect();
    if href.is_empty() {
        format!("[{reference}] {role} \"{label}\"")
    } else {
        format!("[{reference}] {role} \"{label}\" -> {href}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn adds_https_when_the_scheme_is_missing() {
        assert_eq!(normalize_browser_url("example.org/page").unwrap(), "https://example.org/page");
        assert_eq!(normalize_browser_url("http://example.org").unwrap(), "http://example.org/");
    }

    #[test]
    fn refuses_non_http_schemes_and_credentials() {
        assert!(normalize_browser_url("file:///etc/passwd").unwrap_err().is_policy());
        assert!(normalize_browser_url("javascript:alert(1)").unwrap_err().is_policy());
        let credentials = normalize_browser_url("https://user:pass@example.org").unwrap_err();
        assert!(credentials.to_string().contains("identifiants"), "{credentials}");
        let empty = normalize_browser_url("   ").unwrap_err();
        assert!(empty.to_string().contains("vide"), "{empty}");
    }

    #[test]
    fn allowlist_allows_everything_when_empty() {
        assert!(host_allowed("https://example.org", &[]));
    }

    #[test]
    fn allowlist_matches_exact_hosts_and_subdomains() {
        let list = vec!["example.org".to_string()];
        assert!(host_allowed("https://docs.example.org/a", &list));
        assert!(host_allowed("https://example.org", &list));
        assert!(!host_allowed("https://evil-example.org", &list));
        assert!(!host_allowed("https://other.net", &list));
    }

    #[test]
    fn detects_captcha_and_anti_bot_pages() {
        assert_eq!(detect_challenge("Please complete the reCAPTCHA", ""), "captcha");
        assert!(detect_challenge("Checking your browser before accessing", "").contains("Cloudflare"));
        assert!(detect_challenge("Verify that you are human", "").contains("anti-robot"));
        assert!(detect_challenge("We detected unusual traffic from your network", "").contains("anti-bot"));
    }

    #[test]
    fn ignores_captcha_words_hidden_in_scripts() {
        assert_eq!(detect_challenge("Bienvenue sur notre boutique", ""), "");
        assert_eq!(
            detect_challenge("Article", "<script>var recaptchaSiteKey = \"x\";</script>"),
            ""
        );
        assert_eq!(
            detect_challenge("", "<iframe src=\"https://www.google.com/recaptcha/api2/anchor\"></iframe>"),
            "captcha"
        );
    }

    #[test]
    fn plain_two_factor_mentions_are_not_challenges() {
        assert_eq!(detect_challenge("Activez la 2FA dans vos paramètres de sécurité", ""), "");
        assert_eq!(detect_challenge("Nous recommandons la 2FA", ""), "");
        assert!(detect_challenge("Enter your 2FA code", "").contains("deux étapes"));
    }

    #[test]
    fn snapshot_includes_title_url_refs_and_text() {
        let text = format_snapshot(&SnapshotData {
            url: "https://example.org/login".into(),
            title: "Connexion".into(),
            text: "Mot de passe oublié ?".into(),
            interactive: vec![
                "[e1] text \"Courriel\"".into(),
                "[e2] button \"Se connecter\"".into(),
            ],
            challenge: None,
        });
        assert!(text.contains("Connexion"));
        assert!(text.contains("https://example.org/login"));
        assert!(text.contains("[e1]"));
        assert!(text.contains("[e2] button \"Se connecter\""));
        assert!(text.contains("Mot de passe oublié ?"));
        assert!(!text.contains("INTERVENTION HUMAINE"));
    }

    #[test]
    fn snapshot_warns_about_human_verification() {
        let text = format_snapshot(&SnapshotData {
            url: "https://example.org".into(),
            title: "Just a moment".into(),
            text: String::new(),
            interactive: vec![],
            challenge: Some("vérification Cloudflare".into()),
        });
        assert!(text.contains("INTERVENTION HUMAINE"));
        assert!(text.contains("browser_request_user"));
        assert!(text.contains("(page vide)"));
        assert!(text.contains("(aucun élément interactif détecté)"));
    }

    #[test]
    fn snapshot_truncates_long_pages() {
        let text = format_snapshot(&SnapshotData {
            url: "https://example.org".into(),
            title: "Long".into(),
            text: "a".repeat(MAX_TEXT + 10),
            interactive: vec![],
            challenge: None,
        });
        assert!(text.contains("texte tronqué"));
        assert!(text.matches('a').count() >= MAX_TEXT);
    }

    #[test]
    fn element_lines_are_cleaned_and_bounded() {
        assert_eq!(
            format_element("e1", "button", "  Se   connecter \n", ""),
            "[e1] button \"Se connecter\""
        );
        assert_eq!(
            format_element("e2", "link", "Docs", "https://example.org/docs"),
            "[e2] link \"Docs\" -> https://example.org/docs"
        );
    }

    #[test]
    fn references_are_validated() {
        assert_eq!(clean_ref(" e12 ").unwrap(), "e12");
        assert!(clean_ref("").unwrap_err().is_policy());
        assert!(clean_ref("e12\"quote").unwrap_err().is_policy());
        assert!(clean_ref("a".repeat(20).as_str()).unwrap_err().is_policy());
    }
}
