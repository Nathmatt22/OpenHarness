//! Agent browser: a real Chromium tab driven over the DevTools protocol.
//!
//! # What works here
//!
//! Tab lifecycle is wired over the Chrome DevTools **HTTP** endpoint
//! (`/json/new`, `/json/list`, `/json/close`), which needs no WebSocket.
//!
//! # What does not
//!
//! Reading the page, clicking, typing, scrolling and screenshots all require
//! `Runtime.evaluate`, `Input.*` and `Page.captureScreenshot` over a WebSocket
//! CDP connection. This crate has no WebSocket client (deliberately: no
//! dependency for a transport that cannot be exercised without a real
//! browser), so those calls return a clear `Error::Provider`. The UI therefore
//! cannot show page content yet; the tab can still be opened and closed.
//!
//! The Electron build used `BrowserWindow` directly (Electron API), which has
//! no Rust equivalent outside a Tauri/`wry` window — hence the transport trait.

use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::browser_utils::{
    clean_ref, detect_challenge, host_allowed, normalize_browser_url, BrowserStatus,
};

use crate::error::{Error, Result};

/// Lifecycle of the agent browser.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum BrowserState {
    Idle,
    Starting,
    Ready,
    /// A human challenge is waiting for the user.
    Handoff,
}

impl BrowserState {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Idle => "idle",
            Self::Starting => "starting",
            Self::Ready => "ready",
            Self::Handoff => "handoff",
        }
    }
}

/// DevTools transport. `call` takes a CDP method name and its params.
#[async_trait]
pub trait CdpTransport: Send + Sync {
    async fn call(&self, method: &str, params: Value) -> Result<Value>;
}

/// CDP over the DevTools HTTP endpoint: tab lifecycle only.
///
/// Chrome exposes `PUT /json/new?<url>`, `GET /json/list` and
/// `GET /json/close/<id>`. Every other CDP method needs the WebSocket session.
#[derive(Debug, Clone)]
pub struct HttpCdpTransport {
    client: reqwest::Client,
    base: String,
}

impl HttpCdpTransport {
    /// `base` is the DevTools root, e.g. `http://127.0.0.1:9222`.
    pub fn new(base: impl Into<String>) -> Result<Self> {
        let client = reqwest::Client::builder()
            .timeout(std::time::Duration::from_secs(10))
            .build()?;
        Ok(Self { client, base: base.into().trim_end_matches('/').to_string() })
    }

    /// Read the id/url/title of one tab list entry.
    fn summarize(value: &Value) -> Value {
        json!({
            "id": value.get("id").and_then(Value::as_str).unwrap_or_default(),
            "url": value.get("url").and_then(Value::as_str).unwrap_or_default(),
            "title": value.get("title").and_then(Value::as_str).unwrap_or_default()
        })
    }
}

/// Percent-encode a query value (unreserved characters stay as they are).
fn encode_query(value: &str) -> String {
    let mut out = String::with_capacity(value.len() * 3);
    for byte in value.bytes() {
        match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(byte as char)
            }
            _ => out.push_str(&format!("%{byte:02X}")),
        }
    }
    out
}

