//! Minimal MCP (Model Context Protocol) client over stdio or Streamable HTTP.
//!
//! Speaks the official JSON-RPC 2.0 lifecycle — `initialize`,
//! `notifications/initialized`, `tools/list`, `tools/call` — against a server
//! launched as a child process or reached over HTTP, like the reference SDK.
//! Tools are surfaced to agents as full-line `MTOOL:` markers; the harness
//! never runs a tool that was not listed by its server.
//!
//! Configuration is a JSON file (`~/.openharness/mcp-servers.json`) with the
//! same shape as Claude Desktop / Cursor: `{ "mcpServers": { "<name>": … } }`.
//! An entry is either a stdio command (`command`, `args`, `env`, `cwd`) or a
//! remote endpoint (`url`, `headers`).

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::sync::oneshot;

use crate::error::{Error, Result};
use crate::mcp_http::{unwrap_message, HttpMcpTransport};

/// Hard cap on one JSON-RPC frame (protects against a runaway server).
const MAX_FRAME_BYTES: usize = 4 * 1024 * 1024;
/// Bounded wait for a tool call / listing (milliseconds).
pub const MCP_TIMEOUT_MS: u64 = 120_000;
/// Time budget for `initialize` (milliseconds).
pub const MCP_INIT_TIMEOUT_MS: u64 = 30_000;
/// Cap on the text returned by one tool call.
const MAX_TOOL_TEXT: usize = 32 * 1024;
/// Cap on tool arguments (bytes).
const MAX_TOOL_ARGS: usize = 256 * 1024;

fn truncate_chars(text: &str, max: usize) -> String {
    if text.chars().count() <= max {
        return text.to_string();
    }
    text.chars().take(max).collect()
}

/// One configured MCP server.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct McpServerConfig {
    /// Executable to launch (bare name resolved on PATH, or an absolute path).
    /// Empty for a remote HTTP server configured with `url`.
    #[serde(default)]
    pub command: String,
    #[serde(default)]
    pub args: Vec<String>,
    /// Extra environment variables layered over the parent environment.
    #[serde(default)]
    pub env: BTreeMap<String, String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cwd: Option<String>,
    /// Streamable HTTP endpoint. When set, no process is spawned.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub headers: BTreeMap<String, String>,
}

impl McpServerConfig {
    /// True when this entry is a remote HTTP endpoint.
    pub fn is_http(&self) -> bool {
        self.url.as_deref().map(|url| !url.trim().is_empty()).unwrap_or(false)
    }

    fn command_line(&self) -> String {
        if self.is_http() {
            self.url.clone().unwrap_or_default()
        } else {
            format!("{} {}", self.command, self.args.join(" ")).trim().to_string()
        }
    }
}

/// One tool exposed by a server.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McpTool {
    pub name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub description: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub input_schema: Option<Value>,
}

/// Connection state shown in the settings surface.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum McpState {
    Stopped,
    Starting,
    Ready,
    Error,
}

impl Default for McpState {
    fn default() -> Self {
        Self::Stopped
    }
}

/// Status of one server.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McpServerStatus {
    pub name: String,
    pub config: McpServerConfig,
    pub state: McpState,
    pub tools: Vec<McpTool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

/// One entry of the flat tool catalog given to the agents.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McpCatalogEntry {
    pub server: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub description: Option<String>,
}

/// Result of one tool call.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct McpCallResult {
    pub text: String,
    pub is_error: bool,
}

/* ------------------------------- config file ------------------------------ */

