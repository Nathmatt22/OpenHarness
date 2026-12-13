//! Data exchanged with providers, stored in SQLite and sent to the UI.

use serde::{Deserialize, Serialize};

/// Internal marker that starts a stored tool-result message.
pub const TOOL_RESULTS_PREFIX: &str = "Résultats des actions demandées";

/// RFC 3339 timestamp, millisecond precision, UTC.
pub fn now_iso() -> String {
    chrono::Utc::now().to_rfc3339_opts(chrono::SecondsFormat::Millis, true)
}

/// Random v4 identifier.
pub fn new_id() -> String {
    uuid::Uuid::new_v4().to_string()
}

/// Provider family. `Custom` is any OpenAI-compatible endpoint.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ProviderType {
    Claude,
    Openai,
    Custom,
}

impl ProviderType {
    /// Stable string used in SQLite and in the IPC payloads.
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Claude => "claude",
            Self::Openai => "openai",
            Self::Custom => "custom",
        }
    }

    /// Parse the stored string; unknown values fall back to `Custom`.
    pub fn parse(value: &str) -> Self {
        match value {
            "claude" => Self::Claude,
            "openai" => Self::Openai,
            _ => Self::Custom,
        }
    }
}

/// Chat role of one message.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Role {
    System,
    User,
    Assistant,
}

impl Role {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::System => "system",
            Self::User => "user",
            Self::Assistant => "assistant",
        }
    }

    pub fn parse(value: &str) -> Self {
        match value {
            "system" => Self::System,
            "assistant" => Self::Assistant,
            _ => Self::User,
        }
    }
}

/// Kind of inline attachment.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum AttachmentKind {
    Image,
    Pdf,
    Text,
}

/// One file attached to a user message.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Attachment {
    pub name: String,
    pub mime: String,
    #[serde(default)]
    pub size: u64,
    pub kind: AttachmentKind,
    /// Base64 payload for images and PDFs.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub data: Option<String>,
    /// Decoded text for text files.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub text: Option<String>,
}

impl Default for AttachmentKind {
    fn default() -> Self {
        Self::Text
    }
}

/// One native tool call requested by the model.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ToolCall {
    pub id: String,
    pub name: String,
    /// Raw JSON arguments, kept as text exactly as the model sent them.
    pub input: String,
}

/// One image returned by a tool (screenshots, vision).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ToolImage {
    pub mime: String,
    pub data: String,
}

/// One tool result fed back to the model.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct ToolResult {
    pub id: String,
    pub name: String,
    pub output: String,
    #[serde(default)]
    pub is_error: bool,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub images: Vec<ToolImage>,
}

/// One tool exposed to the model.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ToolSpec {
    pub name: String,
    pub description: String,
    pub input_schema: serde_json::Value,
}

/// One message of a conversation, in provider or storage form.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChatMessage {
    pub role: Role,
    #[serde(default)]
    pub content: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub attachments: Vec<Attachment>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub tool_calls: Vec<ToolCall>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub tool_results: Vec<ToolResult>,
}

impl ChatMessage {
    pub fn system(content: impl Into<String>) -> Self {
        Self { role: Role::System, content: content.into(), ..Default::default() }
    }

    pub fn user(content: impl Into<String>) -> Self {
        Self { role: Role::User, content: content.into(), ..Default::default() }
    }

    pub fn assistant(content: impl Into<String>) -> Self {
        Self { role: Role::Assistant, content: content.into(), ..Default::default() }
    }

    /// Text of the message plus any attached text, used for token estimates.
    pub fn plain_text(&self) -> String {
        let mut out = self.content.clone();
        for file in &self.attachments {
            if let Some(text) = &file.text {
                out.push_str(text);
            }
        }
        out
    }
}

impl Default for ChatMessage {
    fn default() -> Self {
        Self {
            role: Role::User,
            content: String::new(),
            attachments: Vec::new(),
            tool_calls: Vec::new(),
            tool_results: Vec::new(),
        }
    }
}

