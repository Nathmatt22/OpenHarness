//! Agent Skills (Anthropic "Agent Skills" / `SKILL.md`) and GPT/Codex skills.
//!
//! A skill is a folder carrying a `SKILL.md` with YAML frontmatter:
//!
//! ```text
//! ---
//! name: pdf-processor
//! description: Extracts text from PDF files. Use when…
//! ---
//!
//! (markdown instructions)
//! ```
//!
//! Sources scanned, in order: `~/.claude/skills`, `~/.codex/skills`,
//! `~/.openharness/skills`, then the project's `.claude/skills` and
//! `.openharness/skills`. Everything is read-only.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::error::{Error, Result};

/// Upper bound on the frontmatter block.
const MAX_FRONTMATTER: usize = 16 * 1024;
/// Upper bound on a skill body sent to the model.
pub const MAX_SKILL_BODY: usize = 48 * 1024;
/// Upper bound of skills surfaced in one intro.
pub const MAX_SKILLS: usize = 32;
/// Upper bound of scanned roots.
const MAX_ROOTS: usize = 12;
/// Upper bound of folders examined per root.
const MAX_ENTRIES: usize = 64;
/// Upper bound of bundled files listed per skill.
const MAX_FILES: usize = 24;

/// One discovered skill (camelCase for the UI).
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SkillMeta {
    /// `source/name`, unique across sources.
    pub id: String,
    /// Folder name (canonical id part).
    pub name: String,
    /// One-line description.
    pub description: String,
    /// claude | codex | openharness | project.
    pub source: String,
    /// Absolute folder path.
    pub folder: String,
    /// Files bundled next to `SKILL.md`.
    pub files: Vec<String>,
}

/// A skill with its markdown body.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SkillBody {
    pub id: String,
    pub name: String,
    pub description: String,
    pub source: String,
    pub folder: String,
    pub files: Vec<String>,
    pub body: String,
}

/// Parsed `SKILL.md`.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ParsedSkill {
    pub name: String,
    pub description: String,
    pub body: String,
}

/// One scanned root.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SkillRoot {
    pub source: String,
    pub dir: PathBuf,
}

/// One source path and whether it exists.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SkillSourcePath {
    pub source: String,
    pub dir: String,
    pub exists: bool,
}

/// Candidate skill roots, in scan order.
pub fn skill_roots(home: &Path, project: Option<&Path>) -> Vec<SkillRoot> {
    let mut roots = vec![
        SkillRoot { source: "claude".into(), dir: home.join(".claude").join("skills") },
        SkillRoot { source: "codex".into(), dir: home.join(".codex").join("skills") },
        SkillRoot { source: "openharness".into(), dir: home.join(".openharness").join("skills") },
    ];
    if let Some(project) = project {
        roots.push(SkillRoot { source: "project".into(), dir: project.join(".claude").join("skills") });
        roots.push(SkillRoot { source: "project".into(), dir: project.join(".openharness").join("skills") });
    }
    roots.truncate(MAX_ROOTS);
    roots
}

/// Parse a `SKILL.md`: YAML frontmatter plus markdown instructions.
pub fn parse_skill_markdown(raw: &str) -> ParsedSkill {
    let text = raw.trim_start_matches('\u{feff}');
    if let Some((front, body)) = split_frontmatter(text) {
        let mut fields: Vec<(String, String)> = Vec::new();
        for line in front.lines() {
            let line = line.trim();
            let Some((key, value)) = line.split_once(':') else { continue };
            let key = key.trim().to_lowercase();
            if key.is_empty()
                || !key.chars().next().map(|c| c.is_ascii_alphabetic()).unwrap_or(false)
                || !key.chars().all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
            {
                continue;
            }
            let mut value = value.trim().to_string();
            let quoted = value.len() >= 2
                && ((value.starts_with('"') && value.ends_with('"'))
                    || (value.starts_with('\'') && value.ends_with('\'')));
            if quoted {
                value = value[1..value.len() - 1].to_string();
            }
            // First occurrence wins, like the Electron parser.
            if !fields.iter().any(|(existing, _)| existing == &key) {
                fields.push((key, value));
            }
        }
        let get = |name: &str| {
            fields
                .iter()
                .find(|(key, _)| key == name)
                .map(|(_, value)| value.clone())
                .unwrap_or_default()
        };
        let description = {
            let value = get("description");
            if value.is_empty() { get("desc") } else { value }
        };
        return ParsedSkill { name: get("name"), description, body: body.trim().to_string() };
    }
    // No frontmatter: the first heading is the name, everything is the body.
    let name = text
        .lines()
        .find_map(|line| line.trim().strip_prefix("# ").map(|rest| rest.trim().to_string()))
        .unwrap_or_default();
    ParsedSkill { name, description: String::new(), body: text.trim().to_string() }
}

