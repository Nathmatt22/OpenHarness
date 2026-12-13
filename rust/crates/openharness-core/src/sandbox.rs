//! Best-effort OS confinement for `run_command`.
//!
//! - Linux: bubblewrap (`--unshare-all --share-net`) with the project
//!   bind-mounted read/write and the rest of the filesystem read-only.
//! - macOS: `sandbox-exec` profile allowing writes only inside the project and
//!   the temp folders.
//! - Windows: no portable sandbox ships with the OS, so `auto` falls back to the
//!   normal shell and `strict` refuses to run.
//!
//! This is a practical confinement, not a hardened container: it constrains file
//! writes outside the project but keeps network access (builds need it).

use std::path::{Path, PathBuf};

use crate::error::{Error, Result};

/// How much confinement the user asked for.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SandboxMode {
    Off,
    Auto,
    Strict,
}

impl SandboxMode {
    /// Parse a stored setting; unknown values fall back to `Auto`.
    pub fn parse(value: &str) -> Self {
        match value.trim().to_lowercase().as_str() {
            "off" => Self::Off,
            "strict" => Self::Strict,
            _ => Self::Auto,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Off => "off",
            Self::Auto => "auto",
            Self::Strict => "strict",
        }
    }
}

/// Operating-system branch the plan is built for.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Platform {
    Linux,
    MacOs,
    Windows,
    Other,
}

impl Platform {
    pub fn current() -> Self {
        if cfg!(target_os = "linux") {
            Self::Linux
        } else if cfg!(target_os = "macos") {
            Self::MacOs
        } else if cfg!(target_os = "windows") {
            Self::Windows
        } else {
            Self::Other
        }
    }
}

/// How to launch one command.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RunPlan {
    /// Executable to spawn.
    pub file: String,
    pub args: Vec<String>,
    /// True when `file` must be run through the system shell.
    pub shell: bool,
    /// True when the OS confinement is applied.
    pub sandboxed: bool,
    /// Human note shown in the tool result when nothing confined the command.
    pub note: Option<String>,
}

const BWRAP_PATHS: &[&str] = &["/usr/bin/bwrap", "/bin/bwrap", "/usr/local/bin/bwrap"];
const SANDBOX_EXEC: &str = "/usr/bin/sandbox-exec";

/// First bubblewrap binary present on this machine.
pub fn find_bubblewrap() -> Option<PathBuf> {
    BWRAP_PATHS
        .iter()
        .map(PathBuf::from)
        .find(|candidate| candidate.is_file())
}

/// True when `sandbox-exec` exists (macOS only).
pub fn has_sandbox_exec() -> bool {
    Path::new(SANDBOX_EXEC).is_file()
}

fn bwrap_plan(command: &str, root: &Path, cwd: &Path, bwrap: &Path) -> RunPlan {
    let root = root.to_string_lossy().to_string();
    let cwd = cwd.to_string_lossy().to_string();
    RunPlan {
        file: bwrap.to_string_lossy().to_string(),
        args: vec![
            "--die-with-parent".into(),
            "--unshare-all".into(),
            "--share-net".into(),
            "--new-session".into(),
            "--ro-bind".into(),
            "/".into(),
            "/".into(),
            "--dev".into(),
            "/dev".into(),
            "--proc".into(),
            "/proc".into(),
            "--tmpfs".into(),
            "/tmp".into(),
            "--bind".into(),
            root.clone(),
            root,
            "--chdir".into(),
            cwd,
            "/bin/sh".into(),
            "-lc".into(),
            command.into(),
        ],
        shell: false,
        sandboxed: true,
        note: None,
    }
}

/// Quote one path for the macOS profile, like `JSON.stringify` does.
fn json_quote(value: &str) -> String {
    let mut out = String::with_capacity(value.len() + 2);
    out.push('"');
    for ch in value.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            other => out.push(other),
        }
    }
    out.push('"');
    out
}