/// Tokens consumed by one streamed answer (reported or estimated).
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct TokenUsage {
    pub input: u32,
    pub output: u32,
    pub total: u32,
    pub estimated: bool,
}

impl TokenUsage {
    /// Add two usages; the result is estimated when either side was.
    pub fn merge(self, other: TokenUsage) -> TokenUsage {
        let input = self.input.saturating_add(other.input);
        let output = self.output.saturating_add(other.output);
        TokenUsage {
            input,
            output,
            total: input.saturating_add(output),
            estimated: self.estimated || other.estimated,
        }
    }
}

/// One streamed provider event.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ChatEvent {
    /// Visible answer text.
    Text(String),
    /// Reasoning text (extended thinking, reasoning models).
    Thinking(String),
    /// A complete tool call.
    Tool { id: String, name: String, input: String },
}

/// A configured provider connection, as stored in SQLite.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProviderConnection {
    pub id: String,
    pub name: String,
    #[serde(rename = "type")]
    pub kind: ProviderType,
    #[serde(default)]
    pub base_url: Option<String>,
    pub model: String,
    /// Secret stored outside the renderer; never returned to the UI.
    #[serde(default, skip_serializing)]
    pub secret: Option<String>,
    pub created_at: String,
}

/// Provider call parameters.
#[derive(Debug, Clone)]
pub struct ProviderInput {
    pub kind: ProviderType,
    pub base_url: Option<String>,
    pub api_key: Option<String>,
    pub model: String,
}

impl From<&ProviderConnection> for ProviderInput {
    fn from(connection: &ProviderConnection) -> Self {
        Self {
            kind: connection.kind,
            base_url: connection.base_url.clone(),
            api_key: connection.secret.clone(),
            model: connection.model.clone(),
        }
    }
}

/// One conversation row. Serialized for the UI, hence camelCase keys.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Conversation {
    pub id: String,
    pub title: String,
    pub agent_id: Option<String>,
    pub connection_id: Option<String>,
    pub project_path: Option<String>,
    pub folder_id: Option<String>,
    pub team_id: Option<String>,
    pub incognito: bool,
    pub created_at: String,
}

/// One stored message row. Serialized for the UI, hence camelCase keys;
/// the nested tool/attachment shapes keep their storage names.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Message {
    pub id: String,
    pub conversation_id: String,
    pub role: Role,
    pub content: String,
    pub agent_id: Option<String>,
    #[serde(default)]
    pub tool_calls: Vec<ToolCall>,
    #[serde(default)]
    pub tool_results: Vec<ToolResult>,
    #[serde(default)]
    pub attachments: Vec<Attachment>,
    pub input_tokens: Option<u32>,
    pub output_tokens: Option<u32>,
    pub duration_ms: Option<u64>,
    pub tokens_estimated: bool,
    pub hidden: bool,
    pub created_at: String,
}

impl Message {
    /// Build a user or assistant message for one conversation.
    pub fn new(conversation_id: impl Into<String>, role: Role, content: impl Into<String>) -> Self {
        Self {
            id: new_id(),
            conversation_id: conversation_id.into(),
            role,
            content: content.into(),
            agent_id: None,
            tool_calls: Vec::new(),
            tool_results: Vec::new(),
            attachments: Vec::new(),
            input_tokens: None,
            output_tokens: None,
            duration_ms: None,
            tokens_estimated: false,
            hidden: false,
            created_at: now_iso(),
        }
    }

    /// Convert the stored row into a provider message.
    pub fn to_chat(&self) -> ChatMessage {
        ChatMessage {
            role: self.role,
            content: self.content.clone(),
            attachments: self.attachments.clone(),
            tool_calls: self.tool_calls.clone(),
            tool_results: self.tool_results.clone(),
        }
    }
}

/// An agent identity and its instructions.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Agent {
    pub id: String,
    pub name: String,
    pub description: String,
    pub instructions: String,
    pub icon: String,
    pub tools: Vec<String>,
    #[serde(default)]
    pub custom: bool,
}