/// Split `---` frontmatter from the body, bounded in size.
fn split_frontmatter(text: &str) -> Option<(&str, &str)> {
    let mut offset = 0usize;
    let mut body_start: Option<usize> = None;
    for line in text.split_inclusive('\n') {
        let trimmed = line.trim_end_matches(|c| c == '\r' || c == '\n').trim();
        match body_start {
            None => {
                if trimmed != "---" {
                    return None;
                }
                body_start = Some(offset + line.len());
            }
            Some(_) => {
                if trimmed == "---" {
                    let front = &text[body_start.unwrap()..offset];
                    let body = text.get(offset + line.len()..).unwrap_or("");
                    return Some((front, body));
                }
            }
        }
        offset += line.len();
        // Only frontmatter is bounded: a long body is not an error.
        if body_start.is_some() && offset > MAX_FRONTMATTER {
            return None;
        }
    }
    None
}

/// Files bundled next to `SKILL.md` (bounded, SKILL.md excluded).
fn bundled_files(folder: &Path) -> Vec<String> {
    let Ok(entries) = std::fs::read_dir(folder) else { return Vec::new() };
    let mut names: Vec<String> = entries
        .flatten()
        .map(|entry| entry.file_name().to_string_lossy().to_string())
        .filter(|name| name != "SKILL.md" && !name.starts_with('.'))
        .collect();
    names.sort();
    names.truncate(MAX_FILES);
    names
}

/// Whether `candidate` stays inside `root` once symlinks are resolved.
fn inside(root: &Path, candidate: &Path) -> bool {
    let Ok(real_root) = root.canonicalize() else { return false };
    let Ok(real) = candidate.canonicalize() else { return false };
    real == real_root || real.starts_with(&real_root)
}

/// Scan one root and collect its skills (one folder = one skill).
fn scan_root(root: &SkillRoot) -> Vec<SkillMeta> {
    let Ok(entries) = std::fs::read_dir(&root.dir) else { return Vec::new() };
    let mut names: Vec<String> = entries
        .flatten()
        .map(|entry| entry.file_name().to_string_lossy().to_string())
        .collect();
    names.sort();
    let mut skills = Vec::new();
    for name in names.into_iter().take(MAX_ENTRIES) {
        let folder = root.dir.join(&name);
        if !folder.is_dir() || !inside(&root.dir, &folder) {
            continue;
        }
        let file = folder.join("SKILL.md");
        if !file.is_file() || !inside(&root.dir, &file) {
            continue;
        }
        let Ok(raw) = std::fs::read_to_string(&file) else { continue };
        let parsed = parse_skill_markdown(&raw);
        let name: String = name.trim().chars().take(64).collect();
        let description = {
            let from_front: String = parsed.description.chars().take(300).collect();
            if !from_front.is_empty() {
                from_front
            } else {
                parsed
                    .body
                    .lines()
                    .find(|line| !line.trim().is_empty())
                    .map(|line| line.trim().chars().take(200).collect())
                    .unwrap_or_default()
            }
        };
        skills.push(SkillMeta {
            id: format!("{}/{}", root.source, name),
            name,
            description,
            source: root.source.clone(),
            folder: folder.to_string_lossy().to_string(),
            files: bundled_files(&folder),
        });
    }
    skills
}

/// Scan every root and return the deduplicated catalog.
pub fn list_skills(home: &Path, project: Option<&Path>) -> Vec<SkillMeta> {
    let mut seen: Vec<String> = Vec::new();
    let mut all: Vec<SkillMeta> = Vec::new();
    for root in skill_roots(home, project) {
        for skill in scan_root(&root) {
            if seen.contains(&skill.id) {
                continue;
            }
            seen.push(skill.id.clone());
            all.push(skill);
            if all.len() >= MAX_SKILLS * 2 {
                return all;
            }
        }
    }
    all
}

