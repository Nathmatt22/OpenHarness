//! Anthropic Messages and OpenAI-compatible Chat Completions adapters.
//!
//! Both providers stream over SSE and support native tool calling. Request
//! bodies are built as JSON values so they can be asserted in tests.

use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;

use futures_util::StreamExt;
use serde_json::{json, Value};

use crate::error::{Error, Result};
use crate::models::{
    AttachmentKind, ChatEvent, ChatMessage, ProviderInput, ProviderType, Role, TokenUsage, ToolSpec,
};
use crate::sse::SseParser;

/// Hard cap on one provider call, in milliseconds.
pub const DEFAULT_TIMEOUT_MS: u64 = 300_000;
/// Answer budget when the caller asks for nothing specific.
pub const DEFAULT_MAX_TOKENS: u32 = 8192;
const MAX_TOOL_OUTPUT_CHARS: usize = 100_000;

/// Official endpoints. Users never configure these.
pub fn provider_endpoint(kind: ProviderType) -> Option<&'static str> {
    match kind {
        ProviderType::Claude => Some("https://api.anthropic.com/v1/messages"),
        ProviderType::Openai => Some("https://api.openai.com/v1/chat/completions"),
        ProviderType::Custom => None,
    }
}

/// Options of one streamed answer.
#[derive(Debug, Clone, Default)]
pub struct StreamOptions {
    pub max_tokens: Option<u32>,
    /// Tools exposed to the model.
    pub tools: Vec<ToolSpec>,
    /// Anthropic prompt caching on the system prompt.
    pub cache: bool,
    /// Ask the model to reason first (extended thinking / reasoning effort).
    pub think: bool,
}

/// Cooperative cancellation shared with the UI.
#[derive(Debug, Clone, Default)]
pub struct CancelFlag(Arc<AtomicBool>);

impl CancelFlag {
    pub fn new() -> Self {
        Self::default()
    }

    /// Ask the running call to stop.
    pub fn cancel(&self) {
        self.0.store(true, Ordering::SeqCst);
    }

    pub fn is_cancelled(&self) -> bool {
        self.0.load(Ordering::SeqCst)
    }

    /// Clear the flag before a new turn.
    pub fn reset(&self) {
        self.0.store(false, Ordering::SeqCst);
    }
}

/// HTTP client around the provider calls.
#[derive(Debug, Clone)]
pub struct Providers {
    client: reqwest::Client,
}

impl Providers {
    /// Build a client with the default hard timeout.
    pub fn new() -> Result<Self> {
        Self::with_timeout(DEFAULT_TIMEOUT_MS)
    }

    pub fn with_timeout(timeout_ms: u64) -> Result<Self> {
        let client = reqwest::Client::builder()
            .timeout(Duration::from_millis(timeout_ms))
            .build()?;
        Ok(Self { client })
    }

    /// Send one non-streamed request to check a connection.
    pub async fn test(&self, provider: &ProviderInput) -> Result<()> {
        let endpoint = endpoint_for(provider)?;
        let probe = [ChatMessage::user("Reply with the single word OK")];
        let body = if provider.kind == ProviderType::Claude {
            anthropic_body(&provider.model, &probe, false, &StreamOptions::default())
        } else {
            openai_body(&provider.model, &probe, false, &StreamOptions::default(), false)
        };
        let response = self.send(provider, &endpoint, &body, false).await?;
        let status = response.status();
        if !status.is_success() {
            let detail = response.text().await.unwrap_or_else(|_| "réponse illisible".to_string());
            return Err(Error::Provider(format!("{} — {detail}", status.as_u16())));
        }
        Ok(())
    }