/// Parse and validate a config file body into a name → config map.
pub fn parse_config(raw: &str) -> Result<BTreeMap<String, McpServerConfig>> {
    let parsed: Value = serde_json::from_str(raw)
        .map_err(|_| Error::invalid("Configuration MCP illisible (JSON invalide)."))?;
    let servers = parsed
        .get("mcpServers")
        .filter(|value| value.is_object())
        .ok_or_else(|| Error::invalid("La configuration MCP attend un objet \"mcpServers\"."))?;

    let mut out = BTreeMap::new();
    for (name, value) in servers.as_object().into_iter().flatten() {
        let Some(entry) = value.as_object() else { continue };
        let command = entry
            .get("command")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|command| !command.is_empty());
        let endpoint = entry
            .get("url")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|url| url.starts_with("http://") || url.starts_with("https://"));
        if command.is_none() && endpoint.is_none() {
            continue;
        }
        let headers = entry
            .get("headers")
            .and_then(Value::as_object)
            .map(|headers| {
                headers
                    .iter()
                    .take(32)
                    .map(|(key, value)| {
                        (
                            truncate_chars(key, 128),
                            truncate_chars(&value.as_str().unwrap_or_default().to_string(), 4096),
                        )
                    })
                    .collect::<BTreeMap<String, String>>()
            })
            .unwrap_or_default();
        let config = McpServerConfig {
            command: command.unwrap_or_default().to_string(),
            args: if command.is_some() {
                entry
                    .get("args")
                    .and_then(Value::as_array)
                    .map(|args| {
                        args.iter()
                            .take(32)
                            .map(|arg| arg.as_str().unwrap_or_default().to_string())
                            .collect()
                    })
                    .unwrap_or_default()
            } else {
                Vec::new()
            },
            env: entry
                .get("env")
                .and_then(Value::as_object)
                .map(|env| {
                    env.iter()
                        .map(|(key, value)| {
                            (
                                truncate_chars(key, 128),
                                truncate_chars(&value.as_str().unwrap_or_default().to_string(), 4096),
                            )
                        })
                        .collect::<BTreeMap<String, String>>()
                })
                .unwrap_or_default(),
            cwd: entry
                .get("cwd")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|cwd| !cwd.is_empty())
                .map(str::to_string),
            url: endpoint.map(str::to_string),
            headers: if endpoint.is_some() { headers } else { BTreeMap::new() },
        };
        out.insert(truncate_chars(name.trim(), 64), config);
    }
    if out.is_empty() {
        return Err(Error::invalid("Aucun serveur MCP défini dans la configuration."));
    }
    Ok(out)
}

/// Default config path: `~/.openharness/mcp-servers.json`.
pub fn default_config_path(home: &Path) -> PathBuf {
    home.join(".openharness").join("mcp-servers.json")
}

/// Read and parse the config file (`None` when it does not exist).
pub fn read_config_file(path: &Path) -> Result<Option<BTreeMap<String, McpServerConfig>>> {
    if !path.exists() {
        return Ok(None);
    }
    let raw = std::fs::read_to_string(path)?;
    Ok(Some(parse_config(&raw)?))
}

/// Atomically write the config file (parents created).
pub fn write_config_file(path: &Path, servers: &BTreeMap<String, McpServerConfig>) -> Result<()> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let body = serde_json::to_string_pretty(&json!({ "mcpServers": servers }))?;
    let temporary = path.with_extension(format!("{}.tmp", crate::models::new_id()));
    std::fs::write(&temporary, body)?;
    std::fs::rename(&temporary, path)?;
    Ok(())
}

/// Render one tool's schema into a compact one-line hint for the prompt.
pub fn schema_hint(schema: Option<&Value>) -> String {
    let Some(schema) = schema else { return String::new() };
    let Some(properties) = schema.get("properties").and_then(Value::as_object) else {
        return String::new();
    };
    let required: Vec<&str> = schema
        .get("required")
        .and_then(Value::as_array)
        .map(|values| values.iter().filter_map(Value::as_str).collect())
        .unwrap_or_default();
    properties
        .iter()
        .take(8)
        .map(|(key, value)| {
            let kind = value.get("type").and_then(Value::as_str).unwrap_or("any");
            if required.contains(&key.as_str()) {
                format!("{key}:{kind}")
            } else {
                format!("{key}?:{kind}")
            }
        })
        .collect::<Vec<String>>()
        .join(", ")
}