/// Load one skill's full body by id (`source/name`) or bare name.
pub fn load_skill(home: &Path, id: &str, project: Option<&Path>) -> Result<SkillBody> {
    let skills = list_skills(home, project);
    let skill = skills
        .iter()
        .find(|skill| skill.id == id || skill.name == id)
        .ok_or_else(|| {
            Error::invalid(format!(
                "Skill « {id} » introuvable (sources : Claude, Codex, OpenHarness, projet)."
            ))
        })?;
    let file = PathBuf::from(&skill.folder).join("SKILL.md");
    let raw = std::fs::read_to_string(&file)
        .map_err(|_| Error::invalid(format!("Skill « {id} » illisible.")))?;
    let parsed = parse_skill_markdown(&raw);
    if parsed.body.len() > MAX_SKILL_BODY {
        return Err(Error::invalid(format!(
            "Skill « {id} » trop volumineux ({} Ko, max 48 Ko).",
            (parsed.body.len() as f64 / 1024.0).round()
        )));
    }
    Ok(SkillBody {
        id: skill.id.clone(),
        name: if parsed.name.is_empty() { skill.name.clone() } else { parsed.name },
        description: skill.description.clone(),
        source: skill.source.clone(),
        folder: skill.folder.clone(),
        files: skill.files.clone(),
        body: if parsed.body.is_empty() { raw } else { parsed.body },
    })
}

/// Compact catalog for the system prompt; empty when no skill exists.
pub fn skill_catalog_summary(skills: &[SkillMeta]) -> String {
    if skills.is_empty() {
        return String::new();
    }
    skills
        .iter()
        .take(MAX_SKILLS)
        .map(|skill| {
            if skill.description.is_empty() {
                format!("- {} ({})", skill.name, skill.source)
            } else {
                format!("- {} — {} ({})", skill.name, skill.description, skill.source)
            }
        })
        .collect::<Vec<String>>()
        .join("\n")
}