    /// Stream one answer, calling `on_event` for text, reasoning and tool calls.
    /// Return `false` from `on_event` to stop early.
    pub async fn stream(
        &self,
        provider: &ProviderInput,
        messages: &[ChatMessage],
        opts: &StreamOptions,
        cancel: &CancelFlag,
        mut on_event: impl FnMut(ChatEvent) -> bool,
    ) -> Result<TokenUsage> {
        if cancel.is_cancelled() {
            return Err(Error::Provider("Génération interrompue.".to_string()));
        }
        let endpoint = endpoint_for(provider)?;
        let is_claude = provider.kind == ProviderType::Claude;
        let body = if is_claude {
            anthropic_body(&provider.model, messages, true, opts)
        } else {
            openai_body(&provider.model, messages, true, opts, provider.kind == ProviderType::Openai)
        };
        let response = self.send(provider, &endpoint, &body, true).await?;
        let status = response.status();
        if !status.is_success() {
            let detail = response.text().await.unwrap_or_else(|_| "réponse illisible".to_string());
            return Err(Error::Provider(format!("{} — {detail}", status.as_u16())));
        }

        let mut stream = response.bytes_stream();
        let mut parser = SseParser::default();
        let mut anthropic_tools: BTreeMap<u64, (String, String, String)> = BTreeMap::new();
        let mut openai_tools: BTreeMap<u64, (String, String, String)> = BTreeMap::new();
        let mut input_tokens = 0u32;
        let mut output_tokens = 0u32;
        let mut reported = false;
        let mut output_chars = 0usize;
        let mut stopped = false;

        'stream: while let Some(chunk) = stream.next().await {
            if cancel.is_cancelled() {
                return Err(Error::Provider("Génération interrompue.".to_string()));
            }
            let bytes = chunk?;
            let text = String::from_utf8_lossy(&bytes);
            for frame in parser.push(&text) {
                if frame.data == "[DONE]" {
                    break 'stream;
                }
                let parsed: Value = match serde_json::from_str(&frame.data) {
                    Ok(value) => value,
                    // Keep-alive or non-JSON frame: ignore it.
                    Err(_) => continue,
                };
                if let Some(message) = parsed.pointer("/error/message").and_then(Value::as_str) {
                    return Err(Error::Provider(message.to_string()));
                }
                if is_claude {
                    handle_anthropic_frame(
                        &parsed,
                        &mut anthropic_tools,
                        &mut on_event,
                        &mut input_tokens,
                        &mut output_tokens,
                        &mut reported,
                        &mut output_chars,
                        &mut stopped,
                    );
                } else {
                    handle_openai_frame(
                        &parsed,
                        &mut openai_tools,
                        &mut on_event,
                        &mut input_tokens,
                        &mut output_tokens,
                        &mut reported,
                        &mut output_chars,
                        &mut stopped,
                    );
                }
                if stopped {
                    break 'stream;
                }
            }
        }

        if let Some(frame) = parser.finish() {
            if frame.data != "[DONE]" {
                if let Ok(parsed) = serde_json::from_str::<Value>(&frame.data) {
                    if is_claude {
                        handle_anthropic_frame(
                            &parsed,
                            &mut anthropic_tools,
                            &mut on_event,
                            &mut input_tokens,
                            &mut output_tokens,
                            &mut reported,
                            &mut output_chars,
                            &mut stopped,
                        );
                    } else {
                        handle_openai_frame(
                            &parsed,
                            &mut openai_tools,
                            &mut on_event,
                            &mut input_tokens,
                            &mut output_tokens,
                            &mut reported,
                            &mut output_chars,
                            &mut stopped,
                        );
                    }
                }
            }
        }

        // Tool calls are emitted once the stream ends: their JSON arrives in pieces.
        if !stopped {
            let map = if is_claude { &mut anthropic_tools } else { &mut openai_tools };
            let _ = emit_tools(map, &mut on_event);
        }

        Ok(usage(messages, input_tokens, output_tokens, output_chars, reported))
    }

    async fn send(
        &self,
        provider: &ProviderInput,
        endpoint: &str,
        body: &Value,
        stream: bool,
    ) -> Result<reqwest::Response> {
        let mut request = self.client.post(endpoint).json(body);
        if provider.kind == ProviderType::Claude {
            request = request
                .header("anthropic-version", "2023-06-01")
                .header("x-api-key", provider.api_key.clone().unwrap_or_default());
            if stream {
                request = request.header("accept", "text/event-stream");
            }
        } else if let Some(key) = &provider.api_key {
            if !key.is_empty() {
                request = request.header("authorization", format!("Bearer {key}"));
            }
        }
        Ok(request.send().await?)
    }
}

/// Resolve the endpoint of a provider; custom ones need a base URL.
pub fn endpoint_for(provider: &ProviderInput) -> Result<String> {
    if let Some(endpoint) = provider_endpoint(provider.kind) {
        return Ok(endpoint.to_string());
    }
    let base = provider
        .base_url
        .as_deref()
        .map(|value| value.trim_end_matches('/').to_string())
        .filter(|value| !value.is_empty())
        .ok_or_else(|| Error::invalid("Base URL manquante pour l’API personnalisée."))?;
    Ok(format!("{base}/chat/completions"))
}