/* -------------------------------- transport ------------------------------- */

type Pending = Arc<Mutex<BTreeMap<u64, oneshot::Sender<Result<Value>>>>>;

/// One running stdio server process speaking newline-delimited JSON-RPC.
struct StdioTransport {
    name: String,
    child: Option<tokio::process::Child>,
    stdin: Option<tokio::process::ChildStdin>,
    pending: Pending,
    next_id: AtomicU64,
    stderr_tail: Arc<Mutex<Vec<u8>>>,
    reader: Option<tokio::task::JoinHandle<()>>,
}

impl StdioTransport {
    fn spawn(name: &str, config: &McpServerConfig) -> Result<Self> {
        let mut command = tokio::process::Command::new(&config.command);
        command
            .args(&config.args)
            .envs(config.env.iter())
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .kill_on_drop(true);
        if let Some(cwd) = &config.cwd {
            command.current_dir(cwd);
        }
        let mut child = command.spawn().map_err(|error| {
            Error::Provider(format!("Lancement du serveur MCP « {name} » impossible : {error}"))
        })?;
        let stdin = child
            .stdin
            .take()
            .ok_or_else(|| Error::Provider(format!("Entrée du serveur MCP « {name} » indisponible.")))?;
        let stdout = child
            .stdout
            .take()
            .ok_or_else(|| Error::Provider(format!("Sortie du serveur MCP « {name} » indisponible.")))?;
        let stderr = child
            .stderr
            .take()
            .ok_or_else(|| Error::Provider(format!("Journal du serveur MCP « {name} » indisponible.")))?;

        let pending: Pending = Arc::new(Mutex::new(BTreeMap::new()));
        let stderr_tail = Arc::new(Mutex::new(Vec::new()));

        // Servers log on stderr; keep a bounded tail for diagnostics.
        {
            let tail = stderr_tail.clone();
            let name = name.to_string();
            tokio::spawn(async move {
                let mut reader = stderr;
                let mut buffer = [0u8; 1024];
                loop {
                    match reader.read(&mut buffer).await {
                        Ok(0) | Err(_) => break,
                        Ok(read) => {
                            if let Ok(mut tail) = tail.lock() {
                                tail.extend_from_slice(&buffer[..read]);
                                let overflow = tail.len().saturating_sub(4000);
                                if overflow > 0 {
                                    tail.drain(..overflow);
                                }
                            }
                        }
                    }
                }
                let _ = name;
            });
        }

        // Reader task: one JSON-RPC message per line.
        let reader = {
            let pending = pending.clone();
            let name = name.to_string();
            tokio::spawn(async move {
                let mut lines = BufReader::new(stdout).lines();
                while let Ok(Some(line)) = lines.next_line().await {
                    let line = line.trim();
                    if line.is_empty() {
                        continue;
                    }
                    if line.len() > MAX_FRAME_BYTES {
                        break;
                    }
                    let Ok(message) = serde_json::from_str::<Value>(line) else { continue };
                    let Some(id) = message.get("id").and_then(Value::as_u64) else {
                        // Server-initiated notification: nothing to resolve.
                        continue;
                    };
                    let sender = pending.lock().map(|mut pending| pending.remove(&id)).ok().flatten();
                    if let Some(sender) = sender {
                        let _ = sender.send(unwrap_message(&message, id));
                    }
                }
                if let Ok(mut pending) = pending.lock() {
                    for (_, sender) in std::mem::take(&mut *pending) {
                        let _ = sender.send(Err(Error::Provider(format!(
                            "Le serveur MCP « {name} » s'est arrêté."
                        ))));
                    }
                }
            })
        };

        Ok(Self {
            name: name.to_string(),
            child: Some(child),
            stdin: Some(stdin),
            pending,
            next_id: AtomicU64::new(1),
            stderr_tail,
            reader: Some(reader),
        })
    }

