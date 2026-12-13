//! The agent turn engine: stream the answer, run the requested tools, loop.
//!
//! One turn = up to `max_steps` provider calls. Each call either answers in
//! text (the turn ends) or asks for tools, which are executed locally and fed
//! back before the next call. Tool results stay in the provider history, which
//! is why the loop owns the message list.

use async_trait::async_trait;

use crate::error::{Error, Result};
use crate::models::{
    ChatEvent, ChatMessage, ProviderInput, TokenUsage, ToolCall, ToolResult, ToolSpec,
    TOOL_RESULTS_PREFIX,
};
use crate::providers::{CancelFlag, StreamOptions};
use crate::tools::{self, ProjectToolContext};

/// One provider call, abstracted so the loop can be tested without a network.
#[async_trait]
pub trait ChatBackend: Send + Sync {
    async fn stream(
        &self,
        provider: &ProviderInput,
        messages: &[ChatMessage],
        opts: &StreamOptions,
        cancel: &CancelFlag,
        on_event: &mut (dyn FnMut(ChatEvent) -> bool + Send),
    ) -> Result<TokenUsage>;
}

#[async_trait]
impl ChatBackend for crate::providers::Providers {
    async fn stream(
        &self,
        provider: &ProviderInput,
        messages: &[ChatMessage],
        opts: &StreamOptions,
        cancel: &CancelFlag,
        on_event: &mut (dyn FnMut(ChatEvent) -> bool + Send),
    ) -> Result<TokenUsage> {
        crate::providers::Providers::stream(self, provider, messages, opts, cancel, |event| {
            on_event(event)
        })
        .await
    }
}

/// Limits of one turn.
#[derive(Debug, Clone)]
pub struct TurnOptions {
    /// Provider calls allowed in one turn.
    pub max_steps: usize,
    pub max_tokens: Option<u32>,
    pub tools: Vec<ToolSpec>,
    pub cache: bool,
    pub think: bool,
}

impl Default for TurnOptions {
    fn default() -> Self {
        Self { max_steps: 12, max_tokens: None, tools: Vec::new(), cache: false, think: false }
    }
}

impl TurnOptions {
    /// Options exposing the native coding tools.
    pub fn with_project_tools() -> Self {
        Self { tools: tools::project_tool_specs(), ..Default::default() }
    }
}

/// Progress reported to the UI while the turn runs.
#[derive(Debug, Clone)]
pub enum TurnEvent {
    Delta(String),
    Thinking(String),
    ToolStarted { name: String, input: String },
    ToolFinished { name: String, output: String, is_error: bool },
    Done { text: String, usage: TokenUsage },
}

/// What the turn produced.
#[derive(Debug, Clone, Default)]
pub struct TurnOutcome {
    pub text: String,
    pub usage: TokenUsage,
    pub steps: usize,
}

/// Run one agent turn, appending every message to `messages`.
pub async fn run_turn(
    backend: &dyn ChatBackend,
    provider: &ProviderInput,
    messages: &mut Vec<ChatMessage>,
    tool_ctx: Option<&ProjectToolContext>,
    cancel: &CancelFlag,
    opts: &TurnOptions,
    on_event: &mut (dyn FnMut(TurnEvent) + Send),
) -> Result<TurnOutcome> {
    let mut usage = TokenUsage::default();
    let mut final_text = String::new();
    let mut steps = 0usize;

    for _ in 0..opts.max_steps.max(1) {
        if cancel.is_cancelled() {
            return Err(Error::Provider("Génération interrompue.".to_string()));
        }
        steps += 1;
        let mut text = String::new();
        let mut calls: Vec<ToolCall> = Vec::new();
        let stream_options = StreamOptions {
            max_tokens: opts.max_tokens,
            tools: opts.tools.clone(),
            cache: opts.cache,
            think: opts.think,
        };

        let step_usage = {
            let mut handler = |event: ChatEvent| -> bool {
                match event {
                    ChatEvent::Text(delta) => {
                        text.push_str(&delta);
                        on_event(TurnEvent::Delta(delta));
                        true
                    }
                    ChatEvent::Thinking(delta) => {
                        on_event(TurnEvent::Thinking(delta));
                        true
                    }
                    ChatEvent::Tool { id, name, input } => {
                        calls.push(ToolCall { id, name, input });
                        true
                    }
                }
            };
            backend
                .stream(provider, messages, &stream_options, cancel, &mut handler)
                .await?
        };
        usage = usage.merge(step_usage);

        if calls.is_empty() {
            // The model answered: this text ends the turn.
            final_text = text;
            if !final_text.is_empty() {
                messages.push(ChatMessage::assistant(final_text.clone()));
            }
            break;
        }

        let mut assistant = ChatMessage::assistant(text.clone());
        assistant.tool_calls = calls.clone();
        messages.push(assistant);

        let mut results: Vec<ToolResult> = Vec::new();
        for call in &calls {
            on_event(TurnEvent::ToolStarted { name: call.name.clone(), input: call.input.clone() });
            let outcome = match tool_ctx {
                Some(context) if tools::is_project_tool(&call.name) => {
                    let input = serde_json::from_str(&call.input).unwrap_or_else(|_| serde_json::json!({}));
                    tools::execute_project_tool(&call.name, &input, context).await
                }
                _ => tools::ToolOutcome {
                    output: format!("Outil inconnu : {}", call.name),
                    is_error: true,
                },
            };
            on_event(TurnEvent::ToolFinished {
                name: call.name.clone(),
                output: outcome.output.clone(),
                is_error: outcome.is_error,
            });
            results.push(ToolResult {
                id: call.id.clone(),
                name: call.name.clone(),
                output: outcome.output,
                is_error: outcome.is_error,
                images: Vec::new(),
            });
        }

        let mut tool_message = ChatMessage::user(format!(
            "{TOOL_RESULTS_PREFIX}\nContinue à partir de ces résultats."
        ));
        tool_message.tool_results = results;
        messages.push(tool_message);
        final_text = text;
    }

    on_event(TurnEvent::Done { text: final_text.clone(), usage });
    Ok(TurnOutcome { text: final_text, usage, steps })
}