fn is_reasoning_model(model: &str) -> bool {
    let lower = model.to_lowercase();
    if lower.starts_with("gpt-5") {
        return true;
    }
    let mut chars = lower.chars();
    if chars.next() == Some('o') {
        return chars.next().map(|c| c.is_ascii_digit()).unwrap_or(false);
    }
    false
}

fn truncate_chars(text: &str, max: usize) -> String {
    if text.chars().count() <= max {
        return text.to_string();
    }
    text.chars().take(max).collect()
}

fn parse_json_input(raw: &str) -> Value {
    let text = raw.trim();
    if text.is_empty() {
        return json!({});
    }
    serde_json::from_str(text).unwrap_or_else(|_| json!({ "_raw": text }))
}

fn claude_content(message: &ChatMessage) -> Value {
    if message.attachments.is_empty() {
        return Value::String(message.content.clone());
    }
    let mut parts = vec![json!({ "type": "text", "text": message.content })];
    for file in &message.attachments {
        match file.kind {
            AttachmentKind::Image => {
                if let Some(data) = &file.data {
                    parts.push(json!({
                        "type": "image",
                        "source": { "type": "base64", "media_type": file.mime, "data": data }
                    }));
                }
            }
            AttachmentKind::Pdf => {
                if let Some(data) = &file.data {
                    parts.push(json!({
                        "type": "document",
                        "source": { "type": "base64", "media_type": "application/pdf", "data": data }
                    }));
                }
            }
            AttachmentKind::Text => {
                if let Some(text) = &file.text {
                    parts.push(json!({
                        "type": "text",
                        "text": format!("Fichier joint « {} » :\n{}", file.name, text)
                    }));
                }
            }
        }
    }
    Value::Array(parts)
}

fn openai_content(message: &ChatMessage) -> Value {
    if message.attachments.is_empty() {
        return Value::String(message.content.clone());
    }
    let mut parts = vec![json!({ "type": "text", "text": message.content })];
    for file in &message.attachments {
        match file.kind {
            AttachmentKind::Image => {
                if let Some(data) = &file.data {
                    parts.push(json!({
                        "type": "image_url",
                        "image_url": { "url": format!("data:{};base64,{}", file.mime, data) }
                    }));
                }
            }
            AttachmentKind::Text => {
                if let Some(text) = &file.text {
                    parts.push(json!({
                        "type": "text",
                        "text": format!("Fichier joint « {} » :\n{}", file.name, text)
                    }));
                }
            }
            AttachmentKind::Pdf => parts.push(json!({
                "type": "text",
                "text": format!(
                    "(PDF joint « {} » : ce fournisseur ne lit pas les PDF. Demande à l’utilisateur de coller le texte si nécessaire.)",
                    file.name
                )
            })),
        }
    }
    Value::Array(parts)
}

fn anthropic_messages(messages: &[ChatMessage]) -> Vec<Value> {
    messages
        .iter()
        .filter(|message| message.role != Role::System)
        .map(|message| {
            if message.role == Role::Assistant {
                let mut blocks: Vec<Value> = Vec::new();
                if !message.content.is_empty() {
                    blocks.push(json!({ "type": "text", "text": message.content }));
                }
                for call in &message.tool_calls {
                    blocks.push(json!({
                        "type": "tool_use",
                        "id": call.id,
                        "name": call.name,
                        "input": parse_json_input(&call.input)
                    }));
                }
                if blocks.is_empty() {
                    json!({ "role": "assistant", "content": message.content })
                } else {
                    json!({ "role": "assistant", "content": blocks })
                }
            } else if !message.tool_results.is_empty() {
                let mut blocks: Vec<Value> = Vec::new();
                for result in &message.tool_results {
                    let output = truncate_chars(&result.output, MAX_TOOL_OUTPUT_CHARS);
                    let content = if result.images.is_empty() {
                        Value::String(output)
                    } else {
                        let mut images = vec![json!({ "type": "text", "text": output })];
                        for image in result.images.iter().take(2) {
                            images.push(json!({
                                "type": "image",
                                "source": { "type": "base64", "media_type": image.mime, "data": image.data }
                            }));
                        }
                        Value::Array(images)
                    };
                    let mut block = json!({
                        "type": "tool_result",
                        "tool_use_id": result.id,
                        "content": content
                    });
                    if result.is_error {
                        block["is_error"] = json!(true);
                    }
                    blocks.push(block);
                }
                if !message.content.is_empty() {
                    blocks.push(json!({ "type": "text", "text": message.content }));
                }
                json!({ "role": "user", "content": blocks })
            } else {
                json!({ "role": "user", "content": claude_content(message) })
            }
        })
        .collect()
}

