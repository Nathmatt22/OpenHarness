//! Constrained web access for agents.
//!
//! An agent fetches a page with a `WEB_READ: <url>` marker; the engine performs
//! the request itself and returns plain text extracted from the HTML. The model
//! never issues network calls.
//!
//! Policy (same rules as the Electron release):
//! - only `http:` / `https:` URLs (no `file:`, `data:`, `ftp:`, `javascript:`);
//! - the host is resolved *before* connecting and every address is checked
//!   against private ranges (SSRF guard);
//! - body capped at 256 KB, wall time 20 s, 3 redirects max;
//! - only text-ish content types are decoded; binary payloads are refused.

use std::net::{IpAddr, SocketAddr};
use std::time::{Duration, Instant};

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::error::{Error, Result};
use crate::search::{search_with_provider, SearchApi};

/// Largest decoded page handed to the model.
pub const MAX_PAGE_BYTES: usize = 256 * 1024;
/// Whole-fetch wall clock budget (redirects included).
pub const WEB_TIMEOUT_MS: u64 = 20_000;
/// Largest pre-decode body kept in memory.
const MAX_RAW_BYTES: usize = 4 * 1024 * 1024;
/// Redirect hops allowed.
const MAX_REDIRECTS: usize = 3;
/// Characters kept in the rendered page handed to the model.
const MAX_READ_CHARS: usize = 12_000;
/// User agent announced to the sites.
const USER_AGENT: &str = "OpenHarness/0.6 (+https://github.com/Nathmatt22/OpenHarness)";

/// Options of one constrained fetch.
#[derive(Debug, Clone)]
pub struct FetchOptions {
    pub timeout_ms: u64,
    pub max_bytes: usize,
    /// Test seam: reach loopback fixtures. Never set in production paths.
    pub allow_private_host: bool,
}

impl Default for FetchOptions {
    fn default() -> Self {
        Self { timeout_ms: WEB_TIMEOUT_MS, max_bytes: MAX_PAGE_BYTES, allow_private_host: false }
    }
}

impl FetchOptions {
    /// Options that reach a local test server.
    pub fn trusted_local() -> Self {
        Self { allow_private_host: true, ..Default::default() }
    }
}

/// One fetched page.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Page {
    pub text: String,
    pub content_type: String,
    pub final_url: String,
}

/// Whether a host address is private / link-local / loopback (SSRF guard).
pub fn is_private_address(address: &str) -> bool {
    let value = address.trim().trim_matches(|c| c == '[' || c == ']').to_lowercase();
    if value == "localhost" || value.ends_with(".localhost") || value.ends_with(".local") {
        return true;
    }
    if let Ok(IpAddr::V4(ip)) = value.parse::<IpAddr>() {
        let parts: Vec<u8> = ip.octets().to_vec();
        let (a, b) = (parts[0], parts[1]);
        return a == 0
            || a == 10
            || a == 127
            || (a == 169 && b == 254)
            || (a == 172 && (16..=31).contains(&b))
            || (a == 192 && b == 168)
            || (a == 100 && (64..=127).contains(&b))
            || (a == 198 && (b == 18 || b == 19))
            || (a == 198 && b == 51 && parts[2] == 100)
            || (a == 203 && b == 0 && parts[2] == 113)
            || a >= 224;
    }
    if let Ok(IpAddr::V6(ip)) = value.parse::<IpAddr>() {
        if ip.is_unspecified() || ip.is_loopback() {
            return true;
        }
        let text = ip.to_string();
        if text.starts_with("fc") || text.starts_with("fd") {
            return true; // unique local
        }
        if text.starts_with("fe8") || text.starts_with("fe9") || text.starts_with("fea") || text.starts_with("feb") {
            return true; // link-local fe80::/10
        }
        if let Some(mapped) = ip.to_ipv4_mapped() {
            return is_private_address(&mapped.to_string());
        }
        if text.starts_with("ff") {
            return true; // multicast
        }
        return false;
    }
    // Not an IP literal: host names that smell local are refused without DNS.
    let value = value.split('%').next().unwrap_or(&value);
    value.starts_with("localhost")
        || value.ends_with(".local")
        || value.ends_with(".internal")
        || value.ends_with(".lan")
        || value.ends_with(".home")
        || value.starts_with("metadata")
}

