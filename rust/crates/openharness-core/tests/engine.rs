//! End-to-end checks of the portable engine: confinement, tools, checkpoints,
//! storage, SSE streaming over real HTTP and the agent loop.

use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use async_trait::async_trait;
use serde_json::json;

use openharness_core::agent::{run_turn, ChatBackend, TurnEvent, TurnOptions};
use openharness_core::checkpoints::CheckpointStore;
use openharness_core::db::Database;
use openharness_core::models::{
    ChatEvent, ChatMessage, Message, ProviderInput, ProviderType, Role, TokenUsage,
};
use openharness_core::providers::{CancelFlag, Providers, StreamOptions};
use openharness_core::tools::{execute_project_tool, resolve_inside_root, ProjectToolContext};

fn temp_dir(name: &str) -> PathBuf {
    let nanos = SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos();
    let mut dir = std::env::temp_dir();
    dir.push(format!("oh-{name}-{}-{nanos}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

#[test]
fn confinement_rejects_escapes() {
    let root = temp_dir("escape");
    std::fs::create_dir_all(root.join("src")).unwrap();
    std::fs::write(root.join("src").join("main.rs"), "fn main() {}").unwrap();

    assert!(resolve_inside_root(&root, "src/main.rs").is_ok());
    assert!(resolve_inside_root(&root, "./src/../src/main.rs").is_ok());

    let outside = resolve_inside_root(&root, "../secret.txt");
    assert!(outside.is_err(), "a parent path must be refused");
    assert!(outside.unwrap_err().is_policy());

    assert!(resolve_inside_root(&root, "/etc/passwd").unwrap_err().is_policy());
    assert!(resolve_inside_root(&root, "src/../../x").unwrap_err().is_policy());
    assert!(resolve_inside_root(&root, "a\0b").unwrap_err().is_policy());

    let _ = std::fs::remove_dir_all(root);
}

#[tokio::test]
async fn tools_write_read_edit_and_bounds() {
    let root = temp_dir("tools");
    let ctx = ProjectToolContext::new(&root);

    let write = execute_project_tool(
        "write_file",
        &json!({ "path": "src/note.txt", "content": "bonjour\nligne2\n" }),
        &ctx,
    )
    .await;
    assert!(!write.is_error, "{}", write.output);

    let read = execute_project_tool("read_file", &json!({ "path": "src/note.txt" }), &ctx).await;
    assert!(!read.is_error);
    assert!(read.output.contains("    1 | bonjour"));

    let edit = execute_project_tool(
        "edit_file",
        &json!({ "path": "src/note.txt", "old_string": "bonjour", "new_string": "salut" }),
        &ctx,
    )
    .await;
    assert!(!edit.is_error, "{}", edit.output);
    assert_eq!(std::fs::read_to_string(root.join("src/note.txt")).unwrap(), "salut\nligne2\n");

    let missing = execute_project_tool(
        "edit_file",
        &json!({ "path": "src/note.txt", "old_string": "absent", "new_string": "x" }),
        &ctx,
    )
    .await;
    assert!(missing.is_error);

    let escape = execute_project_tool("read_file", &json!({ "path": "../etc/passwd" }), &ctx).await;
    assert!(escape.is_error);

    let list = execute_project_tool("list_dir", &json!({ "path": "src", "depth": 2 }), &ctx).await;
    assert!(list.output.contains("src/note.txt"), "{}", list.output);

    let glob = execute_project_tool("glob", &json!({ "pattern": "**/*.txt" }), &ctx).await;
    assert!(glob.output.contains("src/note.txt"), "{}", glob.output);

    let grep = execute_project_tool("grep", &json!({ "pattern": "SALUT" }), &ctx).await;
    assert!(grep.output.contains("src/note.txt:1:"), "{}", grep.output);

    let _ = std::fs::remove_dir_all(root);
}

#[tokio::test]
async fn command_runs_in_the_project() {
    let root = temp_dir("command");
    let ctx = ProjectToolContext::new(&root);
    let outcome = execute_project_tool(
        "run_command",
        &json!({ "command": "printf 'ok'", "timeout_ms": 10_000 }),
        &ctx,
    )
    .await;
    assert!(!outcome.is_error, "{}", outcome.output);
    assert!(outcome.output.contains("ok"), "{}", outcome.output);
    assert!(outcome.output.contains("Code de sortie : 0"));

    let failing = execute_project_tool("run_command", &json!({ "command": "exit 3" }), &ctx).await;
    assert!(failing.output.contains("Code de sortie : 3"), "{}", failing.output);
    let _ = std::fs::remove_dir_all(root);
}

#[tokio::test]
async fn checkpoint_restores_the_previous_turn() {
    let root = temp_dir("checkpoint");
    let db = Arc::new(Database::open_in_memory().unwrap());
    let store = CheckpointStore::new(db.clone(), &root);
    let conversation = db.create_conversation("Test", None, None).unwrap();

    std::fs::write(root.join("app.txt"), "version 1").unwrap();
    let checkpoint = store.begin(&conversation.id, "turn 1").unwrap();
    let ctx = ProjectToolContext::new(&root).with_writer_snapshot(store.snapshotter(&checkpoint));

    let edited = execute_project_tool(
        "write_file",
        &json!({ "path": "app.txt", "content": "version 2" }),
        &ctx,
    )
    .await;
    assert!(!edited.is_error, "{}", edited.output);
    let created = execute_project_tool("write_file", &json!({ "path": "new.txt", "content": "neuf" }), &ctx).await;
    assert!(!created.is_error, "{}", created.output);

    assert_eq!(std::fs::read_to_string(root.join("app.txt")).unwrap(), "version 2");
    assert!(root.join("new.txt").exists());

    let restored = store.revert(&checkpoint).unwrap();
    assert_eq!(restored, 2);
    assert_eq!(std::fs::read_to_string(root.join("app.txt")).unwrap(), "version 1");
    assert!(!root.join("new.txt").exists());

    assert_eq!(store.list(&conversation.id).unwrap().len(), 1);
    assert!(store.list(&conversation.id).unwrap()[0].reverted);

    let _ = std::fs::remove_dir_all(root);
}

#[test]
fn database_round_trips_conversations_and_messages() {
    let db = Database::open_in_memory().unwrap();
    db.set_setting("lang", "fr").unwrap();
    assert_eq!(db.get_setting("lang").unwrap().as_deref(), Some("fr"));

    let conversation = db.create_conversation("Nouvelle conversation", Some("developer"), None).unwrap();
    let mut message = Message::new(&conversation.id, Role::User, "bonjour");
    message.input_tokens = Some(12);
    db.append_message(&message).unwrap();

    let messages = db.messages(&conversation.id).unwrap();
    assert_eq!(messages.len(), 1);
    assert_eq!(messages[0].content, "bonjour");
    assert_eq!(messages[0].input_tokens, Some(12));

    db.rename_conversation(&conversation.id, "Renommée").unwrap();
    assert_eq!(db.conversation(&conversation.id).unwrap().unwrap().title, "Renommée");
    db.delete_conversation(&conversation.id).unwrap();
    assert!(db.conversation(&conversation.id).unwrap().is_none());
}

async fn serve_once(response: &'static str) -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = listener.local_addr().unwrap();
    tokio::spawn(async move {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        let Ok((mut socket, _)) = listener.accept().await else { return };
        let mut buffer = vec![0u8; 8192];
        let _ = socket.read(&mut buffer).await;
        let _ = socket.write_all(response.as_bytes()).await;
        let _ = socket.flush().await;
    });
    format!("http://{address}/v1")
}

#[tokio::test]
async fn streams_text_and_usage_over_http() {
    let body = "HTTP/1.1 200 OK\r\ncontent-type: text/event-stream\r\nconnection: close\r\n\r\n\
data: {\"choices\":[{\"delta\":{\"content\":\"Bon\"}}]}\n\n\
data: {\"choices\":[{\"delta\":{\"content\":\"jour\"}}],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":2}}\n\n\
data: [DONE]\n\n";
    let base_url = serve_once(body).await;
    let provider = ProviderInput { kind: ProviderType::Custom, base_url: Some(base_url), api_key: None, model: "local".into() };
    let providers = Providers::new().unwrap();

    let mut events: Vec<ChatEvent> = Vec::new();
    let usage = providers
        .stream(
            &provider,
            &[ChatMessage::user("salut")],
            &StreamOptions::default(),
            &CancelFlag::new(),
            |event| {
                events.push(event);
                true
            },
        )
        .await
        .unwrap();

    assert_eq!(events, vec![ChatEvent::Text("Bon".into()), ChatEvent::Text("jour".into())]);
    assert_eq!(usage.input, 7);
    assert_eq!(usage.output, 2);
    assert!(!usage.estimated);
}

#[tokio::test]
async fn streams_tool_calls_over_http() {
    let body = "HTTP/1.1 200 OK\r\ncontent-type: text/event-stream\r\nconnection: close\r\n\r\n\
data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_7\",\"function\":{\"name\":\"read_file\",\"arguments\":\"{\\\"path\\\":\"}}]}}]}\n\n\
data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"a.txt\\\"}\"}}]}}]}\n\n\
data: [DONE]\n\n";
    let base_url = serve_once(body).await;
    let provider = ProviderInput { kind: ProviderType::Custom, base_url: Some(base_url), api_key: None, model: "local".into() };
    let providers = Providers::new().unwrap();

    let mut events: Vec<ChatEvent> = Vec::new();
    let _ = providers
        .stream(&provider, &[ChatMessage::user("lis a.txt")], &StreamOptions::default(), &CancelFlag::new(), |event| {
            events.push(event);
            true
        })
        .await
        .unwrap();

    assert_eq!(
        events,
        vec![ChatEvent::Tool { id: "call_7".into(), name: "read_file".into(), input: "{\"path\":\"a.txt\"}".into() }]
    );
}

#[tokio::test]
async fn provider_errors_are_reported() {
    let body = "HTTP/1.1 401 Unauthorized\r\ncontent-type: application/json\r\nconnection: close\r\n\r\n{\"error\":{\"message\":\"clé invalide\"}}";
    let base_url = serve_once(body).await;
    let provider = ProviderInput { kind: ProviderType::Custom, base_url: Some(base_url), api_key: Some("bad".into()), model: "local".into() };
    let providers = Providers::new().unwrap();
    let error = providers
        .stream(&provider, &[ChatMessage::user("salut")], &StreamOptions::default(), &CancelFlag::new(), |_| true)
        .await
        .unwrap_err();
    assert!(error.to_string().contains("401"), "{error}");
}

struct FakeBackend {
    round: AtomicUsize,
}

#[async_trait]
impl ChatBackend for FakeBackend {
    async fn stream(
        &self,
        _provider: &ProviderInput,
        _messages: &[ChatMessage],
        _opts: &StreamOptions,
        _cancel: &CancelFlag,
        on_event: &mut (dyn FnMut(ChatEvent) -> bool + Send),
    ) -> openharness_core::Result<TokenUsage> {
        let round = self.round.fetch_add(1, Ordering::SeqCst);
        if round == 0 {
            on_event(ChatEvent::Text("je crée le fichier".into()));
            on_event(ChatEvent::Tool {
                id: "call_1".into(),
                name: "write_file".into(),
                input: json!({ "path": "note.txt", "content": "bonjour" }).to_string(),
            });
        } else {
            on_event(ChatEvent::Text("fichier créé".into()));
        }
        Ok(TokenUsage { input: 3, output: 2, total: 5, estimated: false })
    }
}

#[tokio::test]
async fn agent_loop_runs_a_tool_then_answers() {
    let root = temp_dir("loop");
    let ctx = ProjectToolContext::new(&root);
    let provider = ProviderInput { kind: ProviderType::Custom, base_url: Some("http://local".into()), api_key: None, model: "local".into() };
    let backend = FakeBackend { round: AtomicUsize::new(0) };
    let mut messages = vec![ChatMessage::user("crée note.txt")];
    let mut events: Vec<TurnEvent> = Vec::new();

    let outcome = run_turn(
        &backend,
        &provider,
        &mut messages,
        Some(&ctx),
        &CancelFlag::new(),
        &TurnOptions::with_project_tools(),
        &mut |event| events.push(event),
    )
    .await
    .unwrap();

    assert_eq!(outcome.text, "fichier créé");
    assert_eq!(outcome.steps, 2);
    assert_eq!(outcome.usage.total, 10);
    assert_eq!(std::fs::read_to_string(root.join("note.txt")).unwrap(), "bonjour");

    // user, assistant+tool_call, tool results, final assistant.
    assert_eq!(messages.len(), 4);
    assert_eq!(messages[1].role, Role::Assistant);
    assert_eq!(messages[1].tool_calls[0].name, "write_file");
    assert_eq!(messages[2].tool_results.len(), 1);
    assert!(!messages[2].tool_results[0].is_error, "{}", messages[2].tool_results[0].output);
    assert_eq!(messages[3].content, "fichier créé");

    assert!(events.iter().any(|event| matches!(event, TurnEvent::ToolStarted { name, .. } if name == "write_file")));
    assert!(events.iter().any(|event| matches!(event, TurnEvent::Done { .. })));

    let _ = std::fs::remove_dir_all(root);
}

#[tokio::test]
async fn cancellation_stops_the_turn() {
    let cancel = CancelFlag::new();
    cancel.cancel();
    let backend = FakeBackend { round: AtomicUsize::new(0) };
    let provider = ProviderInput { kind: ProviderType::Custom, base_url: Some("http://local".into()), api_key: None, model: "local".into() };
    let mut messages = vec![ChatMessage::user("salut")];
    let error = run_turn(
        &backend,
        &provider,
        &mut messages,
        None,
        &cancel,
        &TurnOptions::default(),
        &mut |_| {},
    )
    .await
    .unwrap_err();
    assert!(error.to_string().contains("interrompue"), "{error}");
}