fn mac_plan(command: &str, root: &Path, cwd: &Path) -> RunPlan {
    let root = root.to_string_lossy().to_string();
    let cwd = cwd.to_string_lossy().to_string();
    let profile = [
        "(version 1)".to_string(),
        "(allow default)".to_string(),
        "(deny file-write*)".to_string(),
        format!(
            "(allow file-write* (subpath {}) (subpath \"/private/tmp\") (subpath \"/private/var/folders\") (subpath \"/tmp\"))",
            json_quote(&root)
        ),
    ]
    .join("");
    RunPlan {
        file: SANDBOX_EXEC.to_string(),
        args: vec![
            "-p".into(),
            profile,
            "/bin/sh".into(),
            "-lc".into(),
            format!("cd {} && {command}", json_quote(&cwd)),
        ],
        shell: false,
        sandboxed: true,
        note: None,
    }
}

/// Plan how to launch one command, confined according to `mode`.
///
/// `bwrap` and `sandbox_exec` are injected so every branch can be tested on any
/// machine; pass `find_bubblewrap()` and `has_sandbox_exec()` in production.
pub fn plan_run(
    command: &str,
    root: &Path,
    cwd: &Path,
    mode: SandboxMode,
    platform: Platform,
    bwrap: Option<&Path>,
    sandbox_exec: bool,
) -> Result<RunPlan> {
    if mode == SandboxMode::Off {
        return Ok(RunPlan {
            file: command.to_string(),
            args: Vec::new(),
            shell: true,
            sandboxed: false,
            note: None,
        });
    }
    match platform {
        Platform::Linux => {
            if let Some(bwrap) = bwrap {
                return Ok(bwrap_plan(command, root, cwd, bwrap));
            }
            if mode == SandboxMode::Strict {
                return Err(Error::Policy(
                    "Bac à sable strict demandé mais bubblewrap est introuvable. Installez bwrap ou passez le réglage en « auto »."
                        .to_string(),
                ));
            }
            Ok(RunPlan {
                file: command.to_string(),
                args: Vec::new(),
                shell: true,
                sandboxed: false,
                note: Some("bubblewrap absent : commande lancée sans confinement.".to_string()),
            })
        }
        Platform::MacOs => {
            if sandbox_exec {
                return Ok(mac_plan(command, root, cwd));
            }
            if mode == SandboxMode::Strict {
                return Err(Error::Policy(
                    "sandbox-exec introuvable : impossible d’appliquer le bac à sable strict.".to_string(),
                ));
            }
            Ok(RunPlan {
                file: command.to_string(),
                args: Vec::new(),
                shell: true,
                sandboxed: false,
                note: Some("sandbox-exec absent : commande lancée sans confinement.".to_string()),
            })
        }
        Platform::Windows => {
            if mode == SandboxMode::Strict {
                return Err(Error::Policy(
                    "Le bac à sable strict n’est pas disponible sous Windows. Utilisez « auto » ou « off »."
                        .to_string(),
                ));
            }
            Ok(RunPlan {
                file: command.to_string(),
                args: Vec::new(),
                shell: true,
                sandboxed: false,
                note: Some("Windows : pas de bac à sable natif, commande lancée dans le shell.".to_string()),
            })
        }
        Platform::Other => Ok(RunPlan {
            file: command.to_string(),
            args: Vec::new(),
            shell: true,
            sandboxed: false,
            note: None,
        }),
    }
}