/// Whether a raw host name is blocked before any DNS lookup.
pub fn is_blocked_host(host: &str) -> bool {
    let value = host.trim().to_lowercase();
    if value.is_empty() {
        return true;
    }
    if value.parse::<IpAddr>().is_ok() {
        return is_private_address(&value);
    }
    value.starts_with("localhost")
        || value.ends_with(".local")
        || value.ends_with(".internal")
        || value.ends_with(".lan")
        || value.ends_with(".home")
        || value.starts_with("metadata")
}

fn is_textual(content_type: &str) -> bool {
    let value = content_type.to_lowercase();
    value.contains("text/")
        || value.contains("json")
        || value.contains("xml")
        || value.contains("javascript")
        || value.contains("csv")
        || value.contains("xhtml")
        || value.contains("markdown")
}

fn charset_of(content_type: &str) -> Option<String> {
    let lower = content_type.to_lowercase();
    let index = lower.find("charset=")?;
    let rest = &lower[index + "charset=".len()..];
    let value = rest.split([';', ' ']).next()?.trim().trim_matches('"');
    if value.is_empty() {
        None
    } else {
        Some(value.to_string())
    }
}

/// Decode a body, honouring the two charsets the release supported.
fn decode_body(bytes: &[u8], content_type: &str) -> String {
    let charset = charset_of(content_type).unwrap_or_else(|| "utf-8".to_string());
    let latin = charset.starts_with("iso-") || charset == "latin1" || charset == "windows-1252";
    if latin {
        return bytes.iter().map(|byte| char::from(*byte)).collect();
    }
    String::from_utf8_lossy(bytes).to_string()
}

/// One constrained HTTP(S) GET, redirects followed, caps enforced.
pub async fn fetch_page(raw_url: &str, opts: &FetchOptions) -> Result<Page> {
    let started = Instant::now();
    let mut target = reqwest::Url::parse(raw_url.trim()).map_err(|_| Error::policy("URL invalide."))?;
    if target.scheme() != "http" && target.scheme() != "https" {
        return Err(Error::policy("Seuls http et https sont autorisés."));
    }
    let initial_host = target.host_str().unwrap_or_default().to_string();
    if !opts.allow_private_host && is_blocked_host(&initial_host) {
        return Err(Error::policy(format!(
            "« {initial_host} » pointe vers un réseau privé (accès refusé)."
        )));
    }
    if !target.username().is_empty() || target.password().is_some() {
        return Err(Error::policy("URL avec identifiants refusée."));
    }

    let mut redirects_left = MAX_REDIRECTS;
    loop {
        let elapsed = started.elapsed().as_millis() as u64;
        if elapsed >= opts.timeout_ms {
            return Err(Error::policy("Délai dépassé."));
        }
        let remaining = opts.timeout_ms - elapsed;
        let host = target.host_str().unwrap_or_default().to_string();
        let port = target.port_or_known_default().unwrap_or(80);

        let mut builder = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .timeout(Duration::from_millis(remaining));
        if !opts.allow_private_host && host.parse::<IpAddr>().is_err() {
            let resolved = tokio::net::lookup_host((host.as_str(), port)).await.map_err(|error| {
                Error::policy(format!("Résolution DNS impossible pour « {host} » : {error}."))
            })?;
            let addresses: Vec<SocketAddr> = resolved.collect();
            if addresses.is_empty() {
                return Err(Error::policy(format!("Aucune adresse pour « {host} ».")));
            }
            let public: Vec<SocketAddr> = addresses
                .into_iter()
                .filter(|address| !is_private_address(&address.ip().to_string()))
                .collect();
            if public.is_empty() {
                return Err(Error::policy(format!(
                    "« {host} » pointe vers un réseau privé (accès refusé)."
                )));
            }
            // Pin the checked address so DNS cannot rebind between check and dial.
            builder = builder.resolve(&host, public[0]);
        }
        let client = builder.build()?;

        let response = client
            .get(target.clone())
            .header("user-agent", USER_AGENT)
            .header("accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
            .header("accept-language", "fr,en;q=0.5")
            .send()
            .await
            .map_err(|error| Error::policy(format!("Requête impossible : {error}")))?;

        let status = response.status();
        if matches!(status.as_u16(), 301 | 302 | 303 | 307 | 308) {
            let location = response
                .headers()
                .get(reqwest::header::LOCATION)
                .and_then(|value| value.to_str().ok())
                .unwrap_or_default()
                .to_string();
            if location.is_empty() {
                return Err(Error::policy(format!("HTTP {}", status.as_u16())));
            }
            if redirects_left == 0 {
                return Err(Error::policy("Trop de redirections."));
            }
            let next = target
                .join(&location)
                .map_err(|_| Error::policy("Redirection invalide."))?;
            if next.scheme() != "http" && next.scheme() != "https" {
                return Err(Error::policy("Redirection vers un schéma interdit."));
            }
            let next_host = next.host_str().unwrap_or_default().to_string();
            if !opts.allow_private_host && is_blocked_host(&next_host) {
                return Err(Error::policy(format!(
                    "« {next_host} » pointe vers un réseau privé (accès refusé)."
                )));
            }
            redirects_left -= 1;
            target = next;
            continue;
        }
        if status.as_u16() != 200 {
            return Err(Error::policy(format!("HTTP {}", status.as_u16())));
        }

        let content_type = response
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|value| value.to_str().ok())
            .unwrap_or("text/html")
            .to_string();
        if !is_textual(&content_type) {
            let short = content_type.split(';').next().unwrap_or(&content_type);
            return Err(Error::policy(format!("Contenu non textuel refusé ({short}).")));
        }

        use futures_util::StreamExt;
        let mut stream = response.bytes_stream();
        let mut raw: Vec<u8> = Vec::new();
        while let Some(chunk) = stream.next().await {
            let chunk = chunk.map_err(|error| Error::policy(format!("Requête impossible : {error}")))?;
            if raw.len() + chunk.len() > MAX_RAW_BYTES {
                return Err(Error::policy("Page trop volumineuse."));
            }
            raw.extend_from_slice(&chunk);
            if started.elapsed().as_millis() as u64 >= opts.timeout_ms {
                return Err(Error::policy("Délai dépassé."));
            }
        }
        let decoded = decode_body(&raw, &content_type);
        let text: String = decoded.chars().take(opts.max_bytes).collect();
        return Ok(Page { text, content_type, final_url: target.to_string() });
    }
}