/// Build the Anthropic Messages request body.
pub fn anthropic_body(
    model: &str,
    messages: &[ChatMessage],
    stream: bool,
    opts: &StreamOptions,
) -> Value {
    let system = messages
        .iter()
        .find(|message| message.role == Role::System)
        .map(|message| message.content.clone());
    let requested = opts.max_tokens.unwrap_or(DEFAULT_MAX_TOKENS);
    // Extended thinking needs a token budget strictly below max_tokens.
    let max_tokens = if opts.think { requested.max(4096) } else { requested };
    let budget = (max_tokens.saturating_sub(1024)).clamp(1024, 4096);

    let mut body = json!({
        "model": model,
        "max_tokens": max_tokens,
        "messages": anthropic_messages(messages),
        "stream": stream
    });
    if opts.think {
        body["thinking"] = json!({ "type": "enabled", "budget_tokens": budget });
    }
    if let Some(system) = system {
        let mut block = json!({ "type": "text", "text": system });
        if opts.cache {
            block["cache_control"] = json!({ "type": "ephemeral" });
        }
        body["system"] = json!([block]);
    }
    if !opts.tools.is_empty() {
        body["tools"] = json!(opts
            .tools
            .iter()
            .map(|tool| json!({
                "name": tool.name,
                "description": tool.description,
                "input_schema": tool.input_schema
            }))
            .collect::<Vec<Value>>());
    }
    body
}

fn openai_messages(messages: &[ChatMessage]) -> Vec<Value> {
    let mut out: Vec<Value> = Vec::new();
    for message in messages {
        match message.role {
            Role::System => out.push(json!({ "role": "system", "content": message.content })),
            Role::Assistant => {
                let mut entry = json!({
                    "role": "assistant",
                    "content": if message.content.is_empty() { Value::Null } else { json!(message.content) }
                });
                if !message.tool_calls.is_empty() {
                    entry["tool_calls"] = json!(message
                        .tool_calls
                        .iter()
                        .map(|call| json!({
                            "id": call.id,
                            "type": "function",
                            "function": {
                                "name": call.name,
                                "arguments": if call.input.is_empty() { "{}".to_string() } else { call.input.clone() }
                            }
                        }))
                        .collect::<Vec<Value>>());
                }
                out.push(entry);
            }
            Role::User => {
                if !message.tool_results.is_empty() {
                    let mut images: Vec<Value> = Vec::new();
                    for result in &message.tool_results {
                        out.push(json!({
                            "role": "tool",
                            "tool_call_id": result.id,
                            "content": truncate_chars(&result.output, MAX_TOOL_OUTPUT_CHARS)
                        }));
                        for image in result.images.iter().take(2) {
                            images.push(json!({
                                "type": "image_url",
                                "image_url": { "url": format!("data:{};base64,{}", image.mime, image.data) }
                            }));
                        }
                    }
                    // OpenAI tool messages are text-only: screenshots ride in a user turn.
                    if !images.is_empty() {
                        let mut parts = vec![json!({ "type": "text", "text": "Captures d’écran des outils :" })];
                        parts.extend(images);
                        out.push(json!({ "role": "user", "content": parts }));
                    }
                    if !message.content.is_empty() {
                        out.push(json!({ "role": "user", "content": message.content }));
                    }
                } else {
                    out.push(json!({ "role": "user", "content": openai_content(message) }));
                }
            }
        }
    }
    out
}

