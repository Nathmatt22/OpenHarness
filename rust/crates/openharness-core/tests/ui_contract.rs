//! The new frontend reads camelCase keys. These tests lock the JSON shape the
//! Tauri commands return, so a serde attribute change cannot break the UI
//! silently.

use openharness_core::checkpoints::CheckpointSummary;
use openharness_core::models::{Conversation, Message, Role};

#[test]
fn conversation_payload_uses_camel_case() {
    let conversation = Conversation {
        id: "c1".into(),
        title: "Test".into(),
        agent_id: Some("developer".into()),
        connection_id: None,
        project_path: Some("/tmp/project".into()),
        folder_id: None,
        team_id: None,
        incognito: false,
        created_at: "2026-12-13T00:00:00.000Z".into(),
    };
    let value = serde_json::to_value(&conversation).unwrap();
    assert_eq!(value["agentId"], "developer");
    assert_eq!(value["projectPath"], "/tmp/project");
    assert!(value.get("createdAt").is_some());
    assert!(value.get("agent_id").is_none());
    assert!(value.get("created_at").is_none());
}

#[test]
fn message_payload_uses_camel_case_and_keeps_tool_shapes() {
    let mut message = Message::new("c1", Role::Assistant, "salut");
    message.tool_calls = vec![openharness_core::models::ToolCall {
        id: "call_1".into(),
        name: "read_file".into(),
        input: "{}".into(),
    }];
    let value = serde_json::to_value(&message).unwrap();
    assert_eq!(value["conversationId"], "c1");
    assert!(value.get("createdAt").is_some());
    assert_eq!(value["toolCalls"][0]["name"], "read_file");
    assert_eq!(value["role"], "assistant");
}

#[test]
fn checkpoint_payload_matches_the_ui() {
    let summary = CheckpointSummary {
        id: "k1".into(),
        label: "tour agent".into(),
        created_at: "2026-12-13T00:00:00.000Z".into(),
        reverted: false,
    };
    let value = serde_json::to_value(&summary).unwrap();
    assert_eq!(value["id"], "k1");
    assert_eq!(value["label"], "tour agent");
    assert!(value.get("createdAt").is_some());
}
