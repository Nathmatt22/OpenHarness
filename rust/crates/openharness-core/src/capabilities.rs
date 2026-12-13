//! Folder capability flags and the per-team capability policy.
//!
//! Ported from `shared/workspace-flags.ts` (flag decoding), `electron/main.ts`
//! (`teamCapabilities`, `buildWorkspaceContext`) and the refusal messages of
//! `electron/workspace.ts`. A stored folder entry is either:
//!   - `path`            → read-only access
//!   - `path [WRITABLE]` → read, write, delete and mkdir
//! and the legacy `[DIR WRITABLE] path` prefix is normalized too.

use std::collections::BTreeSet;
use std::sync::OnceLock;

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::error::{Error, Result};

/// Suffix flag: `path [WRITABLE]`.
fn suffix_flag() -> &'static Regex {
    static FLAG: OnceLock<Regex> = OnceLock::new();
    FLAG.get_or_init(|| Regex::new(r"(?i)\s*\[(READ_ONLY|WRITABLE)\]$").expect("valid flag regex"))
}

/// Legacy prefix form: `[DIR WRITABLE] path`.
fn prefix_flag() -> &'static Regex {
    static FLAG: OnceLock<Regex> = OnceLock::new();
    FLAG.get_or_init(|| Regex::new(r"(?i)^\[(?:DIR )?(READ_ONLY|WRITABLE)\]\s*").expect("valid flag regex"))
}

/// Decoded folder entries: clean paths in stored order, plus the writable set.
pub fn parse_folder_flags(entries: &[String]) -> (Vec<String>, BTreeSet<String>) {
    let mut folders: Vec<String> = Vec::new();
    let mut writable: BTreeSet<String> = BTreeSet::new();
    for entry in entries {
        let mut value = entry.trim().to_string();
        if value.is_empty() {
            continue;
        }
        let mut flag = String::new();
        if let Some(found) = suffix_flag().find(&value) {
            flag = found.as_str().trim().trim_start_matches('[').trim_end_matches(']').to_uppercase();
            value = value[..found.start()].trim().to_string();
        }
        if let Some(found) = prefix_flag().find(&value) {
            if flag.is_empty() {
                flag = found.as_str().trim().trim_end_matches(|c: char| c.is_whitespace()).to_uppercase();
                flag = flag.trim_start_matches('[').trim_end_matches(']').to_string();
                flag = flag.strip_prefix("DIR ").unwrap_or(&flag).to_string();
            }
            value = value[found.end()..].trim().to_string();
        }
        if value.is_empty() {
            continue;
        }
        if !folders.contains(&value) {
            folders.push(value.clone());
        }
        if flag == "WRITABLE" {
            writable.insert(value);
        }
    }
    (folders, writable)
}

/// Encode clean folders plus the writable subset back into stored entries.
pub fn encode_folder_flags(folders: &[String], writable: &BTreeSet<String>) -> Vec<String> {
    folders
        .iter()
        .map(|folder| {
            if writable.contains(folder) {
                format!("{folder} [WRITABLE]")
            } else {
                folder.clone()
            }
        })
        .collect()
}

/// Per-folder capability summary, the shape Settings shows.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FolderEmbed {
    pub folder: String,
    pub writable: bool,
}

/// Decode entries into renderer-friendly folder summaries.
pub fn folder_embeds(entries: &[String]) -> Vec<FolderEmbed> {
    let (folders, writable) = parse_folder_flags(entries);
    folders
        .into_iter()
        .map(|folder| FolderEmbed {
            writable: writable.contains(&folder),
            folder,
        })
        .collect()
}

/// Decoded workspace capabilities of one team.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct TeamCapabilities {
    /// Assigned folders, plain paths.
    pub folders: Vec<String>,
    /// Subset of `folders` where writes are allowed.
    pub writable: BTreeSet<String>,
    /// Team-level switch for `RUN` / `RUN_WAIT`.
    pub allow_run: bool,
    /// Assigned virtual machine id, when the team has one.
    pub virtual_machine: Option<String>,
    /// Team-level switch for `VM_RUN` / `VM_RUN_WAIT`.
    pub vm_allow_run: bool,
}