/// Default per-source folders, with existence, for the Settings hints.
pub fn source_paths(home: &Path) -> Vec<SkillSourcePath> {
    skill_roots(home, None)
        .into_iter()
        .map(|root| SkillSourcePath {
            source: root.source,
            exists: root.dir.is_dir(),
            dir: root.dir.to_string_lossy().to_string(),
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Temp(PathBuf);

    impl Temp {
        fn new(name: &str) -> Self {
            let nanos = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos();
            let mut path = std::env::temp_dir();
            path.push(format!("oh-skills-{name}-{}-{nanos}", std::process::id()));
            std::fs::create_dir_all(&path).unwrap();
            Self(path)
        }

        fn write(&self, relative: &str, content: &str) {
            let file = self.0.join(relative);
            std::fs::create_dir_all(file.parent().unwrap()).unwrap();
            std::fs::write(file, content).unwrap();
        }
    }

    impl Drop for Temp {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    fn fixture() -> (Temp, Temp) {
        let home = Temp::new("home");
        let project = Temp::new("project");
        home.write(
            ".claude/skills/pdf-tools/SKILL.md",
            "---\nname: pdf-tools\ndescription: Manipule des PDF.\n---\nCorps claude.",
        );
        home.write(".claude/skills/pdf-tools/helpers.py", "print(\"ok\")");
        home.write(
            ".codex/skills/web-research/SKILL.md",
            "---\nname: web-research\ndescription: Cherche sur le web.\n---\nCorps codex.",
        );
        home.write(".openharness/skills/drafting/SKILL.md", "# Rédaction\nCorps oh.");
        project.write(
            ".claude/skills/pdf-tools/SKILL.md",
            "---\nname: pdf-tools\ndescription: Doublon projet.\n---\nCorps projet.",
        );
        std::fs::create_dir_all(home.0.join(".claude/skills/vide")).unwrap();
        (home, project)
    }

    #[test]
    fn extracts_frontmatter_fields_and_body() {
        let parsed = parse_skill_markdown(
            "---\nname: pdf-processor\ndescription: \"Extraire le texte des PDF\"\n---\n\n# Étapes\n\n1. Ouvre le fichier.\n",
        );
        assert_eq!(parsed.name, "pdf-processor");
        assert_eq!(parsed.description, "Extraire le texte des PDF");
        assert!(parsed.body.contains("# Étapes"));
        assert!(!parsed.body.contains("---"));
    }

    #[test]
    fn falls_back_to_the_first_heading() {
        let parsed = parse_skill_markdown("# Revue de code\n\nRelis le diff.");
        assert_eq!(parsed.name, "Revue de code");
        assert!(parsed.body.contains("Relis le diff"));
        assert!(parsed.description.is_empty());
    }

    #[test]
    fn keeps_unquoted_values_verbatim() {
        let parsed = parse_skill_markdown(
            "---\nname: test\ndescription: Utilise quand l’utilisateur cite des PDFs, xlsx…\n---\nCORPS",
        );
        assert_eq!(parsed.description, "Utilise quand l’utilisateur cite des PDFs, xlsx…");
        assert_eq!(parsed.body, "CORPS");
    }

    #[test]
    fn tolerates_crlf_frontmatter() {
        let parsed = parse_skill_markdown("---\r\nname: win\r\ndescription: ok\r\n---\r\nCorps");
        assert_eq!(parsed.name, "win");
        assert_eq!(parsed.description, "ok");
        assert_eq!(parsed.body, "Corps");
    }

    #[test]
    fn scans_every_source_and_resolves_bare_names_in_order() {
        let (home, project) = fixture();
        let skills = list_skills(&home.0, Some(&project.0));
        let ids: Vec<&str> = skills.iter().map(|skill| skill.id.as_str()).collect();
        assert!(ids.contains(&"claude/pdf-tools"), "{ids:?}");
        assert!(ids.contains(&"codex/web-research"), "{ids:?}");
        assert!(ids.contains(&"openharness/drafting"), "{ids:?}");
        assert_eq!(ids.iter().filter(|id| id.ends_with("pdf-tools")).count(), 2);
        assert!(!ids.contains(&"claude/vide"));

        assert_eq!(load_skill(&home.0, "pdf-tools", Some(&project.0)).unwrap().source, "claude");
        let claude = skills.iter().find(|skill| skill.id == "claude/pdf-tools").unwrap();
        assert_eq!(claude.source, "claude");
        assert!(claude.files.contains(&"helpers.py".to_string()));
    }

    #[test]
    fn loads_full_body_by_name_or_id() {
        let (home, project) = fixture();
        let by_name = load_skill(&home.0, "web-research", Some(&project.0)).unwrap();
        assert_eq!(by_name.source, "codex");
        assert_eq!(by_name.body, "Corps codex.");
        let by_id = load_skill(&home.0, "claude/pdf-tools", Some(&project.0)).unwrap();
        assert_eq!(by_id.name, "pdf-tools");
        assert!(by_id.body.contains("Corps claude."));
    }

    #[test]
    fn refuses_unknown_skills() {
        let (home, project) = fixture();
        let error = load_skill(&home.0, "inexistante", Some(&project.0)).unwrap_err();
        assert!(error.to_string().contains("introuvable"), "{error}");
    }

    #[test]
    fn renders_the_prompt_catalog_and_source_paths() {
        let (home, project) = fixture();
        let summary = skill_catalog_summary(&list_skills(&home.0, Some(&project.0)));
        assert!(summary.contains("- pdf-tools — Manipule des PDF. (claude)"), "{summary}");
        assert!(summary.contains("- web-research — Cherche sur le web. (codex)"), "{summary}");

        let sources = source_paths(&home.0);
        for source in ["claude", "codex", "openharness"] {
            let entry = sources.iter().find(|entry| entry.source == source).unwrap();
            assert!(entry.exists, "{source} must exist");
        }
    }

    #[test]
    fn returns_nothing_for_an_empty_home() {
        let home = Temp::new("empty");
        assert!(list_skills(&home.0, None).is_empty());
        assert_eq!(skill_catalog_summary(&[]), "");
    }

    #[test]
    fn description_falls_back_to_the_first_body_line() {
        let home = Temp::new("fallback");
        home.write(".openharness/skills/sans-front/SKILL.md", "# Titre\nPremière ligne utile\nsuite");
        let skills = list_skills(&home.0, None);
        assert_eq!(skills.len(), 1);
        // Same fallback as the release: the first non-empty body line.
        assert_eq!(skills[0].description, "# Titre");
        assert_eq!(skills[0].name, "sans-front");
    }
}