/* ─────────────────────── HTML → markdown-ish text ─────────────────────── */

/// Decode the HTML entities that matter for prose.
pub fn decode_entities(text: &str) -> String {
    let chars: Vec<char> = text.chars().collect();
    let mut out = String::with_capacity(text.len());
    let mut index = 0;
    while index < chars.len() {
        if chars[index] == '&' {
            if let Some((decoded, consumed)) = entity_at(&chars[index..]) {
                out.push(decoded);
                index += consumed;
                continue;
            }
        }
        out.push(chars[index]);
        index += 1;
    }
    out
}

fn entity_at(chars: &[char]) -> Option<(char, usize)> {
    let mut end = 1;
    while end < chars.len() && end <= 32 && chars[end] != ';' {
        end += 1;
    }
    if end >= chars.len() || chars[end] != ';' {
        return None;
    }
    let body: String = chars[1..end].iter().collect();
    let consumed = end + 1;
    let named = match body.as_str() {
        "lt" => Some('<'),
        "gt" => Some('>'),
        "quot" => Some('"'),
        "apos" => Some('\''),
        "nbsp" => Some(' '),
        "amp" => Some('&'),
        _ => None,
    };
    if let Some(value) = named {
        return Some((value, consumed));
    }
    if let Some(rest) = body.strip_prefix("#x").or_else(|| body.strip_prefix("#X")) {
        return u32::from_str_radix(rest, 16)
            .ok()
            .and_then(char::from_u32)
            .map(|value| (value, consumed));
    }
    if let Some(rest) = body.strip_prefix('#') {
        return rest
            .parse::<u32>()
            .ok()
            .and_then(char::from_u32)
            .map(|value| (value, consumed));
    }
    None
}

fn strip_tags(text: &str) -> String {
    let regex = Regex::new(r"(?s)<[^>]+>").expect("valid tag pattern");
    regex.replace_all(text, "").to_string()
}