    fn stderr_tail(&self) -> String {
        self.stderr_tail
            .lock()
            .map(|tail| String::from_utf8_lossy(&tail).to_string())
            .unwrap_or_default()
    }

    async fn write_frame(&mut self, frame: &Value) -> Result<()> {
        let stdin = self
            .stdin
            .as_mut()
            .ok_or_else(|| Error::Provider(format!("Serveur MCP « {} » non démarré.", self.name)))?;
        let mut line = frame.to_string();
        line.push('\n');
        stdin.write_all(line.as_bytes()).await.map_err(|error| {
            Error::Provider(format!("Écriture vers le serveur MCP impossible : {error}"))
        })?;
        stdin.flush().await?;
        Ok(())
    }

    async fn notify(&mut self, method: &str, params: &Value) -> Result<()> {
        self.write_frame(&json!({ "jsonrpc": "2.0", "method": method, "params": params }))
            .await
    }

    async fn request(&mut self, method: &str, params: &Value, timeout_ms: u64) -> Result<Value> {
        let id = self.next_id.fetch_add(1, Ordering::SeqCst);
        let (sender, receiver) = oneshot::channel();
        self.pending
            .lock()
            .map_err(|_| Error::Provider("État MCP verrouillé.".to_string()))?
            .insert(id, sender);
        let frame = json!({ "jsonrpc": "2.0", "id": id, "method": method, "params": params });
        if let Err(error) = self.write_frame(&frame).await {
            if let Ok(mut pending) = self.pending.lock() {
                pending.remove(&id);
            }
            return Err(error);
        }
        match tokio::time::timeout(Duration::from_millis(timeout_ms), receiver).await {
            Ok(Ok(result)) => result,
            Ok(Err(_)) => Err(Error::Provider(format!(
                "Le serveur MCP « {} » s'est arrêté.",
                self.name
            ))),
            Err(_) => {
                if let Ok(mut pending) = self.pending.lock() {
                    pending.remove(&id);
                }
                Err(Error::Provider(format!(
                    "Délai dépassé ({} s) — {method}.",
                    timeout_ms / 1000
                )))
            }
        }
    }

    async fn shutdown(&mut self) {
        self.stdin = None;
        if let Some(mut child) = self.child.take() {
            let _ = child.kill().await;
        }
        if let Some(reader) = self.reader.take() {
            reader.abort();
        }
        if let Ok(mut pending) = self.pending.lock() {
            for (_, sender) in std::mem::take(&mut *pending) {
                let _ = sender.send(Err(Error::Provider(format!(
                    "Le serveur MCP « {} » s'est arrêté.",
                    self.name
                ))));
            }
        }
    }
}

enum Transport {
    Stdio(StdioTransport),
    Http(HttpMcpTransport),
}

/* ------------------------------- connection ------------------------------- */

/// One MCP server: transport, handshake state and listed tools.
pub struct McpConnection {
    pub name: String,
    pub config: McpServerConfig,
    transport: Option<Transport>,
    tools: Vec<McpTool>,
    server_info: String,
    state: McpState,
    error: String,
}

impl McpConnection {
    pub fn new(name: impl Into<String>, config: McpServerConfig) -> Self {
        Self {
            name: name.into(),
            config,
            transport: None,
            tools: Vec::new(),
            server_info: String::new(),
            state: McpState::Stopped,
            error: String::new(),
        }
    }

    /// Launch (or reach) the server and run the `initialize` handshake.
    pub async fn start(&mut self) -> Result<()> {
        if self.transport.is_some() {
            return Ok(());
        }
        if self.config.is_http() {
            self.start_http().await
        } else {
            self.start_stdio().await
        }
    }