/// Plan with the real machine environment.
pub fn plan_current(command: &str, root: &Path, cwd: &Path, mode: SandboxMode) -> Result<RunPlan> {
    let platform = Platform::current();
    let bwrap = find_bubblewrap();
    let sandbox_exec = has_sandbox_exec();
    plan_run(command, root, cwd, mode, platform, bwrap.as_deref(), sandbox_exec)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn runs_normally_when_the_sandbox_is_off() {
        let plan = plan_run(
            "npm test",
            Path::new("/work/app"),
            Path::new("/work/app"),
            SandboxMode::Off,
            Platform::Linux,
            Some(Path::new("/usr/bin/bwrap")),
            false,
        )
        .unwrap();
        assert_eq!(plan.file, "npm test");
        assert!(plan.shell);
        assert!(!plan.sandboxed);
        assert!(plan.note.is_none());
    }

    #[test]
    fn confines_writes_with_bubblewrap_on_linux() {
        let plan = plan_run(
            "rm -rf build",
            Path::new("/work/app"),
            Path::new("/work/app/src"),
            SandboxMode::Auto,
            Platform::Linux,
            Some(Path::new("/usr/bin/bwrap")),
            false,
        )
        .unwrap();
        assert!(plan.sandboxed);
        assert_eq!(plan.file, "/usr/bin/bwrap");
        assert!(plan.args.contains(&"--bind".to_string()));
        assert!(plan.args.contains(&"/work/app".to_string()));
        assert!(plan.args.contains(&"--share-net".to_string()));
        assert_eq!(
            plan.args[plan.args.len() - 3..],
            ["/bin/sh".to_string(), "-lc".to_string(), "rm -rf build".to_string()]
        );
        assert!(!plan.shell);
    }

    #[test]
    fn falls_back_with_a_note_and_refuses_strict_without_bubblewrap() {
        let fallback = plan_run(
            "npm test",
            Path::new("/work/app"),
            Path::new("/work/app"),
            SandboxMode::Auto,
            Platform::Linux,
            None,
            false,
        )
        .unwrap();
        assert!(!fallback.sandboxed);
        assert!(fallback.shell);
        assert!(fallback.note.unwrap_or_default().to_lowercase().contains("bubblewrap absent"));

        let strict = plan_run(
            "npm test",
            Path::new("/work/app"),
            Path::new("/work/app"),
            SandboxMode::Strict,
            Platform::Linux,
            None,
            false,
        );
        assert!(strict.is_err());
        assert!(strict.unwrap_err().to_string().contains("strict"));
    }

    #[test]
    fn refuses_strict_on_windows() {
        let refused = plan_run(
            "dir",
            Path::new("C:\\app"),
            Path::new("C:\\app"),
            SandboxMode::Strict,
            Platform::Windows,
            None,
            false,
        );
        assert!(refused.is_err());
        assert!(refused.unwrap_err().to_string().contains("Windows"));

        let auto = plan_run(
            "dir",
            Path::new("C:\\app"),
            Path::new("C:\\app"),
            SandboxMode::Auto,
            Platform::Windows,
            None,
            false,
        )
        .unwrap();
        assert!(!auto.sandboxed);
        assert!(auto.note.unwrap_or_default().contains("Windows"));
    }

    #[test]
    fn uses_a_profile_on_macos() {
        let plan = plan_run(
            "npm test",
            Path::new("/work/app"),
            Path::new("/work/app"),
            SandboxMode::Auto,
            Platform::MacOs,
            None,
            true,
        )
        .unwrap();
        assert!(plan.sandboxed);
        assert_eq!(plan.file, SANDBOX_EXEC);
        assert_eq!(plan.args[0], "-p");
        assert!(plan.args[1].contains("/work/app"));
        assert!(plan.args[1].contains("(deny file-write*)"));
        assert!(plan.args.last().unwrap().contains("cd \"/work/app\" && npm test"));
    }

    #[test]
    fn macos_without_sandbox_exec_notes_or_refuses() {
        let fallback = plan_run(
            "npm test",
            Path::new("/work/app"),
            Path::new("/work/app"),
            SandboxMode::Auto,
            Platform::MacOs,
            None,
            false,
        )
        .unwrap();
        assert!(!fallback.sandboxed);
        assert!(fallback.note.unwrap_or_default().contains("sandbox-exec absent"));

        let strict = plan_run(
            "npm test",
            Path::new("/work/app"),
            Path::new("/work/app"),
            SandboxMode::Strict,
            Platform::MacOs,
            None,
            false,
        );
        assert!(strict.is_err());
    }

    #[test]
    fn unknown_platform_runs_plainly() {
        let plan = plan_run(
            "make",
            Path::new("/work/app"),
            Path::new("/work/app"),
            SandboxMode::Strict,
            Platform::Other,
            None,
            false,
        )
        .unwrap();
        assert!(!plan.sandboxed);
        assert!(plan.shell);
    }

    #[test]
    fn mode_round_trips() {
        assert_eq!(SandboxMode::parse("off"), SandboxMode::Off);
        assert_eq!(SandboxMode::parse("STRICT"), SandboxMode::Strict);
        assert_eq!(SandboxMode::parse("nonsense"), SandboxMode::Auto);
        assert_eq!(SandboxMode::Auto.as_str(), "auto");
    }

    #[test]
    fn the_current_plan_matches_the_host() {
        // Never runs anything: only checks the plan is buildable here.
        let plan = plan_current("true", Path::new("."), Path::new("."), SandboxMode::Auto);
        assert!(plan.is_ok() || plan.unwrap_err().is_policy());
    }
}
