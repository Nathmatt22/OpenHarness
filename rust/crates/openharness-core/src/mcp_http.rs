//! MCP "Streamable HTTP" transport (JSON-RPC 2.0 over HTTP POST).
//!
//! One request = one POST to the server URL. The server may answer with plain
//! JSON (`application/json`) or with an SSE stream (`text/event-stream`) that
//! eventually carries the response for our id. The `Mcp-Session-Id` returned by
//! `initialize` is echoed on every later request, and `MCP-Protocol-Version` is
//! sent once the handshake has settled.
//!
//! Authentication is header based (typically `Authorization: Bearer …` from the
//! config file). Full OAuth discovery/refresh is intentionally not implemented.

use std::collections::BTreeMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::Duration;

use futures_util::StreamExt;
use serde_json::{json, Value};

use crate::error::{Error, Result};
use crate::sse::SseParser;

const DEFAULT_ACCEPT: &str = "application/json, text/event-stream";
/// Cap on one non-streamed response body.
const MAX_BODY_BYTES: usize = 4 * 1024 * 1024;

fn truncate_chars(text: &str, max: usize) -> String {
    if text.chars().count() <= max {
        return text.to_string();
    }
    text.chars().take(max).collect()
}

fn transport_error(url: &str, timeout_ms: u64, error: &reqwest::Error) -> Error {
    if error.is_timeout() {
        Error::Provider(format!("Délai dépassé ({} s) — {url}.", timeout_ms / 1000))
    } else {
        Error::Provider(format!("Serveur MCP HTTP injoignable : {error}"))
    }
}

/// Resolve one JSON-RPC message into its result, or its error.
pub fn unwrap_message(message: &Value, id: u64) -> Result<Value> {
    if !message.is_object() {
        return Err(Error::Provider("Réponse MCP invalide.".to_string()));
    }
    if let Some(other) = message.get("id").filter(|value| !value.is_null()) {
        if other.as_u64() != Some(id) {
            return Err(Error::Provider("Réponse MCP pour une autre requête.".to_string()));
        }
    }
    if let Some(error) = message.get("error").filter(|value| !value.is_null()) {
        let text = error.get("message").and_then(Value::as_str).unwrap_or("Erreur MCP");
        let data = error
            .get("data")
            .filter(|value| !value.is_null())
            .map(|value| format!(" ({})", truncate_chars(&value.to_string(), 200)))
            .unwrap_or_default();
        return Err(Error::Provider(format!("{text}{data}")));
    }
    Ok(message.get("result").cloned().unwrap_or(Value::Null))
}

/// JSON-RPC 2.0 client over HTTP POST (JSON or SSE answer).
#[derive(Debug)]
pub struct HttpMcpTransport {
    client: reqwest::Client,
    url: String,
    headers: BTreeMap<String, String>,
    session_id: Mutex<String>,
    protocol_version: Mutex<String>,
    next_id: AtomicU64,
}