/// Build an OpenAI-compatible Chat Completions request body.
pub fn openai_body(
    model: &str,
    messages: &[ChatMessage],
    stream: bool,
    opts: &StreamOptions,
    include_usage: bool,
) -> Value {
    let mut body = json!({
        "model": model,
        "messages": openai_messages(messages),
        "stream": stream
    });
    if let Some(max_tokens) = opts.max_tokens {
        body["max_tokens"] = json!(max_tokens);
    }
    // Other models reject the parameter, so it is only sent for o-series / gpt-5.
    if opts.think && is_reasoning_model(model) {
        body["reasoning_effort"] = json!("medium");
    }
    if !opts.tools.is_empty() {
        body["tools"] = json!(opts
            .tools
            .iter()
            .map(|tool| json!({
                "type": "function",
                "function": {
                    "name": tool.name,
                    "description": tool.description,
                    "parameters": tool.input_schema
                }
            }))
            .collect::<Vec<Value>>());
        body["tool_choice"] = json!("auto");
    }
    // OpenAI only reports usage on the final chunk when asked to.
    if stream && include_usage {
        body["stream_options"] = json!({ "include_usage": true });
    }
    body
}

fn u32_field(value: &Value, key: &str) -> Option<u32> {
    value.get(key).and_then(Value::as_u64).map(|value| value as u32)
}

fn take_usage(usage: &Value, input: &mut u32, output: &mut u32, reported: &mut bool) {
    let prompt = u32_field(usage, "input_tokens")
        .or_else(|| u32_field(usage, "prompt_tokens"))
        .map(|value| {
            value
                .saturating_add(u32_field(usage, "cache_creation_input_tokens").unwrap_or(0))
                .saturating_add(u32_field(usage, "cache_read_input_tokens").unwrap_or(0))
        });
    if let Some(prompt) = prompt {
        if prompt > 0 {
            *input = prompt;
        }
    }
    if let Some(completion) = u32_field(usage, "output_tokens").or_else(|| u32_field(usage, "completion_tokens")) {
        *output = completion;
    }
    *reported = true;
}

fn emit_tools(
    map: &mut BTreeMap<u64, (String, String, String)>,
    on_event: &mut impl FnMut(ChatEvent) -> bool,
) -> bool {
    let entries: Vec<(u64, (String, String, String))> = std::mem::take(map).into_iter().collect();
    for (index, (id, name, json_input)) in entries {
        if name.is_empty() {
            continue;
        }
        let id = if id.is_empty() { format!("tool_{name}_{index}") } else { id };
        let input = if json_input.is_empty() { "{}".to_string() } else { json_input };
        if !on_event(ChatEvent::Tool { id, name, input }) {
            return false;
        }
    }
    true
}

#[allow(clippy::too_many_arguments)]
fn handle_anthropic_frame(
    parsed: &Value,
    tools: &mut BTreeMap<u64, (String, String, String)>,
    on_event: &mut impl FnMut(ChatEvent) -> bool,
    input: &mut u32,
    output: &mut u32,
    reported: &mut bool,
    output_chars: &mut usize,
    stopped: &mut bool,
) {
    match parsed.get("type").and_then(Value::as_str).unwrap_or_default() {
        "message_start" => {
            if let Some(usage) = parsed.pointer("/message/usage") {
                take_usage(usage, input, output, reported);
            }
        }
        "message_delta" => {
            if let Some(usage) = parsed.get("usage") {
                take_usage(usage, input, output, reported);
            }
        }
        "content_block_start" => {
            if parsed.pointer("/content_block/type").and_then(Value::as_str) == Some("tool_use") {
                let index = parsed.get("index").and_then(Value::as_u64).unwrap_or(0);
                let id = parsed.pointer("/content_block/id").and_then(Value::as_str).unwrap_or_default();
                let name = parsed.pointer("/content_block/name").and_then(Value::as_str).unwrap_or_default();
                tools.insert(index, (id.to_string(), name.to_string(), String::new()));
            }
        }
        "content_block_delta" => {
            let index = parsed.get("index").and_then(Value::as_u64).unwrap_or(0);
            let delta_type = parsed.pointer("/delta/type").and_then(Value::as_str).unwrap_or_default();
            if delta_type == "input_json_delta" {
                if let Some(partial) = parsed.pointer("/delta/partial_json").and_then(Value::as_str) {
                    if let Some(entry) = tools.get_mut(&index) {
                        entry.2.push_str(partial);
                    }
                }
            }
            if delta_type == "thinking_delta" {
                if let Some(text) = parsed.pointer("/delta/thinking").and_then(Value::as_str) {
                    if !text.is_empty() && !on_event(ChatEvent::Thinking(text.to_string())) {
                        *stopped = true;
                    }
                }
            }
            if let Some(text) = parsed.pointer("/delta/text").and_then(Value::as_str) {
                if !text.is_empty() {
                    *output_chars += text.chars().count();
                    if !on_event(ChatEvent::Text(text.to_string())) {
                        *stopped = true;
                    }
                }
            }
        }
        _ => {}
    }
}

