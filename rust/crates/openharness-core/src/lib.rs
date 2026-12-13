//! OpenHarness engine, in Rust.
//!
//! Portable core shared by the Tauri desktop shell, the mobile FFI layer and
//! (later) the headless CLI. It owns providers, SQLite storage, the coding
//! tools, checkpoints, teams/missions, MCP, web search, skills, automations and
//! the agent loop; it has no windowing or IPC dependency.

pub mod agent;
pub mod agents;
pub mod approvals;
pub mod artifacts;
pub mod automations;
pub mod browser;
pub mod browser_utils;
pub mod capabilities;
pub mod checkpoints;
pub mod compaction;
pub mod db;
pub mod delegation;
pub mod error;
pub mod mcp;
pub mod mcp_http;
pub mod mission;
pub mod models;
pub mod project_index;
pub mod providers;
pub mod sandbox;
pub mod search;
pub mod secrets;
pub mod skills;
pub mod sse;
pub mod teamchat;
pub mod teams;
pub mod tools;
pub mod updater;
pub mod vm;
pub mod web;
pub mod workspace;

pub use error::{Error, Result};