fn collapse(text: &str) -> String {
    let spaces = Regex::new(r"[ \t]+").expect("valid space pattern");
    let edge = Regex::new(r" *\n *").expect("valid newline pattern");
    let blanks = Regex::new(r"\n{3,}").expect("valid blank pattern");
    let value = spaces.replace_all(text, " ");
    let value = edge.replace_all(&value, "\n");
    let value = blanks.replace_all(&value, "\n\n");
    value.trim().to_string()
}

/// Resolve a link against the page address; empty when it cannot be resolved.
fn absolute(href: &str, base_url: Option<&str>) -> String {
    let decoded = decode_entities(href);
    match base_url {
        None => decoded,
        Some(base) => match reqwest::Url::parse(base).and_then(|url| url.join(&decoded)) {
            Ok(resolved) => resolved.to_string(),
            Err(_) => String::new(),
        },
    }
}

/// Strip script/style blocks, keep links and structure, return readable text.
pub fn html_to_text(raw_html: &str, base_url: Option<&str>) -> String {
    let comments = Regex::new(r"(?s)<!--.*?-->").expect("valid comment pattern");
    let mut html = comments.replace_all(raw_html, " ").to_string();

    // Backreferences are not supported by the regex crate: drop each block tag
    // in its own pass, which is equivalent for the tags the release handled.
    for tag in ["script", "style", "noscript", "svg", "iframe", "template"] {
        let pattern = format!(r"(?is)<{tag}\b.*?</{tag}\s*>");
        if let Ok(regex) = Regex::new(&pattern) {
            html = regex.replace_all(&html, " ").to_string();
        }
    }

    // Links first: their label may contain inline markup.
    let anchor = Regex::new(r#"(?is)<a\s+[^>]*href=["']([^"']+)["'][^>]*>(.*?)</a\s*>"#)
        .expect("valid anchor pattern");
    html = anchor
        .replace_all(&html, |caps: &regex::Captures<'_>| {
            let label = collapse(&strip_tags(&caps[2]));
            if label.is_empty() {
                return String::new();
            }
            let url = absolute(&caps[1], base_url);
            if url.is_empty() {
                label
            } else {
                format!("[{label}]({url})")
            }
        })
        .to_string();

    let image = Regex::new(r#"(?is)<img\s+[^>]*alt=["']([^"']*)["'][^>]*>"#).expect("valid image pattern");
    html = image
        .replace_all(&html, |caps: &regex::Captures<'_>| {
            let alt = decode_entities(&caps[1]).trim().to_string();
            if alt.is_empty() {
                " ".to_string()
            } else {
                format!(" (image : {alt}) ")
            }
        })
        .to_string();

    for level in 1..=6 {
        let pattern = format!(r"(?is)<h{level}[^>]*>(.*?)</h{level}\s*>");
        let Ok(regex) = Regex::new(&pattern) else { continue };
        let hashes = "#".repeat(level);
        html = regex
            .replace_all(&html, |caps: &regex::Captures<'_>| {
                format!("\n\n{hashes} {}\n\n", collapse(&strip_tags(&caps[1])))
            })
            .to_string();
    }

    let item = Regex::new(r"(?is)<li[^>]*>(.*?)</li\s*>").expect("valid item pattern");
    html = item
        .replace_all(&html, |caps: &regex::Captures<'_>| {
            format!("\n- {}", collapse(&strip_tags(&caps[1])))
        })
        .to_string();

    let block_end = Regex::new(
        r"(?i)</(p|div|section|article|header|footer|nav|aside|blockquote|tr|table|ul|ol|dl|form|fieldset|main|h[1-6])\s*>",
    )
    .expect("valid block pattern");
    html = block_end.replace_all(&html, "\n").to_string();

    let br = Regex::new(r"(?i)<br\s*/?\s*>").expect("valid br pattern");
    html = br.replace_all(&html, "\n").to_string();

    html = strip_tags(&html);
    collapse(&decode_entities(&html))
}

/// Extract a readable title from an HTML document.
pub fn extract_title(raw_html: &str) -> String {
    let regex = Regex::new(r"(?is)<title[^>]*>(.*?)</title\s*>").expect("valid title pattern");
    match regex.captures(raw_html) {
        Some(caps) => collapse(&decode_entities(&caps[1])),
        None => String::new(),
    }
}

