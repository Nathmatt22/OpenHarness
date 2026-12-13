//! OpenHarness desktop shell.
//!
//! Owns the window and the command surface; the engine itself lives in
//! `openharness-core` and stays free of windowing code.

mod commands;

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use openharness_core::approvals::ApprovalRegistry;
use openharness_core::db::Database;
use openharness_core::mcp::McpRegistry;
use openharness_core::providers::Providers;
use openharness_core::secrets::FileSecretStore;
use tauri::Manager;

use commands::AppState;

fn main() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .setup(|app| {
            let data_dir = app.path().app_data_dir()?;
            std::fs::create_dir_all(&data_dir)?;
            let home = app.path().home_dir()?;

            let db_path = data_dir.join("openharness.sqlite");
            let db = Arc::new(Database::open(&db_path)?);
            let secrets = FileSecretStore::new(data_dir.join("secrets.json"));
            let providers = Providers::new()?;

            // Machines live next to the database; MCP servers in one JSON file.
            let vm_base = data_dir.join("vm");
            std::fs::create_dir_all(&vm_base)?;
            let mcp_config = data_dir.join("mcp.json");

            app.manage(AppState {
                db,
                db_path: db_path.to_string_lossy().to_string(),
                secrets,
                providers,
                cancels: Arc::new(Mutex::new(HashMap::new())),
                mission_cancels: Arc::new(Mutex::new(HashMap::new())),
                thread_cancels: Arc::new(Mutex::new(HashMap::new())),
                automation_cancels: Arc::new(Mutex::new(HashMap::new())),
                mission_index: Arc::new(Mutex::new(HashMap::new())),
                approvals: Arc::new(ApprovalRegistry::new()),
                mcp: Arc::new(tokio::sync::Mutex::new(McpRegistry::new())),
                mcp_config,
                vm_base,
                home,
            });
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            // application, connections, agents, conversations, checkpoints
            commands::init_app,
            commands::get_setting,
            commands::set_setting,
            commands::list_connections,
            commands::save_connection,
            commands::delete_connection,
            commands::test_connection,
            commands::list_agents,
            commands::save_agent,
            commands::delete_agent,
            commands::create_conversation,
            commands::list_conversations,
            commands::conversation_messages,
            commands::rename_conversation,
            commands::delete_conversation,
            commands::set_conversation_project,
            commands::pick_project_folder,
            commands::list_checkpoints,
            commands::revert_checkpoint,
            // chat
            commands::send_chat,
            commands::stop_chat,
            // teams, missions, team chat
            commands::list_teams,
            commands::save_team,
            commands::delete_team,
            commands::start_mission,
            commands::stop_mission,
            commands::list_missions,
            commands::mission_events,
            commands::teamchat_create,
            commands::teamchat_list,
            commands::teamchat_messages,
            commands::teamchat_send,
            commands::teamchat_stop,
            // virtual machines
            commands::vme_create,
            commands::vme_list,
            commands::vme_delete,
            commands::vme_files,
            // MCP
            commands::mcp_list,
            commands::mcp_save,
            commands::mcp_delete,
            commands::mcp_connect,
            commands::mcp_disconnect,
            commands::mcp_status,
            // skills
            commands::skills_list,
            commands::skills_read,
            commands::skills_reload,
            // web search
            commands::search_config,
            commands::search_save,
            commands::search_test,
            // automations
            commands::automations_list,
            commands::automations_save,
            commands::automations_delete,
            commands::automations_runs,
            commands::automations_run,
            // approvals and project search
            commands::approval_respond,
            commands::search_project,
        ])
        .run(tauri::generate_context!())
        .expect("échec du démarrage d’OpenHarness");
}