impl TeamCapabilities {
    /// Build from stored folder entries and the team flags.
    pub fn from_entries(
        entries: &[String],
        allow_run: bool,
        virtual_machine: Option<String>,
        vm_allow_run: bool,
    ) -> Self {
        let (folders, writable) = parse_folder_flags(entries);
        Self { folders, writable, allow_run, virtual_machine, vm_allow_run }
    }

    /// True when at least one folder is writable.
    pub fn can_write(&self) -> bool {
        !self.writable.is_empty()
    }

    /// True when the team owns a virtual machine.
    pub fn has_machine(&self) -> bool {
        self.virtual_machine.is_some()
    }
}

/// One action the policy can allow or refuse.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Capability {
    /// Read a file of an assigned folder.
    Read,
    /// Create or replace a file in a writable folder.
    Write,
    /// Delete a file or an empty folder.
    Delete,
    /// Create a folder.
    Mkdir,
    /// Launch an application from an assigned folder.
    Run,
    /// Read inside the team machine.
    VmRead,
    /// Write inside the team machine.
    VmWrite,
    /// Run a command inside the team machine.
    VmRun,
    /// Real web search and page fetch.
    Web,
    /// Call a connected MCP server tool.
    Mcp,
    /// Load an agent skill.
    Skill,
}

impl Capability {
    /// Stable name used in logs and refusals.
    pub fn label(self) -> &'static str {
        match self {
            Self::Read => "read",
            Self::Write => "write",
            Self::Delete => "delete",
            Self::Mkdir => "mkdir",
            Self::Run => "run",
            Self::VmRead => "vm_read",
            Self::VmWrite => "vm_write",
            Self::VmRun => "vm_run",
            Self::Web => "web",
            Self::Mcp => "mcp",
            Self::Skill => "skill",
        }
    }
}

/// Check one capability against the team policy.
///
/// Reads need at least one assigned folder, write-like actions need a writable
/// folder, `RUN` needs the team toggle, and the `VM_*` family needs an assigned
/// machine (plus the VM toggle for commands).
pub fn check(capabilities: &TeamCapabilities, capability: Capability) -> Result<()> {
    match capability {
        Capability::Read | Capability::Write | Capability::Delete | Capability::Mkdir => {
            if capabilities.folders.is_empty() {
                return Err(Error::policy("Cette équipe n’a aucun dossier assigné."));
            }
            if matches!(capability, Capability::Write | Capability::Delete | Capability::Mkdir)
                && capabilities.writable.is_empty()
            {
                return Err(Error::policy("Aucun dossier en écriture pour cette équipe."));
            }
            Ok(())
        }
        Capability::Run => {
            if capabilities.folders.is_empty() {
                return Err(Error::policy("Cette équipe n’a aucun dossier assigné."));
            }
            if !capabilities.allow_run {
                return Err(Error::policy(
                    "Le lancement d’applications est désactivé pour cette équipe.",
                ));
            }
            Ok(())
        }
        Capability::VmRead | Capability::VmWrite => {
            if !capabilities.has_machine() {
                return Err(Error::policy("Cette équipe n’a pas d’environnement virtuel."));
            }
            Ok(())
        }
        Capability::VmRun => {
            if !capabilities.has_machine() {
                return Err(Error::policy("Cette équipe n’a pas d’environnement virtuel."));
            }
            if !capabilities.vm_allow_run {
                return Err(Error::policy(
                    "Les commandes dans l’environnement virtuel sont désactivées pour cette équipe.",
                ));
            }
            Ok(())
        }
        // Global switches (search keys, MCP servers, skills catalog) live in
        // settings, not on the team row.
        Capability::Web | Capability::Mcp | Capability::Skill => Ok(()),
    }
}

/// Names of the folders assigned to a team, for the mission intro.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FolderListing {
    pub folder: String,
    /// Entry names directly inside the folder, sorted by the caller.
    pub entries: Vec<String>,
}