#[allow(clippy::too_many_arguments)]
fn handle_openai_frame(
    parsed: &Value,
    tools: &mut BTreeMap<u64, (String, String, String)>,
    on_event: &mut impl FnMut(ChatEvent) -> bool,
    input: &mut u32,
    output: &mut u32,
    reported: &mut bool,
    output_chars: &mut usize,
    stopped: &mut bool,
) {
    if let Some(usage) = parsed.get("usage").filter(|value| !value.is_null()) {
        take_usage(usage, input, output, reported);
    }
    if let Some(calls) = parsed.pointer("/choices/0/delta/tool_calls").and_then(Value::as_array) {
        for call in calls {
            let index = call.get("index").and_then(Value::as_u64).unwrap_or(0);
            let entry = tools.entry(index).or_default();
            if let Some(id) = call.get("id").and_then(Value::as_str) {
                if !id.is_empty() {
                    entry.0 = id.to_string();
                }
            }
            if let Some(name) = call.pointer("/function/name").and_then(Value::as_str) {
                entry.1.push_str(name);
            }
            if let Some(arguments) = call.pointer("/function/arguments").and_then(Value::as_str) {
                entry.2.push_str(arguments);
            }
        }
    }
    // OpenAI-compatible providers (DeepSeek, Qwen…) stream reasoning separately.
    let reasoning = parsed
        .pointer("/choices/0/delta/reasoning_content")
        .or_else(|| parsed.pointer("/choices/0/delta/reasoning"))
        .and_then(Value::as_str);
    if let Some(text) = reasoning {
        if !text.is_empty() && !on_event(ChatEvent::Thinking(text.to_string())) {
            *stopped = true;
        }
    }
    if let Some(text) = parsed.pointer("/choices/0/delta/content").and_then(Value::as_str) {
        if !text.is_empty() {
            *output_chars += text.chars().count();
            if !on_event(ChatEvent::Text(text.to_string())) {
                *stopped = true;
            }
        }
    }
}

/// Rough token count for endpoints that report nothing (~4 chars per token).
fn estimate_tokens(chars: usize) -> u32 {
    if chars == 0 {
        0
    } else {
        ((chars as f64 / 4.0).round() as u32).max(1)
    }
}