#[async_trait]
impl CdpTransport for HttpCdpTransport {
    async fn call(&self, method: &str, params: Value) -> Result<Value> {
        match method {
            "Target.createTarget" => {
                let url = params.get("url").and_then(Value::as_str).unwrap_or("about:blank");
                let endpoint = format!("{}/json/new?{}", self.base, encode_query(url));
                let response = self.client.put(endpoint).send().await?;
                let status = response.status();
                if !status.is_success() {
                    return Err(Error::Provider(format!(
                        "Le navigateur a refusé la création d’onglet ({})",
                        status.as_u16()
                    )));
                }
                let value: Value = response.json().await?;
                Ok(Self::summarize(&value))
            }
            "Target.getTargets" => {
                let response = self.client.get(format!("{}/json/list", self.base)).send().await?;
                let status = response.status();
                if !status.is_success() {
                    return Err(Error::Provider(format!(
                        "Liste des onglets indisponible ({})",
                        status.as_u16()
                    )));
                }
                let value: Value = response.json().await?;
                let targets: Vec<Value> = value
                    .as_array()
                    .map(|items| items.iter().map(Self::summarize).collect())
                    .unwrap_or_default();
                Ok(json!({ "targetInfos": targets }))
            }
            "Target.closeTarget" => {
                let id = params.get("targetId").and_then(Value::as_str).unwrap_or_default();
                if id.is_empty() {
                    return Err(Error::invalid("targetId est requis."));
                }
                let response = self
                    .client
                    .get(format!("{}/json/close/{}", self.base, encode_query(id)))
                    .send()
                    .await?;
                let status = response.status();
                if !status.is_success() {
                    return Err(Error::Provider(format!(
                        "Fermeture d’onglet refusée ({})",
                        status.as_u16()
                    )));
                }
                Ok(json!({ "ok": true }))
            }
            other => Err(Error::Provider(format!(
                "Transport CDP non câblé : {other} (nécessite un client WebSocket, absent de cette crate)."
            ))),
        }
    }
}

#[derive(Debug, Default)]
struct Inner {
    state: BrowserState,
    visible: bool,
    url: String,
    title: String,
    target_id: Option<String>,
    challenge: Option<String>,
    domains: Vec<String>,
}

impl Default for BrowserState {
    fn default() -> Self {
        Self::Idle
    }
}

/// One browser session, shared behind an `Arc`.
pub struct BrowserSession {
    inner: Arc<Mutex<Inner>>,
    transport: Arc<dyn CdpTransport>,
}

impl BrowserSession {
    /// Build a session on a transport; `domains` is the host allowlist.
    pub fn new(transport: Arc<dyn CdpTransport>, domains: Vec<String>) -> Self {
        Self {
            inner: Arc::new(Mutex::new(Inner { domains, ..Default::default() })),
            transport,
        }
    }

    /// Session sharing the same transport and lock (cheap clone).
    pub fn handle(&self) -> Self {
        Self { inner: self.inner.clone(), transport: self.transport.clone() }
    }

    /// Current status for the UI.
    pub fn status(&self) -> BrowserStatus {
        let inner = self.lock();
        BrowserStatus {
            open: inner.state != BrowserState::Idle,
            visible: inner.visible,
            url: inner.url.clone(),
            title: inner.title.clone(),
        }
    }

    /// Current lifecycle state.
    pub fn state(&self) -> BrowserState {
        self.lock().state
    }

    /// Pending human challenge, if any.
    pub fn challenge(&self) -> Option<String> {
        self.lock().challenge.clone()
    }

    /// Show the browser window (the caller owns the real window).
    pub fn show(&self) {
        self.lock().visible = true;
    }

    /// Hide the browser window.
    pub fn hide(&self) {
        self.lock().visible = false;
    }

    /// Open one http(s) URL in a new tab.
    pub async fn open(&self, raw_url: &str, show: bool) -> Result<String> {
        let url = normalize_browser_url(raw_url)?;
        let domains = self.lock().domains.clone();
        if !host_allowed(&url, &domains) {
            let host = reqwest::Url::parse(&url)
                .ok()
                .and_then(|parsed| parsed.host_str().map(str::to_string))
                .unwrap_or_default();
            return Err(Error::policy(format!(
                "Domaine non autorisé : {host}. Liste autorisée : {}.",
                domains.join(", ")
            )));
        }
        {
            let mut inner = self.lock();
            inner.state = BrowserState::Starting;
            inner.visible = show;
        }
        let created = self.transport.call("Target.createTarget", json!({ "url": url })).await;
        let created = match created {
            Ok(value) => value,
            Err(error) => {
                self.lock().state = BrowserState::Idle;
                return Err(error);
            }
        };
        let target_id = created.get("id").and_then(Value::as_str).unwrap_or_default().to_string();
        {
            let mut inner = self.lock();
            inner.state = BrowserState::Ready;
            inner.url = url.clone();
            inner.target_id = if target_id.is_empty() { None } else { Some(target_id) };
            inner.title = created.get("title").and_then(Value::as_str).unwrap_or_default().to_string();
            inner.challenge = None;
        }
        Ok(format!(
            "Page ouverte dans le navigateur de l’agent : {url}. Le contenu de la page n’est pas encore lisible (transport WebSocket non branché)."
        ))
    }