impl HttpMcpTransport {
    pub fn new(url: impl Into<String>, headers: BTreeMap<String, String>) -> Result<Self> {
        let client = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::limited(5))
            .build()?;
        Ok(Self {
            client,
            url: url.into(),
            headers,
            session_id: Mutex::new(String::new()),
            protocol_version: Mutex::new(String::new()),
            next_id: AtomicU64::new(1),
        })
    }

    /// Session id returned by `initialize` (empty before the handshake).
    pub fn session(&self) -> String {
        self.session_id.lock().map(|value| value.clone()).unwrap_or_default()
    }

    /// Remember the protocol version negotiated by `initialize`.
    pub fn set_protocol_version(&self, version: Option<&str>) {
        if let Some(version) = version.map(str::trim).filter(|value| !value.is_empty()) {
            if let Ok(mut slot) = self.protocol_version.lock() {
                *slot = version.to_string();
            }
        }
    }

    fn request_headers(&self) -> reqwest::header::HeaderMap {
        let mut map = reqwest::header::HeaderMap::new();
        if let Ok(value) = reqwest::header::HeaderValue::from_str(DEFAULT_ACCEPT) {
            map.insert(reqwest::header::ACCEPT, value);
        }
        for (name, value) in &self.headers {
            if let (Ok(name), Ok(value)) = (
                reqwest::header::HeaderName::from_bytes(name.as_bytes()),
                reqwest::header::HeaderValue::from_str(value),
            ) {
                map.insert(name, value);
            }
        }
        if let Ok(session) = self.session_id.lock() {
            if !session.is_empty() {
                if let Ok(value) = reqwest::header::HeaderValue::from_str(&session) {
                    map.insert("mcp-session-id", value);
                }
            }
        }
        if let Ok(version) = self.protocol_version.lock() {
            if !version.is_empty() {
                if let Ok(value) = reqwest::header::HeaderValue::from_str(&version) {
                    map.insert("mcp-protocol-version", value);
                }
            }
        }
        map
    }

    fn capture_session(&self, response: &reqwest::Response) {
        if let Some(value) = response.headers().get("mcp-session-id").and_then(|value| value.to_str().ok()) {
            let value = value.trim();
            if !value.is_empty() {
                if let Ok(mut slot) = self.session_id.lock() {
                    *slot = value.to_string();
                }
            }
        }
    }

    async fn post(&self, body: &Value, timeout_ms: u64) -> Result<reqwest::Response> {
        let response = self
            .client
            .post(&self.url)
            .headers(self.request_headers())
            .timeout(Duration::from_millis(timeout_ms))
            .json(body)
            .send()
            .await
            .map_err(|error| transport_error(&self.url, timeout_ms, &error))?;
        self.capture_session(&response);
        Ok(response)
    }

    /// POST one JSON-RPC request and return its `result`.
    pub async fn request(&self, method: &str, params: &Value, timeout_ms: u64) -> Result<Value> {
        let id = self.next_id.fetch_add(1, Ordering::SeqCst);
        let body = json!({ "jsonrpc": "2.0", "id": id, "method": method, "params": params });
        let response = self.post(&body, timeout_ms).await?;
        let status = response.status();
        if !status.is_success() {
            let detail = response.text().await.unwrap_or_default();
            let detail = truncate_chars(&detail.split_whitespace().collect::<Vec<_>>().join(" "), 200);
            let suffix = if detail.is_empty() { String::new() } else { format!(" — {detail}") };
            return Err(Error::Provider(format!("HTTP {}{suffix}", status.as_u16())));
        }
        let content_type = response
            .headers()
            .get("content-type")
            .and_then(|value| value.to_str().ok())
            .unwrap_or_default()
            .to_string();
        if content_type.contains("text/event-stream") {
            return self.read_sse(response, id, timeout_ms).await;
        }
        let text = response.text().await.map_err(|error| transport_error(&self.url, timeout_ms, &error))?;
        if text.trim().is_empty() {
            return Err(Error::Provider(format!("Réponse MCP vide pour {method}.")));
        }
        if text.len() > MAX_BODY_BYTES {
            return Err(Error::Provider("Réponse MCP trop volumineuse.".to_string()));
        }
        let message: Value = serde_json::from_str(&text)
            .map_err(|_| Error::Provider("Réponse MCP illisible (JSON attendu).".to_string()))?;
        unwrap_message(&message, id)
    }

    /// POST a JSON-RPC notification (no id, no response body).
    pub async fn notify(&self, method: &str, params: &Value) -> Result<()> {
        let body = json!({ "jsonrpc": "2.0", "method": method, "params": params });
        let response = self.post(&body, 30_000).await?;
        let status = response.status();
        let detail = response.text().await.unwrap_or_default();
        if !status.is_success() {
            let detail = truncate_chars(detail.trim(), 120);
            let suffix = if detail.is_empty() { String::new() } else { format!(" — {detail}") };
            return Err(Error::Provider(format!(
                "Notification MCP refusée (HTTP {}){suffix}",
                status.as_u16()
            )));
        }
        Ok(())
    }

    /// Read an SSE body until the response matching `id` arrives.
    async fn read_sse(&self, response: reqwest::Response, id: u64, timeout_ms: u64) -> Result<Value> {
        let mut parser = SseParser::default();
        let mut stream = response.bytes_stream();
        let deadline = tokio::time::Instant::now() + Duration::from_millis(timeout_ms);
        loop {
            let chunk = match tokio::time::timeout_at(deadline, stream.next()).await {
                Ok(Some(chunk)) => chunk.map_err(|error| transport_error(&self.url, timeout_ms, &error))?,
                Ok(None) => break,
                Err(_) => {
                    return Err(Error::Provider(format!(
                        "Délai dépassé ({} s) — réponse SSE.",
                        timeout_ms / 1000
                    )))
                }
            };
            let text = String::from_utf8_lossy(&chunk);
            for frame in parser.push(&text) {
                let Ok(message) = serde_json::from_str::<Value>(&frame.data) else { continue };
                if message.get("id").and_then(Value::as_u64) == Some(id) {
                    return unwrap_message(&message, id);
                }
            }
        }
        if let Some(frame) = parser.finish() {
            if let Ok(message) = serde_json::from_str::<Value>(&frame.data) {
                if message.get("id").and_then(Value::as_u64) == Some(id) {
                    return unwrap_message(&message, id);
                }
            }
        }
        Err(Error::Provider("Flux SSE MCP terminé sans réponse.".to_string()))
    }

    /// Best-effort session termination (some servers do not implement DELETE).
    pub async fn close(&self) {
        let session = self.session();
        if session.is_empty() {
            return;
        }
        let _ = self
            .client
            .delete(&self.url)
            .headers(self.request_headers())
            .timeout(Duration::from_secs(5))
            .send()
            .await;
        if let Ok(mut slot) = self.session_id.lock() {
            slot.clear();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn serve_once(response: String) -> String {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        std::thread::spawn(move || {
            use std::io::{Read, Write};
            if let Ok((mut socket, _)) = listener.accept() {
                let mut buffer = vec![0u8; 8192];
                let _ = socket.read(&mut buffer);
                let _ = socket.write_all(response.as_bytes());
                let _ = socket.flush();
            }
        });
        format!("http://{address}/mcp")
    }

    #[test]
    fn unwraps_results_and_errors() {
        let result = unwrap_message(&json!({ "jsonrpc": "2.0", "id": 3, "result": { "ok": true } }), 3).unwrap();
        assert_eq!(result["ok"], true);

        let error = unwrap_message(
            &json!({ "jsonrpc": "2.0", "id": 3, "error": { "message": "boom", "data": { "code": 7 } } }),
            3,
        )
        .unwrap_err();
        assert!(error.to_string().contains("boom"));
        assert!(error.to_string().contains("code"));

        let wrong = unwrap_message(&json!({ "id": 4, "result": {} }), 3).unwrap_err();
        assert!(wrong.to_string().contains("autre requête"));
    }

    #[tokio::test]
    async fn posts_and_reads_a_json_answer() {
        let body = r#"{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"read_file"}]}}"#;
        let response = format!(
            "HTTP/1.1 200 OK\r\ncontent-type: application/json\r\ncontent-length: {}\r\nconnection: close\r\n\r\n{}",
            body.len(),
            body
        );
        let url = serve_once(response);
        let transport = HttpMcpTransport::new(url, BTreeMap::new()).unwrap();
        let result = transport.request("tools/list", &json!({}), 10_000).await.unwrap();
        assert_eq!(result["tools"][0]["name"], "read_file");
    }

    #[tokio::test]
    async fn reads_the_matching_frame_from_an_sse_answer() {
        let body = "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{}}\n\n\
data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\"}}\n\n";
        let response = format!(
            "HTTP/1.1 200 OK\r\ncontent-type: text/event-stream\r\nconnection: close\r\n\r\n{body}"
        );
        let url = serve_once(response);
        let transport = HttpMcpTransport::new(url, BTreeMap::new()).unwrap();
        let result = transport
            .request("initialize", &json!({ "protocolVersion": "2025-03-26" }), 10_000)
            .await
            .unwrap();
        assert_eq!(result["protocolVersion"], "2025-03-26");
    }

    #[tokio::test]
    async fn http_status_failures_are_reported() {
        let response = "HTTP/1.1 500 Internal Server Error\r\ncontent-type: text/plain\r\ncontent-length: 7\r\nconnection: close\r\n\r\npété :(";
        let url = serve_once(response.to_string());
        let transport = HttpMcpTransport::new(url, BTreeMap::new()).unwrap();
        let error = transport.request("tools/list", &json!({}), 10_000).await.unwrap_err();
        assert!(error.to_string().contains("HTTP 500"), "{error}");
    }
}
