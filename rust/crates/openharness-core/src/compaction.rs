//! Deterministic history compaction, ported from `electron/compaction.ts`.
//!
//! Drops the oldest whole turns until the remaining history fits a token
//! budget. It never splits an assistant tool-call message from its tool
//! results, and always keeps the last `keep_last` messages so the current task
//! stays intact.
//!
//! The Electron release performs no model summarisation: this is a pure,
//! deterministic trim. No summariser hook is invented here; `compact` is the
//! single entry point, so a future summarisation step can wrap it without
//! changing callers.

use crate::models::{ChatMessage, Role};

/// Tokens of one message, estimated from its characters (~4 per token).
pub fn message_tokens(message: &ChatMessage) -> u32 {
    let mut chars = message.content.chars().count();
    for call in &message.tool_calls {
        chars += call.input.chars().count() + call.name.chars().count() + 16;
    }
    for result in &message.tool_results {
        chars += result.output.chars().count() + 16;
    }
    for attachment in &message.attachments {
        chars += attachment.text.as_deref().map(|text| text.chars().count()).unwrap_or(0);
        chars += attachment.data.as_deref().map(|data| data.chars().count()).unwrap_or(0);
    }
    // ceil(chars / 4) + 8, spelling out the rounding to avoid integer surprises.
    ((chars + 3) / 4) as u32 + 8
}

/// Tokens of a whole history.
pub fn history_tokens(messages: &[ChatMessage]) -> u32 {
    messages.iter().map(message_tokens).sum()
}

/// True when the history cannot fit the budget as it is.
pub fn needs_compaction(messages: &[ChatMessage], budget_tokens: u32) -> bool {
    budget_tokens > 0 && history_tokens(messages) > budget_tokens
}

/// Result of one compaction pass.
#[derive(Debug, Clone)]
pub struct CompactionOutcome {
    pub messages: Vec<ChatMessage>,
    /// Number of leading messages dropped.
    pub omitted: usize,
}

/// A safe cut point starts a user turn and is not a tool result.
fn is_turn_start(messages: &[ChatMessage], index: usize) -> bool {
    let Some(message) = messages.get(index) else { return false };
    if message.role != Role::User || !message.tool_results.is_empty() {
        return false;
    }
    match index.checked_sub(1).and_then(|previous| messages.get(previous)) {
        Some(previous) => previous.tool_calls.is_empty(),
        None => true,
    }
}

/// Trim the oldest turns until the history fits `budget_tokens`.
///
/// `keep_last` messages are always kept, whatever their size.
pub fn compact_history(messages: &[ChatMessage], budget_tokens: u32, keep_last: usize) -> CompactionOutcome {
    if messages.is_empty() || budget_tokens == 0 {
        return CompactionOutcome { messages: messages.to_vec(), omitted: 0 };
    }
    let keep = keep_last.min(messages.len());
    let mut start = messages.len() - keep;
    let mut tokens = history_tokens(&messages[start..]);

    while start > 0 {
        let candidate = &messages[start - 1];
        let candidate_tokens = message_tokens(candidate);
        if tokens.saturating_add(candidate_tokens) > budget_tokens {
            // Move to the nearest earlier turn start instead of splitting a pair.
            let mut cut = start - 1;
            while cut > 0 && !is_turn_start(messages, cut) {
                cut -= 1;
            }
            if cut == 0 {
                break;
            }
            start = cut;
            tokens = history_tokens(&messages[start..]);
            continue;
        }
        tokens = tokens.saturating_add(candidate_tokens);
        start -= 1;
        // Never leave a tool result without its assistant tool-call message.
        // `start > 0` is a deliberate guard: the TypeScript version could index
        // -1 here, which sliced the last element by accident.
        if start > 0 && messages[start].role == Role::User && !messages[start].tool_results.is_empty() {
            start -= 1;
        }
    }

    let kept = messages[start..].to_vec();
    CompactionOutcome { messages: kept, omitted: messages.len() - (messages.len() - start) }
}

/// Single entry point used by the turn engine.
pub fn compact(messages: &[ChatMessage], budget_tokens: u32, keep_last: usize) -> CompactionOutcome {
    compact_history(messages, budget_tokens, keep_last)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::{ToolCall, ToolResult};

    fn user(content: &str) -> ChatMessage {
        ChatMessage::user(content)
    }

    fn assistant(content: &str) -> ChatMessage {
        ChatMessage::assistant(content)
    }

    fn call(id: &str) -> ChatMessage {
        let mut message = ChatMessage::assistant("");
        message.tool_calls = vec![ToolCall {
            id: id.to_string(),
            name: "read_file".into(),
            input: "{\"path\":\"a.ts\"}".into(),
        }];
        message
    }

    fn result(id: &str) -> ChatMessage {
        let mut message = ChatMessage::user("");
        message.tool_results = vec![ToolResult {
            id: id.to_string(),
            name: "read_file".into(),
            output: "x".repeat(400),
            is_error: false,
            images: Vec::new(),
        }];
        message
    }

    #[test]
    fn keeps_everything_when_it_already_fits() {
        let messages = vec![user("bonjour"), assistant("salut")];
        let output = compact_history(&messages, 10_000, 6);
        assert_eq!(output.omitted, 0);
        assert_eq!(output.messages.len(), messages.len());
        assert_eq!(output.messages[0].content, "bonjour");
        assert_eq!(output.messages[1].content, "salut");
        assert!(!needs_compaction(&messages, 10_000));
        assert!(needs_compaction(&messages, 1));
    }

    #[test]
    fn drops_the_oldest_turns_to_respect_the_budget() {
        let messages = vec![
            user(&"vieux tour ".repeat(500)),
            assistant(&"réponse ".repeat(500)),
            user("récent"),
            assistant("ok"),
        ];
        let output = compact_history(&messages, 400, 2);
        assert!(output.omitted > 0);
        assert_eq!(output.messages.last().map(|message| message.content.as_str()), Some("ok"));
        assert!(history_tokens(&output.messages) <= 400 + message_tokens(&messages[2]) + message_tokens(&messages[3]));
    }

    #[test]
    fn never_separates_a_tool_call_from_its_result() {
        let messages = vec![
            user(&"ancien ".repeat(300)),
            assistant(&"x ".repeat(300)),
            user("nouveau"),
            call("t1"),
            result("t1"),
            assistant("fini"),
        ];
        let output = compact_history(&messages, 300, 2);
        let has_call = output.messages.iter().any(|message| !message.tool_calls.is_empty());
        let has_result = output.messages.iter().any(|message| !message.tool_results.is_empty());
        assert_eq!(has_call, has_result);
        assert_eq!(output.messages.last().map(|message| message.content.as_str()), Some("fini"));
    }

    #[test]
    fn keeps_everything_when_the_budget_is_zero() {
        let messages = vec![user("bonjour")];
        assert_eq!(compact_history(&messages, 0, 2).omitted, 0);
        assert!(compact_history(&[], 100, 2).messages.is_empty());
    }

    #[test]
    fn counts_tool_payloads_in_the_estimate() {
        assert!(message_tokens(&result("t1")) > 100);
        assert!(message_tokens(&call("t1")) > message_tokens(&assistant("")));
    }

    #[test]
    fn keeps_a_tool_pair_at_the_start_of_the_history() {
        // The first message is a tool result: the guard must not underflow.
        let messages = vec![result("t1"), assistant("fini"), user("encore")];
        let output = compact_history(&messages, 1, 1);
        assert!(output.omitted <= messages.len());
        assert!(output.messages.len() >= 1);
    }
}