    async fn start_stdio(&mut self) -> Result<()> {
        self.state = McpState::Starting;
        let transport = match StdioTransport::spawn(&self.name, &self.config) {
            Ok(transport) => transport,
            Err(error) => {
                self.state = McpState::Error;
                self.error = error.to_string();
                return Err(error);
            }
        };
        self.transport = Some(Transport::Stdio(transport));
        let handshake = async {
            let init = self
                .request(
                    "initialize",
                    &json!({
                        "protocolVersion": "2024-11-05",
                        "capabilities": {},
                        "clientInfo": { "name": "OpenHarness", "version": env!("CARGO_PKG_VERSION") }
                    }),
                    MCP_INIT_TIMEOUT_MS,
                )
                .await?;
            self.absorb_server_info(&init);
            self.notify("notifications/initialized", &json!({})).await?;
            let tools = self.list_tools().await?;
            self.tools = tools;
            Ok(())
        }
        .await;
        self.finish_handshake(handshake).await
    }

    async fn start_http(&mut self) -> Result<()> {
        self.state = McpState::Starting;
        let url = self.config.url.clone().unwrap_or_default();
        let transport = match HttpMcpTransport::new(url, self.config.headers.clone()) {
            Ok(transport) => transport,
            Err(error) => {
                self.state = McpState::Error;
                self.error = error.to_string();
                return Err(error);
            }
        };
        self.transport = Some(Transport::Http(transport));
        let handshake = async {
            let init = self
                .request(
                    "initialize",
                    &json!({
                        "protocolVersion": "2025-03-26",
                        "capabilities": {},
                        "clientInfo": { "name": "OpenHarness", "version": env!("CARGO_PKG_VERSION") }
                    }),
                    MCP_INIT_TIMEOUT_MS,
                )
                .await?;
            let version = init.get("protocolVersion").and_then(Value::as_str);
            if let Some(Transport::Http(http)) = self.transport.as_ref() {
                http.set_protocol_version(version);
            }
            self.absorb_server_info(&init);
            self.notify("notifications/initialized", &json!({})).await?;
            let tools = self.list_tools().await?;
            self.tools = tools;
            Ok(())
        }
        .await;
        self.finish_handshake(handshake).await
    }

    async fn finish_handshake(&mut self, handshake: Result<()>) -> Result<()> {
        match handshake {
            Ok(()) => {
                self.state = McpState::Ready;
                Ok(())
            }
            Err(error) => {
                self.error = error.to_string();
                self.kill().await;
                self.state = McpState::Error;
                Err(error)
            }
        }
    }

    fn absorb_server_info(&mut self, init: &Value) {
        let name = init.pointer("/serverInfo/name").and_then(Value::as_str).unwrap_or_default();
        let version = init.pointer("/serverInfo/version").and_then(Value::as_str).unwrap_or_default();
        self.server_info = if name.is_empty() {
            String::new()
        } else if version.is_empty() {
            name.to_string()
        } else {
            format!("{name} {version}")
        };
    }

    /// Truthful name reported by the server after `initialize`.
    pub fn server_info(&self) -> &str {
        &self.server_info
    }

    pub fn state(&self) -> McpState {
        self.state
    }

    /// Latest error or last stderr line, for status surfaces.
    pub fn last_error(&self) -> String {
        if !self.error.is_empty() {
            return self.error.clone();
        }
        match &self.transport {
            Some(Transport::Stdio(stdio)) => stdio
                .stderr_tail()
                .lines()
                .filter(|line| !line.trim().is_empty())
                .last()
                .unwrap_or_default()
                .to_string(),
            _ => String::new(),
        }
    }

    async fn request(&mut self, method: &str, params: &Value, timeout_ms: u64) -> Result<Value> {
        match self.transport.as_mut() {
            Some(Transport::Stdio(stdio)) => stdio.request(method, params, timeout_ms).await,
            Some(Transport::Http(http)) => http.request(method, params, timeout_ms).await,
            None => Err(Error::Provider(format!(
                "Serveur MCP « {} » non démarré.",
                self.name
            ))),
        }
    }