/// Workspace intro sent to every agent of a team.
///
/// Mirrors `buildWorkspaceContext` of the Electron build: a folder listing with
/// its access level, then the action markers the team may use. Empty when the
/// team has no folder.
pub fn workspace_context(capabilities: &TeamCapabilities, listing: Option<&[FolderListing]>) -> String {
    if capabilities.folders.is_empty() {
        return String::new();
    }
    let context = match listing {
        Some(listing) => {
            let lines: Vec<String> = listing
                .iter()
                .map(|item| {
                    let access = if capabilities.writable.contains(&item.folder) {
                        "[écriture autorisée]"
                    } else {
                        "[lecture seule]"
                    };
                    let names = if item.entries.is_empty() {
                        "(vide)".to_string()
                    } else {
                        item.entries.join(", ")
                    };
                    format!("{access} {} → {names}", item.folder)
                })
                .collect();
            format!("\n\nDossiers assignés à l’équipe :\n{}", lines.join("\n"))
        }
        // The caller could not list the folders: say so, like the Electron build.
        None => String::new(),
    };
    let mut checks: Vec<String> = vec![
        "Pour lire un fichier, écris une ligne complète \"READ: chemin/relatif.ext\".".to_string(),
    ];
    if capabilities.can_write() {
        checks.push("Dans les dossiers marqués [écriture autorisée], tu peux aussi demander, sur une seule ligne :".to_string());
        checks.push("- \"WRITE: chemin/relatif.ext | contenu complet du fichier\" (crée ou remplace le fichier, 512 Ko max) ;".to_string());
        checks.push("- \"MKDIR: sous/dossier\" ;".to_string());
        checks.push("- \"DELETE: chemin/relatif\" (fichier ou dossier vide).".to_string());
    } else {
        checks.push("Ces dossiers sont en lecture seule : aucune écriture n’est possible.".to_string());
    }
    if capabilities.allow_run {
        checks.push("Tu peux lancer des applications installées par leur nom, ou par un chemin dans les dossiers assignés :".to_string());
        checks.push("- \"RUN: programme argument1 argument2\" pour lancer sans attendre (aperçu de sortie limité) ;".to_string());
        checks.push("- \"RUN_WAIT: programme arguments | sous/dossier\" pour attendre la fin et obtenir le code de sortie (120 s max) ; le segment après | est le dossier de travail.".to_string());
        checks.push("N’invente jamais une exécution : si tu n’as pas réellement lancé de commande, dis-le.".to_string());
    }
    let bullets: Vec<String> = checks.iter().map(|line| format!("- {line}")).collect();
    format!("{context}\n\nActions disponibles :\n{}", bullets.join("\n"))
}

#[cfg(test)]
mod tests {
    use super::*;

    const WRITABLE: &str = "[WRITABLE]";

    #[test]
    fn decodes_writable_suffix_and_legacy_prefix() {
        let entries = vec![
            "/tmp/ro".to_string(),
            format!("/tmp/rw {WRITABLE}"),
            "[DIR WRITABLE] /tmp/legacy".to_string(),
            "  ".to_string(),
        ];
        let (folders, writable) = parse_folder_flags(&entries);
        assert_eq!(folders, vec!["/tmp/ro", "/tmp/rw", "/tmp/legacy"]);
        assert_eq!(
            writable.iter().cloned().collect::<Vec<String>>(),
            vec!["/tmp/legacy", "/tmp/rw"]
        );
    }

    #[test]
    fn read_only_entry_is_not_writable() {
        let entries = vec!["/tmp/a [READ_ONLY]".to_string()];
        let (folders, writable) = parse_folder_flags(&entries);
        assert_eq!(folders, vec!["/tmp/a"]);
        assert!(writable.is_empty());
    }

    #[test]
    fn encode_round_trips() {
        let entries = vec![
            "/tmp/ro".to_string(),
            format!("/tmp/rw {WRITABLE}"),
        ];
        let (folders, writable) = parse_folder_flags(&entries);
        assert_eq!(encode_folder_flags(&folders, &writable), entries);
    }

    #[test]
    fn folder_embeds_marks_access() {
        let embeds = folder_embeds(&[format!("/a {WRITABLE}"), "/b".to_string()]);
        assert_eq!(
            embeds,
            vec![
                FolderEmbed { folder: "/a".into(), writable: true },
                FolderEmbed { folder: "/b".into(), writable: false },
            ]
        );
    }

    #[test]
    fn reads_need_a_folder() {
        let caps = TeamCapabilities::default();
        let error = check(&caps, Capability::Read).unwrap_err();
        assert!(error.is_policy());
        assert!(error.to_string().contains("aucun dossier"));
    }