fn usage(
    messages: &[ChatMessage],
    input: u32,
    output: u32,
    output_chars: usize,
    reported: bool,
) -> TokenUsage {
    let prompt_chars: usize = messages.iter().map(|message| message.plain_text().chars().count()).sum();
    let final_input = if input > 0 { input } else { estimate_tokens(prompt_chars) };
    let final_output = if output > 0 { output } else { estimate_tokens(output_chars) };
    TokenUsage {
        input: final_input,
        output: final_output,
        total: final_input.saturating_add(final_output),
        estimated: !reported || input == 0 || output == 0,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::{ToolCall, ToolResult};

    #[test]
    fn claude_endpoint_is_official() {
        let provider = ProviderInput {
            kind: ProviderType::Claude,
            base_url: Some("https://ignored.example".into()),
            api_key: None,
            model: "claude-sonnet-4-5".into(),
        };
        assert_eq!(endpoint_for(&provider).unwrap(), "https://api.anthropic.com/v1/messages");
    }

    #[test]
    fn custom_endpoint_needs_a_base_url() {
        let mut provider = ProviderInput {
            kind: ProviderType::Custom,
            base_url: None,
            api_key: None,
            model: "llama3".into(),
        };
        assert!(endpoint_for(&provider).is_err());
        provider.base_url = Some("http://localhost:11434/v1/".into());
        assert_eq!(endpoint_for(&provider).unwrap(), "http://localhost:11434/v1/chat/completions");
    }

    #[test]
    fn anthropic_body_carries_system_tools_and_cache() {
        let tools = vec![ToolSpec {
            name: "read_file".into(),
            description: "Read a file".into(),
            input_schema: json!({ "type": "object" }),
        }];
        let opts = StreamOptions { max_tokens: Some(2000), tools, cache: true, think: false };
        let messages = vec![ChatMessage::system("rules"), ChatMessage::user("hello")];
        let body = anthropic_body("claude-sonnet-4-5", &messages, true, &opts);
        assert_eq!(body["max_tokens"], 2000);
        assert_eq!(body["stream"], true);
        assert_eq!(body["system"][0]["cache_control"]["type"], "ephemeral");
        assert_eq!(body["tools"][0]["input_schema"]["type"], "object");
        assert_eq!(body["messages"][0]["role"], "user");
        assert_eq!(body["messages"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn anthropic_thinking_budget_stays_below_max_tokens() {
        let opts = StreamOptions { think: true, ..Default::default() };
        let body = anthropic_body("claude-sonnet-4-5", &[ChatMessage::user("hi")], true, &opts);
        let max_tokens = body["max_tokens"].as_u64().unwrap();
        let budget = body["thinking"]["budget_tokens"].as_u64().unwrap();
        assert!(budget < max_tokens);
        assert!(budget >= 1024);
    }

    #[test]
    fn anthropic_round_trips_tool_calls_and_results() {
        let mut assistant = ChatMessage::assistant("checking");
        assistant.tool_calls = vec![ToolCall { id: "call_1".into(), name: "read_file".into(), input: "{\"path\":\"a.txt\"}".into() }];
        let mut tool_message = ChatMessage::user("");
        tool_message.tool_results = vec![ToolResult {
            id: "call_1".into(),
            name: "read_file".into(),
            output: "content".into(),
            is_error: false,
            images: vec![],
        }];
        let body = anthropic_body("m", &[assistant, tool_message], true, &StreamOptions::default());
        assert_eq!(body["messages"][0]["content"][1]["type"], "tool_use");
        assert_eq!(body["messages"][0]["content"][1]["input"]["path"], "a.txt");
        assert_eq!(body["messages"][1]["content"][0]["type"], "tool_result");
        assert_eq!(body["messages"][1]["content"][0]["tool_use_id"], "call_1");
    }

    #[test]
    fn openai_body_uses_function_tools_and_stream_usage() {
        let tools = vec![ToolSpec { name: "grep".into(), description: "search".into(), input_schema: json!({ "type": "object" }) }];
        let opts = StreamOptions { tools, ..Default::default() };
        let body = openai_body("gpt-4.1", &[ChatMessage::user("hi")], true, &opts, true);
        assert_eq!(body["tools"][0]["type"], "function");
        assert_eq!(body["tools"][0]["function"]["name"], "grep");
        assert_eq!(body["stream_options"]["include_usage"], true);
        assert_eq!(body["tool_choice"], "auto");
    }

    #[test]
    fn reasoning_effort_only_for_reasoning_models() {
        let opts = StreamOptions { think: true, ..Default::default() };
        let reasoning = openai_body("o3-mini", &[ChatMessage::user("hi")], true, &opts, false);
        assert_eq!(reasoning["reasoning_effort"], "medium");
        let plain = openai_body("gpt-4.1", &[ChatMessage::user("hi")], true, &opts, false);
        assert!(plain.get("reasoning_effort").is_none());
        assert!(is_reasoning_model("gpt-5.1"));
        assert!(!is_reasoning_model("gpt-4o"));
    }

    #[test]
    fn openai_tool_results_become_tool_messages() {
        let mut message = ChatMessage::user("");
        message.tool_results = vec![ToolResult {
            id: "call_9".into(),
            name: "run_command".into(),
            output: "ok".into(),
            is_error: false,
            images: vec![],
        }];
        let body = openai_body("gpt-4.1", &[message], false, &StreamOptions::default(), false);
        assert_eq!(body["messages"][0]["role"], "tool");
        assert_eq!(body["messages"][0]["tool_call_id"], "call_9");
    }

    #[test]
    fn usage_falls_back_to_an_estimate() {
        let result = usage(&[ChatMessage::user("12345678")], 0, 0, 8, false);
        assert_eq!(result.input, 2);
        assert_eq!(result.output, 2);
        assert!(result.estimated);

        let reported = usage(&[ChatMessage::user("12345678")], 30, 12, 8, true);
        assert_eq!(reported.total, 42);
        assert!(!reported.estimated);
    }
}