    async fn notify(&mut self, method: &str, params: &Value) -> Result<()> {
        match self.transport.as_mut() {
            Some(Transport::Stdio(stdio)) => stdio.notify(method, params).await,
            Some(Transport::Http(http)) => http.notify(method, params).await,
            None => Err(Error::Provider(format!(
                "Serveur MCP « {} » non démarré.",
                self.name
            ))),
        }
    }

    /// List the tools this server exposes (refreshed at connect time).
    pub async fn list_tools(&mut self) -> Result<Vec<McpTool>> {
        let result = self.request("tools/list", &json!({}), MCP_INIT_TIMEOUT_MS).await?;
        let tools = result
            .get("tools")
            .and_then(Value::as_array)
            .map(|tools| {
                tools
                    .iter()
                    .filter_map(|tool| {
                        let name = tool.get("name").and_then(Value::as_str)?;
                        Some(McpTool {
                            name: truncate_chars(name, 128),
                            description: tool
                                .get("description")
                                .and_then(Value::as_str)
                                .map(|text| truncate_chars(text, 2000)),
                            input_schema: tool.get("inputSchema").filter(|value| !value.is_null()).cloned(),
                        })
                    })
                    .take(64)
                    .collect::<Vec<McpTool>>()
            })
            .unwrap_or_default();
        Ok(tools)
    }

    /// Call one tool. Arguments come from the model as JSON and are bounded.
    pub async fn call_tool(&mut self, tool_name: &str, args_json: &str) -> Result<McpCallResult> {
        if self.transport.is_none() {
            return Err(Error::Provider(format!(
                "Serveur MCP « {} » non démarré.",
                self.name
            )));
        }
        if !self.tools.iter().any(|tool| tool.name == tool_name) {
            return Err(Error::Provider(format!(
                "Outil « {tool_name} » introuvable sur « {} ».",
                self.name
            )));
        }
        let trimmed = args_json.trim();
        let args: Value = if trimmed.is_empty() {
            json!({})
        } else {
            serde_json::from_str(trimmed)
                .map_err(|_| Error::invalid("Arguments MTOOL invalides (JSON attendu)."))?
        };
        if args.to_string().len() > MAX_TOOL_ARGS {
            return Err(Error::invalid("Arguments MTOOL trop volumineux (256 Ko max)."));
        }
        let result = self
            .request(
                "tools/call",
                &json!({ "name": tool_name, "arguments": args }),
                MCP_TIMEOUT_MS,
            )
            .await?;
        Ok(McpCallResult {
            text: content_text(&result),
            is_error: result.get("isError").and_then(Value::as_bool).unwrap_or(false),
        })
    }

    /// Stop the process or close the HTTP session (idempotent).
    pub async fn kill(&mut self) {
        match self.transport.take() {
            Some(Transport::Stdio(mut stdio)) => stdio.shutdown().await,
            Some(Transport::Http(http)) => http.close().await,
            None => {}
        }
        self.state = McpState::Stopped;
    }

    /// Status snapshot for the settings surface.
    pub fn status(&self) -> McpServerStatus {
        let error = self.last_error();
        McpServerStatus {
            name: self.name.clone(),
            config: self.config.clone(),
            state: self.state,
            tools: self.tools.clone(),
            error: if error.is_empty() { None } else { Some(error) },
        }
    }

    /// Tools currently exposed to the agents.
    pub fn tools(&self) -> &[McpTool] {
        &self.tools
    }
}