    #[test]
    fn writes_need_a_writable_folder() {
        let caps = TeamCapabilities::from_entries(&["/tmp/ro".to_string()], false, None, false);
        assert!(check(&caps, Capability::Read).is_ok());
        for capability in [Capability::Write, Capability::Delete, Capability::Mkdir] {
            let error = check(&caps, capability).unwrap_err();
            assert!(error.to_string().contains("Aucun dossier en écriture"), "{error}");
        }
    }

    #[test]
    fn writes_pass_with_a_writable_folder() {
        let caps = TeamCapabilities::from_entries(
            &[format!("/tmp/rw {WRITABLE}")],
            false,
            None,
            false,
        );
        assert!(check(&caps, Capability::Write).is_ok());
        assert!(check(&caps, Capability::Delete).is_ok());
        assert!(check(&caps, Capability::Mkdir).is_ok());
    }

    #[test]
    fn run_needs_the_team_toggle() {
        let caps = TeamCapabilities::from_entries(&["/tmp/ro".to_string()], false, None, false);
        let error = check(&caps, Capability::Run).unwrap_err();
        assert!(error.to_string().contains("désactivé"));
        let caps = TeamCapabilities::from_entries(&["/tmp/ro".to_string()], true, None, false);
        assert!(check(&caps, Capability::Run).is_ok());
    }

    #[test]
    fn machine_actions_need_an_assigned_machine() {
        let caps = TeamCapabilities::from_entries(&["/tmp/ro".to_string()], false, None, true);
        for capability in [Capability::VmRead, Capability::VmWrite, Capability::VmRun] {
            let error = check(&caps, capability).unwrap_err();
            assert!(error.to_string().contains("environnement virtuel"), "{error}");
        }
    }

    #[test]
    fn vm_run_needs_its_own_toggle() {
        let caps = TeamCapabilities::from_entries(
            &["/tmp/ro".to_string()],
            false,
            Some("vm-1".to_string()),
            false,
        );
        assert!(check(&caps, Capability::VmRead).is_ok());
        let error = check(&caps, Capability::VmRun).unwrap_err();
        assert!(error.to_string().contains("désactivées"), "{error}");
        let caps = TeamCapabilities::from_entries(
            &["/tmp/ro".to_string()],
            false,
            Some("vm-1".to_string()),
            true,
        );
        assert!(check(&caps, Capability::VmRun).is_ok());
    }

    #[test]
    fn global_capabilities_always_pass() {
        let caps = TeamCapabilities::default();
        for capability in [Capability::Web, Capability::Mcp, Capability::Skill] {
            assert!(check(&caps, capability).is_ok());
        }
    }

    #[test]
    fn workspace_context_lists_folders_and_markers() {
        let caps = TeamCapabilities::from_entries(
            &[format!("/tmp/rw {WRITABLE}"), "/tmp/ro".to_string()],
            true,
            None,
            false,
        );
        let listing = vec![
            FolderListing { folder: "/tmp/rw".into(), entries: vec!["a.txt".into()] },
            FolderListing { folder: "/tmp/ro".into(), entries: vec![] },
        ];
        let context = workspace_context(&caps, Some(&listing));
        assert!(context.contains("[écriture autorisée] /tmp/rw → a.txt"), "{context}");
        assert!(context.contains("[lecture seule] /tmp/ro → (vide)"), "{context}");
        assert!(context.contains("\"WRITE:"), "{context}");
        assert!(context.contains("\"RUN_WAIT:"), "{context}");
    }

    #[test]
    fn workspace_context_is_read_only_without_writable_folder() {
        let caps = TeamCapabilities::from_entries(&["/tmp/ro".to_string()], false, None, false);
        let context = workspace_context(&caps, Some(&[]));
        assert!(context.contains("lecture seule"), "{context}");
        assert!(!context.contains("\"WRITE:"), "{context}");
        assert!(!context.contains("\"RUN:"), "{context}");
    }

    #[test]
    fn workspace_context_is_empty_without_folders() {
        assert!(workspace_context(&TeamCapabilities::default(), Some(&[])).is_empty());
    }
}