/// Fetch a page and return a markdown-ish rendering for the model.
pub async fn read_web_page(raw_url: &str, opts: &FetchOptions) -> Result<String> {
    let page = fetch_page(raw_url, opts).await?;
    let lower = page.content_type.to_lowercase();
    if !(lower.contains("html") || lower.contains("xml")) {
        return Ok(page.text.chars().take(MAX_READ_CHARS).collect());
    }
    let title = extract_title(&page.text);
    let body = html_to_text(&page.text, Some(&page.final_url));
    let content: String = body.chars().take(MAX_READ_CHARS).collect();
    let head = if title.is_empty() { String::new() } else { format!("# {title}\n\n") };
    let body = if content.trim().is_empty() { "(page vide)".to_string() } else { content };
    Ok(format!("{head}{body}\n\n(URL finale : {})", page.final_url))
}

/// Percent-encode a query value for a URL.
fn encode_query(value: &str) -> String {
    let mut out = String::new();
    for byte in value.as_bytes() {
        match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => out.push(*byte as char),
            b' ' => out.push_str("%20"),
            other => out.push_str(&format!("%{other:02X}")),
        }
    }
    out
}

/// Render a Wikipedia opensearch response as a result list.
pub fn parse_wikipedia(text: &str) -> String {
    let Ok(value) = serde_json::from_str::<serde_json::Value>(text) else { return String::new() };
    let titles = value.get(1).and_then(|item| item.as_array()).cloned().unwrap_or_default();
    let snippets = value.get(2).and_then(|item| item.as_array()).cloned().unwrap_or_default();
    let links = value.get(3).and_then(|item| item.as_array()).cloned().unwrap_or_default();
    titles
        .iter()
        .enumerate()
        .map(|(index, title)| {
            let title = title.as_str().unwrap_or_default();
            let link = links.get(index).and_then(|item| item.as_str()).unwrap_or_default();
            let snippet = snippets.get(index).and_then(|item| item.as_str()).unwrap_or_default();
            if snippet.is_empty() {
                format!("- [{title}]({link})")
            } else {
                format!("- [{title}]({link}) — {snippet}")
            }
        })
        .collect::<Vec<String>>()
        .join("\n")
}

/// Wikipedia opensearch fallback.
pub async fn wikipedia_search(query: &str) -> Result<String> {
    let url = format!(
        "https://fr.wikipedia.org/w/api.php?action=opensearch&format=json&limit=8&search={}",
        encode_query(query)
    );
    let page = fetch_page(&url, &FetchOptions::default()).await?;
    Ok(parse_wikipedia(&page.text))
}