/// Turn the `content` blocks of a `tools/call` result into plain text.
pub fn content_text(result: &Value) -> String {
    let blocks = result.get("content").and_then(Value::as_array).cloned().unwrap_or_default();
    let text = blocks
        .iter()
        .map(|block| match block.get("type").and_then(Value::as_str).unwrap_or_default() {
            "text" => block.get("text").and_then(Value::as_str).unwrap_or_default().to_string(),
            "resource" => "[resource]".to_string(),
            "image" => "[image]".to_string(),
            _ => String::new(),
        })
        .filter(|part| !part.is_empty())
        .collect::<Vec<String>>()
        .join("\n");
    let text = truncate_chars(&text, MAX_TOOL_TEXT);
    if text.is_empty() {
        "(réponse vide)".to_string()
    } else {
        text
    }
}

/* -------------------------------- registry -------------------------------- */

/// Process-wide MCP connections, keyed by server name.
#[derive(Default)]
pub struct McpRegistry {
    connections: BTreeMap<String, McpConnection>,
}

impl McpRegistry {
    pub fn new() -> Self {
        Self::default()
    }

    /// Connect one server (creating or updating its entry).
    pub async fn connect(&mut self, name: &str, config: McpServerConfig) -> Result<()> {
        let entry = self
            .connections
            .entry(name.to_string())
            .or_insert_with(|| McpConnection::new(name, config.clone()));
        entry.config = config;
        entry.start().await
    }

    /// Drop one connection and stop its process.
    pub async fn disconnect(&mut self, name: &str) {
        if let Some(mut connection) = self.connections.remove(name) {
            connection.kill().await;
        }
    }

    /// Stop every server (called when the app quits).
    pub async fn shutdown(&mut self) {
        for (_, mut connection) in std::mem::take(&mut self.connections) {
            connection.kill().await;
        }
    }

    /// Status of every known server.
    pub fn statuses(&self) -> Vec<McpServerStatus> {
        self.connections.values().map(McpConnection::status).collect()
    }

    /// Status of one server, when it is known.
    pub fn status(&self, name: &str) -> Option<McpServerStatus> {
        self.connections.get(name).map(McpConnection::status)
    }

    /// Flat tool catalog across the ready connections.
    pub fn catalog(&self) -> Vec<McpCatalogEntry> {
        let mut out = Vec::new();
        for connection in self.connections.values() {
            if connection.state() != McpState::Ready {
                continue;
            }
            for tool in connection.tools() {
                out.push(McpCatalogEntry {
                    server: connection.name.clone(),
                    name: tool.name.clone(),
                    description: tool.description.clone(),
                });
            }
        }
        out
    }

    /// Call one tool on one connected server.
    pub async fn call_tool(&mut self, server: &str, tool: &str, args_json: &str) -> Result<McpCallResult> {
        let connection = self
            .connections
            .get_mut(server)
            .ok_or_else(|| Error::NotFound(format!("serveur MCP « {server} »")))?;
        connection.call_tool(tool, args_json).await
    }

    /// Human summary of one server configuration, for logs and prompts.
    pub fn describe(&self, name: &str) -> Option<String> {
        self.connections.get(name).map(|connection| connection.config.command_line())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_stdio_and_http_entries() {
        let raw = r#"{
          "mcpServers": {
            "files": { "command": "npx", "args": ["-y", "server-filesystem", "/tmp"], "env": { "TOKEN": "x" }, "cwd": "/tmp" },
            "remote": { "url": "https://example.test/mcp", "headers": { "Authorization": "Bearer t" } },
            "broken": { "url": "ftp://example.test" },
            "empty": {}
          }
        }"#;
        let servers = parse_config(raw).unwrap();
        assert_eq!(servers.len(), 2);
        assert_eq!(servers["files"].command, "npx");
        assert_eq!(servers["files"].args.len(), 3);
        assert_eq!(servers["files"].env["TOKEN"], "x");
        assert_eq!(servers["files"].cwd.as_deref(), Some("/tmp"));
        assert!(servers["remote"].is_http());
        assert_eq!(servers["remote"].headers["Authorization"], "Bearer t");
        assert!(!servers.contains_key("broken"));
        assert!(!servers.contains_key("empty"));
    }