    /// Snapshot of the current page. Needs `Runtime.evaluate` (WebSocket).
    pub async fn snapshot(&self) -> Result<String> {
        self.evaluate("document.body ? document.body.innerText : ''").await.map(|_| {
            "Instantané indisponible (transport WebSocket non branché).".to_string()
        })
    }

    /// Click one element reference from the latest snapshot.
    pub async fn click(&self, reference: &str) -> Result<String> {
        let target = clean_ref(reference)?;
        let script = format!(
            "(() => {{ const el = document.querySelector('[data-oh-ref=\"{target}\"]'); if (!el) return 'introuvable'; el.click(); return 'ok'; }})()"
        );
        self.evaluate(&script).await.map(|_| format!("Clic sur [{target}] demandé."))
    }

    /// Type into one element reference, optionally submitting.
    pub async fn type_text(&self, reference: &str, text: &str, submit: bool) -> Result<String> {
        let target = clean_ref(reference)?;
        let payload: String = text.chars().take(4000).collect();
        let encoded = serde_json::to_string(&payload)?;
        let script = format!(
            "(() => {{ const el = document.querySelector('[data-oh-ref=\"{target}\"]'); if (!el) return 'introuvable'; el.focus(); el.value = {encoded}; el.dispatchEvent(new Event('input', {{ bubbles: true }})); {} return 'ok'; }})()",
            if submit { "el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, bubbles: true }));" } else { "" }
        );
        self.evaluate(&script)
            .await
            .map(|_| format!("Saisie dans [{target}] demandée."))
    }

    /// Scroll the page by `pixels` (bounded).
    pub async fn scroll(&self, pixels: i64) -> Result<String> {
        let value = pixels.clamp(-5000, 5000);
        let script = format!("window.scrollBy({{ top: {value}, behavior: 'instant' }}); 'ok'");
        self.evaluate(&script)
            .await
            .map(|_| format!("Défilement de {value} px demandé."))
    }

    /// Capture the visible page. Needs `Page.captureScreenshot` (WebSocket).
    pub async fn screenshot(&self) -> Result<String> {
        self.transport.call("Page.captureScreenshot", json!({ "format": "jpeg", "quality": 72 })).await?;
        Ok("Capture effectuée.".to_string())
    }

    /// Close the tab and reset the session.
    pub async fn close(&self) -> Result<()> {
        let target_id = self.lock().target_id.clone();
        if let Some(id) = target_id {
            let _ = self
                .transport
                .call("Target.closeTarget", json!({ "targetId": id }))
                .await;
        }
        let mut inner = self.lock();
        inner.state = BrowserState::Idle;
        inner.visible = false;
        inner.url.clear();
        inner.title.clear();
        inner.target_id = None;
        inner.challenge = None;
        Ok(())
    }

    /// Bring the window forward and ask the user to act.
    pub fn request_user(&self, reason: &str) -> String {
        let reason: String = reason.chars().take(300).collect();
        let reason = if reason.trim().is_empty() { "terminer l’action".to_string() } else { reason };
        {
            let mut inner = self.lock();
            inner.visible = true;
            inner.state = BrowserState::Handoff;
            inner.challenge = Some(reason.clone());
        }
        format!(
            "La fenêtre du navigateur est affichée. Demande à l’utilisateur de {reason} puis, quand il confirme, reprends avec browser_snapshot. N’essaie pas de contourner une vérification."
        )
    }

    /// Detect a challenge in page text and start the handoff when one is found.
    pub fn check_challenge(&self, text: &str, html: &str) -> String {
        let challenge = detect_challenge(text, html);
        if challenge.is_empty() {
            return String::new();
        }
        {
            let mut inner = self.lock();
            inner.visible = true;
            inner.state = BrowserState::Handoff;
            inner.challenge = Some(challenge.clone());
        }
        format!(
            "⚠ Cette page demande une vérification humaine ({challenge}). La fenêtre du navigateur est affichée : demande à l’utilisateur de résoudre la vérification, puis reprends avec browser_snapshot."
        )
    }