/// Real web search for the `WEB_SEARCH: query` marker.
///
/// A configured search API wins; the free DuckDuckGo/Wikipedia path stays as the
/// fallback when no provider is set or the provider fails.
pub async fn search_web(raw_query: &str, api: Option<&SearchApi>) -> Result<String> {
    let query = raw_query.trim();
    if query.is_empty() {
        return Err(Error::policy("Requête de recherche vide."));
    }
    if let Some(api) = api {
        if !api.key.trim().is_empty() {
            if let Ok(results) = search_with_provider(api, query).await {
                return Ok(results);
            }
        }
    }
    let endpoints = [
        format!("https://html.duckduckgo.com/html/?q={}", encode_query(query)),
        format!("https://lite.duckduckgo.com/lite/?q={}", encode_query(query)),
    ];
    let mut last_error: Option<Error> = None;
    for endpoint in &endpoints {
        match read_web_page(endpoint, &FetchOptions::default()).await {
            Ok(page) => {
                let compact: String = page.chars().filter(|c| !c.is_whitespace()).collect();
                if compact.chars().count() > 120 {
                    return Ok(page);
                }
                last_error = Some(Error::policy("Aucun résultat retourné."));
            }
            Err(error) => last_error = Some(error),
        }
    }
    match wikipedia_search(query).await {
        Ok(wiki) if !wiki.trim().is_empty() => return Ok(wiki),
        Ok(_) => {}
        Err(error) => last_error = Some(error),
    }
    Err(last_error.unwrap_or_else(|| Error::policy("Aucun résultat de recherche.")))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn flags_private_ranges() {
        for address in [
            "127.0.0.1",
            "10.1.2.3",
            "192.168.0.5",
            "172.16.9.9",
            "172.31.255.1",
            "169.254.169.254",
            "100.64.0.1",
            "0.0.0.0",
            "localhost",
            "méta.local",
            "::1",
            "fe80::1",
            "fd00::1",
            "::ffff:127.0.0.1",
            "224.0.0.1",
        ] {
            assert!(is_private_address(address), "{address} must be private");
        }
    }

    #[test]
    fn allows_public_addresses() {
        for address in ["8.8.8.8", "1.1.1.1", "93.184.216.34", "2606:4700::1111"] {
            assert!(!is_private_address(address), "{address} must be public");
        }
    }

    #[test]
    fn blocks_local_host_names() {
        for host in ["localhost", "printer.local", "db.internal", "nas.lan", "box.home", "metadata.google.internal"] {
            assert!(is_blocked_host(host), "{host} must be blocked");
        }
        for host in ["example.org", "api.anthropic.com", "fr.wikipedia.org"] {
            assert!(!is_blocked_host(host), "{host} must be allowed");
        }
    }

    #[test]
    fn extracts_title_headings_links_lists_and_drops_scripts() {
        let html = r#"<!doctype html><html><head><title>Page de test</title></head><body>
      <h1>Titre principal</h1>
      <p>Premier paragraphe avec un <a href="/lien">lien interne</a>.</p>
      <ul><li>Premier point</li><li>Second point</li></ul>
      <script>alert('secret')</script>
      <img src="/img.png" alt="Une image décorative">
      <h2>Sous-titre</h2>
      <p>Texte final.</p></body></html>"#;
        let text = html_to_text(html, Some("https://exemple.org/docs/"));
        assert_eq!(extract_title(html), "Page de test");
        assert!(text.contains("# Titre principal"), "{text}");
        assert!(text.contains("## Sous-titre"), "{text}");
        assert!(text.contains("[lien interne](https://exemple.org/lien)"), "{text}");
        assert!(text.contains("- Premier point"), "{text}");
        assert!(text.contains("- Second point"), "{text}");
        assert!(text.contains("Texte final."), "{text}");
        assert!(text.contains("(image : Une image décorative)"), "{text}");
        assert!(!text.contains("alert("), "{text}");
        assert!(!text.contains("secret"), "{text}");
    }

    #[test]
    fn decodes_entities_and_collapses_whitespace() {
        assert_eq!(html_to_text("<p>A & B &#233;té&nbsp;– ok</p>", None), "A & B été – ok");
        assert_eq!(decode_entities("&lt;b&gt; &amp; &#x27;x&#x27;"), "<b> & 'x'");
        assert_eq!(decode_entities("&amp;lt;"), "&lt;");
    }

    #[test]
    fn keeps_absolute_and_resolves_relative_links() {
        let html = r#"<a href="https://a.org/x">A</a> <a href="//b.org/y">B</a> <a href="/z">Z</a> <a href="rel">R</a>"#;
        let text = html_to_text(html, Some("https://exemple.org/docs/page"));
        assert!(text.contains("(https://a.org/x)"), "{text}");
        assert!(text.contains("(https://b.org/y)"), "{text}");
        assert!(text.contains("(https://exemple.org/z)"), "{text}");
        assert!(text.contains("(https://exemple.org/docs/rel)"), "{text}");
    }

    #[test]
    fn rejects_non_http_schemes_and_local_hosts() {
        let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        let options = FetchOptions::default();
        assert!(runtime.block_on(fetch_page("file:///etc/passwd", &options)).is_err());
        assert!(runtime.block_on(fetch_page("ftp://exemple.org/x", &options)).is_err());
        assert!(runtime.block_on(fetch_page("pas une url", &options)).is_err());
        assert!(runtime.block_on(fetch_page("http://localhost/x", &options)).is_err());
        assert!(runtime.block_on(fetch_page("http://127.0.0.1/x", &options)).is_err());
        assert!(runtime.block_on(fetch_page("http://user:pass@exemple.org/", &options)).is_err());
    }

    async fn serve_once(response: String) -> String {
        serve_many(response, 1).await
    }

    /// Answer the same raw HTTP response to `connections` requests.
    async fn serve_many(response: String, connections: usize) -> String {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        tokio::spawn(async move {
            use tokio::io::{AsyncReadExt, AsyncWriteExt};
            for _ in 0..connections {
                let Ok((mut socket, _)) = listener.accept().await else { return };
                let mut buffer = vec![0u8; 8192];
                let _ = socket.read(&mut buffer).await;
                let _ = socket.write_all(response.as_bytes()).await;
                let _ = socket.flush().await;
            }
        });
        format!("http://{address}")
    }

    fn response(status: &str, headers: &str, body: &str) -> String {
        format!("HTTP/1.1 {status}\r\n{headers}connection: close\r\n\r\n{body}")
    }

    #[tokio::test]
    async fn fetches_plain_text_through_the_test_seam() {
        let base = serve_once(response("200 OK", "content-type: text/plain; charset=utf-8\r\n", "juste du texte brut")).await;
        let page = fetch_page(&format!("{base}/plain"), &FetchOptions::trusted_local()).await.unwrap();
        assert_eq!(page.text, "juste du texte brut");
        assert!(page.content_type.contains("text/plain"));
    }

    #[tokio::test]
    async fn renders_a_local_page_end_to_end() {
        let body = r#"<html><head><title>Page de test</title></head><body><h1>Titre principal</h1><p><a href="https://exemple.org/page">lien</a></p><script>alert('x')</script></body></html>"#;
        let base = serve_once(response("200 OK", "content-type: text/html; charset=utf-8\r\n", body)).await;
        let page = read_web_page(&format!("{base}/html"), &FetchOptions::trusted_local()).await.unwrap();
        assert!(page.contains("# Page de test"), "{page}");
        assert!(page.contains("# Titre principal"), "{page}");
        assert!(page.contains("https://exemple.org/page"), "{page}");
        assert!(!page.contains("alert("), "{page}");
        assert!(page.contains("(URL finale :"), "{page}");
    }

    #[tokio::test]
    async fn refuses_binary_content_and_error_codes() {
        let binary = serve_once(response("200 OK", "content-type: application/octet-stream\r\n", "\u{0}\u{1}")).await;
        let error = fetch_page(&format!("{binary}/bin"), &FetchOptions::trusted_local()).await.unwrap_err();
        assert!(error.to_string().contains("non textuel"), "{error}");

        let missing = serve_once(response("404 Not Found", "content-type: text/html\r\n", "nope")).await;
        let error = fetch_page(&format!("{missing}/x"), &FetchOptions::trusted_local()).await.unwrap_err();
        assert!(error.to_string().contains("HTTP 404"), "{error}");
    }

    #[tokio::test]
    async fn follows_redirects_and_caps_loops() {
        let target = serve_once(response("200 OK", "content-type: text/plain\r\n", "arrivé")).await;
        let source = serve_once(format!(
            "HTTP/1.1 302 Found\r\nlocation: {target}/final\r\nconnection: close\r\n\r\n"
        ))
        .await;
        let page = fetch_page(&format!("{source}/start"), &FetchOptions::trusted_local()).await.unwrap();
        assert_eq!(page.text, "arrivé");

        let loop_base = serve_many(
            "HTTP/1.1 302 Found\r\nlocation: /loop\r\nconnection: close\r\n\r\n".to_string(),
            8,
        )
        .await;
        let error = fetch_page(&format!("{loop_base}/loop"), &FetchOptions::trusted_local()).await.unwrap_err();
        assert!(error.to_string().contains("redirections"), "{error}");
    }

    #[test]
    fn parses_wikipedia_opensearch() {
        let body = r#"["q",["Titre"],["résumé"],["https://fr.wikipedia.org/wiki/Titre"]]"#;
        let rendered = parse_wikipedia(body);
        assert!(rendered.contains("[Titre](https://fr.wikipedia.org/wiki/Titre)"), "{rendered}");
        assert!(rendered.contains("résumé"), "{rendered}");
        assert!(parse_wikipedia("nope").is_empty());
    }

    #[test]
    fn encodes_search_queries() {
        assert_eq!(encode_query("a b&c=d"), "a%20b%26c%3Dd");
        assert_eq!(encode_query("été"), "%C3%A9t%C3%A9");
    }
}