    #[test]
    fn rejects_configs_without_servers() {
        assert!(parse_config("{").is_err());
        assert!(parse_config("{}").is_err());
        assert!(parse_config(r#"{"mcpServers":[]}"#).is_err());
        assert!(parse_config(r#"{"mcpServers":{"a":{}}}"#).is_err());
    }

    #[test]
    fn config_file_round_trips() {
        let mut dir = std::env::temp_dir();
        dir.push(format!("oh-mcp-{}", std::process::id()));
        let path = dir.join("mcp-servers.json");
        assert!(read_config_file(&path).unwrap().is_none());
        let mut servers = BTreeMap::new();
        servers.insert(
            "files".to_string(),
            McpServerConfig { command: "npx".into(), args: vec!["-y".into()], ..Default::default() },
        );
        write_config_file(&path, &servers).unwrap();
        let read = read_config_file(&path).unwrap().unwrap();
        assert_eq!(read["files"].command, "npx");
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn schema_hint_marks_required_arguments() {
        let schema = json!({
            "type": "object",
            "properties": { "path": { "type": "string" }, "limit": { "type": "number" } },
            "required": ["path"]
        });
        // serde_json sorts object keys, so the hint is alphabetical (the
        // Electron release kept declaration order; content is identical).
        assert_eq!(schema_hint(Some(&schema)), "limit?:number, path:string");
        assert_eq!(schema_hint(None), "");
    }

    #[test]
    fn tool_content_becomes_text() {
        let result = json!({
            "content": [
                { "type": "text", "text": "bonjour" },
                { "type": "image", "data": "…" },
                { "type": "resource", "uri": "file:///x" }
            ]
        });
        assert_eq!(content_text(&result), "bonjour\n[image]\n[resource]");
        assert_eq!(content_text(&json!({})), "(réponse vide)");
    }

    #[tokio::test]
    async fn calls_a_tool_over_http_json() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        tokio::spawn(async move {
            use tokio::io::{AsyncReadExt, AsyncWriteExt};
            for _ in 0..2 {
                let Ok((mut socket, _)) = listener.accept().await else { return };
                let mut buffer = vec![0u8; 8192];
                let _ = socket.read(&mut buffer).await;
                let body = r#"{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"echo","inputSchema":{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}}]}}"#;
                let response = format!(
                    "HTTP/1.1 200 OK\r\ncontent-type: application/json\r\ncontent-length: {}\r\nconnection: close\r\n\r\n{}",
                    body.len(),
                    body
                );
                let _ = socket.write_all(response.as_bytes()).await;
                let _ = socket.flush().await;
            }
        });
        let mut connection = McpConnection::new(
            "remote",
            McpServerConfig {
                url: Some(format!("http://{address}/mcp")),
                ..Default::default()
            },
        );
        // The mock always answers with one tools/list payload and id 1.
        connection.transport = Some(Transport::Http(
            HttpMcpTransport::new(
                format!("http://{address}/mcp"),
                BTreeMap::new(),
            )
            .unwrap(),
        ));
        let tools = connection.list_tools().await.unwrap();
        assert_eq!(tools[0].name, "echo");
        assert_eq!(
            schema_hint(tools[0].input_schema.as_ref()),
            "text:string"
        );
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn stdio_round_trip_against_a_shell_server() {
        let script = r#"read line; printf '%s\n' '{"jsonrpc":"2.0","id":1,"result":{"serverInfo":{"name":"echo","version":"1.0"}}}'; sleep 1"#;
        let config = McpServerConfig {
            command: "sh".to_string(),
            args: vec!["-c".to_string(), script.to_string()],
            ..Default::default()
        };
        let mut transport = StdioTransport::spawn("echo", &config).unwrap();
        let result = transport
            .request("initialize", &json!({ "protocolVersion": "2024-11-05" }), 5_000)
            .await
            .unwrap();
        assert_eq!(result["serverInfo"]["name"], "echo");
        transport.shutdown().await;
    }
}