    /// Clear the pending challenge once the user solved it.
    pub fn clear_challenge(&self) {
        let mut inner = self.lock();
        inner.challenge = None;
        if inner.state == BrowserState::Handoff {
            inner.state = if inner.target_id.is_some() { BrowserState::Ready } else { BrowserState::Idle };
        }
    }

    async fn evaluate(&self, script: &str) -> Result<Value> {
        self.transport
            .call("Runtime.evaluate", json!({ "expression": script, "returnByValue": true }))
            .await
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

/// Tool names the model can call, in the same order as the Electron build.
pub const BROWSER_TOOL_NAMES: [&str; 16] = [
    "browser_open",
    "browser_snapshot",
    "browser_click",
    "browser_type",
    "browser_press",
    "browser_scroll",
    "browser_back",
    "browser_forward",
    "browser_find",
    "browser_reader",
    "browser_select",
    "browser_wait_for",
    "browser_screenshot",
    "browser_wait",
    "browser_request_user",
    "browser_close",
];

/// True when `name` is an agent-browser tool.
pub fn is_browser_tool(name: &str) -> bool {
    BROWSER_TOOL_NAMES.contains(&name)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Minimal DevTools HTTP API: new tab, list, close.
    async fn mock_devtools() -> String {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        tokio::spawn(async move {
            loop {
                let Ok((mut socket, _)) = listener.accept().await else { return };
                use tokio::io::{AsyncReadExt, AsyncWriteExt};
                let mut buffer = vec![0u8; 8192];
                let read = socket.read(&mut buffer).await.unwrap_or(0);
                let request = String::from_utf8_lossy(&buffer[..read]).to_string();
                let first = request.lines().next().unwrap_or_default().to_string();
                let (status, body) = if first.starts_with("PUT /json/new") {
                    (
                        "200 OK",
                        r#"{"id":"TAB1","url":"https://example.org/","title":"Example"}"#.to_string(),
                    )
                } else if first.starts_with("GET /json/close/") {
                    ("200 OK", "Target is closing".to_string())
                } else if first.starts_with("GET /json/list") {
                    (
                        "200 OK",
                        r#"[{"id":"TAB1","url":"https://example.org/","title":"Example"}]"#.to_string(),
                    )
                } else {
                    ("404 Not Found", "{}".to_string())
                };
                let response = format!(
                    "HTTP/1.1 {status}\r\ncontent-type: application/json\r\ncontent-length: {}\r\nconnection: close\r\n\r\n{body}",
                    body.len()
                );
                let _ = socket.write_all(response.as_bytes()).await;
            }
        });
        format!("http://{address}")
    }

    #[tokio::test]
    async fn opens_and_closes_a_tab_over_the_http_api() {
        let base = mock_devtools().await;
        let transport = Arc::new(HttpCdpTransport::new(base).unwrap());
        let session = BrowserSession::new(transport, vec![]);

        assert_eq!(session.state(), BrowserState::Idle);
        session.open("example.org", false).await.unwrap();
        assert_eq!(session.state(), BrowserState::Ready);
        let status = session.status();
        assert!(status.open);
        assert_eq!(status.url, "https://example.org/");
        assert!(!status.visible);

        session.close().await.unwrap();
        assert_eq!(session.state(), BrowserState::Idle);
        assert!(!session.status().open);
        assert!(session.status().url.is_empty());
    }

    #[tokio::test]
    async fn refuses_a_host_outside_the_allowlist() {
        let base = mock_devtools().await;
        let transport = Arc::new(HttpCdpTransport::new(base).unwrap());
        let session = BrowserSession::new(transport, vec!["example.org".into()]);
        let error = session.open("https://other.net/", false).await.unwrap_err();
        assert!(error.to_string().contains("Domaine non autorisé"), "{error}");
        assert_eq!(session.state(), BrowserState::Idle);
    }

    #[tokio::test]
    async fn refuses_non_http_urls() {
        let base = mock_devtools().await;
        let transport = Arc::new(HttpCdpTransport::new(base).unwrap());
        let session = BrowserSession::new(transport, vec![]);
        assert!(session.open("file:///etc/passwd", false).await.unwrap_err().is_policy());
    }

    #[tokio::test]
    async fn page_reading_reports_the_missing_websocket_transport() {
        let base = mock_devtools().await;
        let transport = Arc::new(HttpCdpTransport::new(base).unwrap());
        let session = BrowserSession::new(transport, vec![]);
        session.open("example.org", false).await.unwrap();

        for result in [
            session.snapshot().await,
            session.click("e1").await,
            session.type_text("e2", "bonjour", true).await,
            session.scroll(400).await,
            session.screenshot().await,
        ] {
            let error = result.unwrap_err();
            assert!(
                error.to_string().contains("Transport CDP non câblé"),
                "{error}"
            );
        }

        let label = Error::Provider(String::new());
        assert!(!label.to_string().contains("Transport"));
    }

    #[tokio::test]
    async fn bad_references_are_refused_before_any_call() {
        let base = mock_devtools().await;
        let transport = Arc::new(HttpCdpTransport::new(base).unwrap());
        let session = BrowserSession::new(transport, vec![]);
        let error = session.click("e1\"]").await.unwrap_err();
        assert!(error.is_policy(), "{error}");
    }

    #[tokio::test]
    async fn listing_targets_goes_through_the_transport() {
        let base = mock_devtools().await;
        let transport = HttpCdpTransport::new(base).unwrap();
        let targets = transport.call("Target.getTargets", json!({})).await.unwrap();
        let list = targets["targetInfos"].as_array().unwrap();
        assert_eq!(list.len(), 1);
        assert_eq!(list[0]["id"], "TAB1");
        assert_eq!(list[0]["url"], "https://example.org/");
    }

    #[tokio::test]
    async fn unknown_methods_say_what_is_missing() {
        let transport = HttpCdpTransport::new("http://127.0.0.1:1").unwrap();
        let error = transport.call("Input.dispatchMouseEvent", json!({})).await.unwrap_err();
        assert!(error.to_string().contains("Transport CDP non câblé"), "{error}");
        assert!(error.to_string().contains("WebSocket"), "{error}");
    }

    #[test]
    fn challenge_detection_moves_the_session_to_handoff() {
        let transport = Arc::new(HttpCdpTransport::new("http://127.0.0.1:1").unwrap());
        let session = BrowserSession::new(transport, vec![]);
        assert_eq!(session.check_challenge("Bienvenue", ""), "");
        assert_eq!(session.state(), BrowserState::Idle);

        let warning = session.check_challenge("Please complete the reCAPTCHA", "");
        assert!(warning.contains("vérification humaine"), "{warning}");
        assert_eq!(session.state(), BrowserState::Handoff);
        assert_eq!(session.challenge().as_deref(), Some("captcha"));
        assert!(session.status().visible);

        session.clear_challenge();
        assert!(session.challenge().is_none());
        assert_eq!(session.state(), BrowserState::Idle);
    }

    #[test]
    fn request_user_shows_the_window_and_keeps_the_reason() {
        let transport = Arc::new(HttpCdpTransport::new("http://127.0.0.1:1").unwrap());
        let session = BrowserSession::new(transport, vec![]);
        let message = session.request_user("se connecter au site");
        assert!(message.contains("se connecter au site"));
        assert!(message.contains("browser_snapshot"));
        assert!(session.status().visible);
        assert_eq!(session.challenge().as_deref(), Some("se connecter au site"));
    }

    #[test]
    fn tool_names_match_the_electron_build() {
        assert_eq!(BROWSER_TOOL_NAMES.len(), 16);
        assert!(is_browser_tool("browser_open"));
        assert!(is_browser_tool("browser_close"));
        assert!(!is_browser_tool("read_file"));
    }

    #[test]
    fn query_encoding_escapes_reserved_characters() {
        assert_eq!(encode_query("https://example.org/a b"), "https%3A%2F%2Fexample.org%2Fa%20b");
        assert_eq!(encode_query("aZ0-_.~"), "aZ0-_.~");
    }
}
