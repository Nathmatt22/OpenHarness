//! Delegation helpers: one `delegate_task` call becomes a bounded list of
//! parallel sub-tasks, and their answers are merged for the parent agent.
//!
//! Ported from `electron/delegation.ts`.
//! Building the sub-agent prompt stays in the tool layer; this module owns the
//! normalisation and the bounded depth.

use serde_json::Value;

/// At most four sub-tasks per call, as in the Electron build.
pub const MAX_DELEGATIONS: usize = 4;
/// A delegated agent cannot delegate further than this depth.
pub const MAX_DELEGATION_DEPTH: u8 = 2;

/// Normalised delegation request.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct DelegationRequest {
    pub agent_id: Option<String>,
    /// Non-empty, trimmed, bounded task list.
    pub tasks: Vec<String>,
}

impl DelegationRequest {
    pub fn is_empty(&self) -> bool {
        self.tasks.is_empty()
    }
}

/// Normalise a `delegate_task` input: one `task` or a `tasks` list, trimmed,
/// empty entries dropped, at most [`MAX_DELEGATIONS`] kept.
pub fn normalize_delegations(input: &Value) -> DelegationRequest {
    let agent_id = input
        .get("agent_id")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .map(str::to_string);

    let single = input
        .get("task")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .map(str::to_string);

    let list: Vec<String> = input
        .get("tasks")
        .and_then(Value::as_array)
        .map(|values| {
            values
                .iter()
                .filter_map(Value::as_str)
                .map(str::trim)
                .filter(|value| !value.is_empty())
                .map(str::to_string)
                .collect()
        })
        .unwrap_or_default();

    let mut tasks = if list.is_empty() {
        single.into_iter().collect::<Vec<String>>()
    } else {
        list
    };
    tasks.truncate(MAX_DELEGATIONS);
    DelegationRequest { agent_id, tasks }
}

/// True when a sub-agent may itself delegate: the depth must stay under the cap.
pub fn may_delegate(depth: u8) -> bool {
    depth < MAX_DELEGATION_DEPTH
}

/// Human-readable section for one sub-agent result.
pub fn format_delegation_results(tasks: &[String], results: &[String]) -> String {
    if results.len() == 1 {
        return results[0].clone();
    }
    results
        .iter()
        .enumerate()
        .map(|(index, result)| {
            let label: String = tasks.get(index).map(|task| task.chars().take(80).collect()).unwrap_or_default();
            format!("## Sous-tâche {} : {label}\n{result}", index + 1)
        })
        .collect::<Vec<String>>()
        .join("\n\n")
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn accepts_one_task_or_a_bounded_list() {
        assert_eq!(normalize_delegations(&json!({ "task": "explore" })).tasks, vec!["explore"]);
        assert_eq!(normalize_delegations(&json!({ "tasks": ["a", " ", "b"] })).tasks, vec!["a", "b"]);
        assert_eq!(
            normalize_delegations(&json!({ "tasks": ["1", "2", "3", "4", "5"] })).tasks.len(),
            MAX_DELEGATIONS
        );
        assert!(normalize_delegations(&json!({})).tasks.is_empty());
    }

    #[test]
    fn keeps_a_trimmed_agent_id() {
        let request = normalize_delegations(&json!({ "agent_id": "  reviewer ", "task": "relis" }));
        assert_eq!(request.agent_id.as_deref(), Some("reviewer"));
        let blank = normalize_delegations(&json!({ "agent_id": "   ", "task": "x" }));
        assert!(blank.agent_id.is_none());
    }

    #[test]
    fn formats_several_results_with_their_task_label() {
        let text = format_delegation_results(
            &["tâche A".to_string(), "tâche B".to_string()],
            &["résultat A".to_string(), "résultat B".to_string()],
        );
        assert!(text.contains("Sous-tâche 1"));
        assert!(text.contains("résultat B"));
        assert_eq!(format_delegation_results(&["seule".to_string()], &["ok".to_string()]), "ok");
    }

    #[test]
    fn delegation_depth_is_bounded() {
        assert!(may_delegate(0));
        assert!(may_delegate(1));
        assert!(!may_delegate(MAX_DELEGATION_DEPTH));
    }
}
