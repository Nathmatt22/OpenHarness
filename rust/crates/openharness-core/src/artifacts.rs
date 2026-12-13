//! Artifacts — HTML/SVG blocks an assistant answer can carry and the user can
//! open, edit and export.
//!
//! The answer stays plain Markdown in SQLite: an edited artifact is persisted
//! by rewriting its one fence (`replace_artifact_code`). Parsing lives here so
//! both the UI and the main process use the same rules.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::error::{Error, Result};
use crate::models::now_iso;

/// Language of an artifact fence.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ArtifactLanguage {
    Html,
    Svg,
}

impl ArtifactLanguage {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Html => "html",
            Self::Svg => "svg",
        }
    }

    fn from_fence(lang: &str) -> Option<Self> {
        match lang {
            "html" | "htm" => Some(Self::Html),
            "svg" => Some(Self::Svg),
            _ => None,
        }
    }
}

/// One piece of an assistant message: prose or an artifact card.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "lowercase")]
pub enum MessagePart {
    Text {
        value: String,
    },
    Artifact {
        /// Stable per message: `"<idPrefix>:<index>"`.
        id: String,
        /// 1-based rank of the artifact block inside its message (for edits).
        index: usize,
        lang: ArtifactLanguage,
        /// Title found in the document, or an empty string.
        title: String,
        code: String,
        /// Still streaming (unterminated fence): the card shows, preview is off.
        open: bool,
    },
}

impl MessagePart {
    /// Language of the part, `None` for plain text.
    pub fn language(&self) -> Option<ArtifactLanguage> {
        match self {
            Self::Text { .. } => None,
            Self::Artifact { lang, .. } => Some(*lang),
        }
    }

    /// Artifact code, `None` for plain text.
    pub fn code(&self) -> Option<&str> {
        match self {
            Self::Text { .. } => None,
            Self::Artifact { code, .. } => Some(code),
        }
    }
}

/// Language of a fence line; `Some("")` for a bare ``` fence, `None` when the
/// line is not a fence.
fn fence_lang(line: &str) -> Option<String> {
    let trimmed = line.trim();
    let rest = trimmed.strip_prefix("```")?;
    if rest.contains('`') || rest.chars().any(char::is_whitespace) {
        return None;
    }
    Some(rest.to_lowercase())
}

/// A closing fence is a bare ``` line (surrounding whitespace allowed).
fn is_closing_fence(line: &str) -> bool {
    match line.trim().strip_prefix("```") {
        Some(rest) => rest.trim().is_empty(),
        None => false,
    }
}

fn normalize_newlines(source: &str) -> String {
    source.replace("\r\n", "\n").replace('\r', "\n")
}

/// Strip markup for a readable title and cap it at 80 characters.
fn strip_markup(value: &str) -> String {
    let tags = Regex::new(r"<[^>]*>").expect("valid tag pattern");
    let entities = Regex::new(r"(?i)&[a-z#0-9]+;").expect("valid entity pattern");
    let spaces = Regex::new(r"\s+").expect("valid space pattern");
    let text = tags.replace_all(value, " ");
    let text = entities.replace_all(&text, " ");
    let text = spaces.replace_all(&text, " ");
    text.trim().chars().take(80).collect()
}

/// Readable title from the document: `<!-- title: … -->`, `<title>` or `<h1>`.
pub fn artifact_title(code: &str) -> String {
    let comment = Regex::new(r"(?is)<!--\s*(?:title|titre)\s*:\s*(.*?)\s*-->").expect("valid comment pattern");
    if let Some(captures) = comment.captures(code) {
        return strip_markup(captures.get(1).map(|value| value.as_str()).unwrap_or_default());
    }
    let title = Regex::new(r"(?is)<title[^>]*>(.*?)</title>").expect("valid title pattern");
    if let Some(captures) = title.captures(code) {
        return strip_markup(captures.get(1).map(|value| value.as_str()).unwrap_or_default());
    }
    let heading = Regex::new(r"(?is)<h1[^>]*>(.*?)</h1>").expect("valid heading pattern");
    if let Some(captures) = heading.captures(code) {
        return strip_markup(captures.get(1).map(|value| value.as_str()).unwrap_or_default());
    }
    String::new()
}

fn flush_text(buffer: &mut Vec<String>, parts: &mut Vec<MessagePart>) {
    if buffer.is_empty() {
        return;
    }
    let value = buffer
        .join("\n")
        .trim_matches('\n')
        .to_string();
    buffer.clear();
    if !value.trim().is_empty() {
        parts.push(MessagePart::Text { value });
    }
}

/// Split an answer into text and artifact parts.
///
/// Everything outside artifact fences is returned verbatim, so the Markdown
/// renderer behaves as before; `js`/`python` fences stay text.
pub fn extract_artifacts(source: &str, id_prefix: &str) -> Vec<MessagePart> {
    let text = normalize_newlines(source);
    let lines: Vec<&str> = text.split('\n').collect();
    let mut parts: Vec<MessagePart> = Vec::new();
    let mut buffer: Vec<String> = Vec::new();
    let mut count = 0usize;
    let mut index = 0usize;

    while index < lines.len() {
        let Some(lang) = fence_lang(lines[index]) else {
            buffer.push(lines[index].to_string());
            index += 1;
            continue;
        };
        // Find the closing fence; a streamed answer may not have written it yet.
        let mut end = index + 1;
        while end < lines.len() && !is_closing_fence(lines[end]) {
            end += 1;
        }
        let closed = end < lines.len();
        let body = lines[index + 1..end.min(lines.len())].join("\n");

        if let Some(language) = ArtifactLanguage::from_fence(&lang) {
            flush_text(&mut buffer, &mut parts);
            count += 1;
            parts.push(MessagePart::Artifact {
                id: format!("{id_prefix}:{count}"),
                index: count,
                lang: language,
                title: artifact_title(&body),
                code: body,
                open: !closed,
            });
            index = if closed { end + 1 } else { end };
            continue;
        }

        // Not an artifact: keep the whole fence (markers included) as text.
        let last = if closed { end } else { lines.len().saturating_sub(1) };
        for cursor in index..=last {
            buffer.push(lines[cursor].to_string());
        }
        index = if closed { end + 1 } else { end };
    }
    flush_text(&mut buffer, &mut parts);
    parts
}

/// Replace the body of the `index`-th artifact fence (1-based).
///
/// Returns `None` when the message holds no such artifact, so the caller can
/// refuse the save instead of corrupting the answer.
pub fn replace_artifact_code(source: &str, index: usize, code: &str) -> Option<String> {
    if index < 1 {
        return None;
    }
    let text = normalize_newlines(source);
    let lines: Vec<&str> = text.split('\n').collect();
    let mut count = 0usize;
    let mut cursor = 0usize;
    while cursor < lines.len() {
        let Some(lang) = fence_lang(lines[cursor]) else {
            cursor += 1;
            continue;
        };
        let mut end = cursor + 1;
        while end < lines.len() && !is_closing_fence(lines[end]) {
            end += 1;
        }
        let closed = end < lines.len();
        if ArtifactLanguage::from_fence(&lang).is_some() {
            count += 1;
            if count == index {
                let mut out: Vec<String> = lines[..=cursor].iter().map(|line| line.to_string()).collect();
                out.push(code.to_string());
                if closed {
                    out.extend(lines[end..].iter().map(|line| line.to_string()));
                } else {
                    out.push("```".to_string());
                    out.extend(lines[end..].iter().map(|line| line.to_string()));
                }
                return Some(out.join("\n"));
            }
        }
        cursor = if closed { end + 1 } else { end };
    }
    None
}

/// Document handed to the sandboxed preview (SVG gets a minimal host page).
pub fn artifact_document(lang: ArtifactLanguage, code: &str) -> String {
    match lang {
        ArtifactLanguage::Html => code.to_string(),
        ArtifactLanguage::Svg => format!(
            "<!doctype html><html><head><meta charset=\"utf-8\">\
<style>html,body{{margin:0;height:100%;display:grid;place-items:center;background:#fff}}\
svg{{max-width:100%;max-height:100%}}</style></head><body>{code}</body></html>"
        ),
    }
}

/// File name for the export and \"open in browser\" actions.
pub fn artifact_file_name(title: &str, lang: ArtifactLanguage) -> String {
    let slug: String = title
        .to_lowercase()
        .chars()
        .map(|ch| if ch.is_ascii_lowercase() || ch.is_ascii_digit() { ch } else { '-' })
        .collect();
    let trimmed = slug.trim_matches('-');
    let base: String = if trimmed.is_empty() { "artifact".to_string() } else { trimmed.chars().take(48).collect() };
    format!("{base}.{}", lang.as_str())
}

/// Refuse a document that would run code outside the sandboxed preview.
///
/// The preview iframe is already sandboxed; this is the second line of defence
/// so an exported file cannot silently phone home either.
pub fn validate_document(code: &str) -> Result<()> {
    if code.trim().is_empty() {
        return Err(Error::Policy("Artefact vide.".to_string()));
    }
    let lower = code.to_lowercase();
    if lower.contains("javascript:") {
        return Err(Error::Policy(
            "Script dangereux refusé dans l’artefact (javascript:).".to_string(),
        ));
    }
    if lower.contains("<object") || lower.contains("<embed") {
        return Err(Error::Policy(
            "Contenu actif refusé dans l’artefact (object/embed).".to_string(),
        ));
    }
    if let Some(position) = lower.find("<script") {
        let header = &lower[position..lower.len().min(position + 400)];
        if header.contains("src=") {
            return Err(Error::Policy(
                "Script distant refusé dans l’artefact.".to_string(),
            ));
        }
    }
    Ok(())
}

/// One stored artifact.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StoredArtifact {
    pub id: String,
    pub lang: ArtifactLanguage,
    pub title: String,
    pub code: String,
    pub created_at: String,
}

/// Bounded in-memory store for opened artifacts.
///
/// Artifacts belong to a message in SQLite; this store only keeps the ones the
/// user opened, so a long session cannot grow without limit.
#[derive(Debug)]
pub struct ArtifactStore {
    items: BTreeMap<String, StoredArtifact>,
    max_items: usize,
    max_bytes: usize,
}

impl Default for ArtifactStore {
    fn default() -> Self {
        Self::new()
    }
}

impl ArtifactStore {
    pub const DEFAULT_MAX_ITEMS: usize = 64;
    pub const DEFAULT_MAX_BYTES: usize = 512 * 1024;

    pub fn new() -> Self {
        Self::with_limits(Self::DEFAULT_MAX_ITEMS, Self::DEFAULT_MAX_BYTES)
    }

    pub fn with_limits(max_items: usize, max_bytes: usize) -> Self {
        Self { items: BTreeMap::new(), max_items, max_bytes }
    }

    /// Register an artifact parsed from a message.
    pub fn insert(&mut self, id: &str, lang: ArtifactLanguage, title: &str, code: &str) -> Result<()> {
        validate_document(code)?;
        if code.len() > self.max_bytes {
            return Err(Error::Policy(format!(
                "Artefact trop volumineux ({} octets, max {}).",
                code.len(),
                self.max_bytes
            )));
        }
        if !self.items.contains_key(id) && self.items.len() >= self.max_items {
            return Err(Error::Policy(format!(
                "Trop d’artefacts ouverts ({} max).",
                self.max_items
            )));
        }
        self.items.insert(
            id.to_string(),
            StoredArtifact {
                id: id.to_string(),
                lang,
                title: title.to_string(),
                code: code.to_string(),
                created_at: now_iso(),
            },
        );
        Ok(())
    }

    /// Store one artifact part.
    pub fn insert_part(&mut self, part: &MessagePart) -> Result<()> {
        match part {
            MessagePart::Artifact { id, lang, title, code, .. } => {
                self.insert(id, *lang, title, code)
            }
            MessagePart::Text { .. } => Err(Error::invalid("Ce n’est pas un artefact.")),
        }
    }

    /// Preview document of one artifact.
    pub fn open(&self, id: &str) -> Result<String> {
        let artifact = self
            .items
            .get(id)
            .ok_or_else(|| Error::NotFound(format!("artefact {id}")))?;
        validate_document(&artifact.code)?;
        Ok(artifact_document(artifact.lang, &artifact.code))
    }

    /// Replace the code of an opened artifact.
    pub fn save(&mut self, id: &str, code: &str) -> Result<()> {
        validate_document(code)?;
        if code.len() > self.max_bytes {
            return Err(Error::Policy("Artefact trop volumineux.".to_string()));
        }
        let artifact = self
            .items
            .get_mut(id)
            .ok_or_else(|| Error::NotFound(format!("artefact {id}")))?;
        artifact.code = code.to_string();
        artifact.title = artifact_title(code);
        Ok(())
    }

    /// Opened artifacts, oldest id first.
    pub fn list(&self) -> Vec<&StoredArtifact> {
        self.items.values().collect()
    }

    /// Remove one artifact.
    pub fn remove(&mut self, id: &str) -> bool {
        self.items.remove(id).is_some()
    }

    /// Number of opened artifacts.
    pub fn len(&self) -> usize {
        self.items.len()
    }

    pub fn is_empty(&self) -> bool {
        self.items.is_empty()
    }

    /// Write one artifact into `directory`, confined to it.
    pub fn export(&self, id: &str, directory: &Path) -> Result<PathBuf> {
        let artifact = self
            .items
            .get(id)
            .ok_or_else(|| Error::NotFound(format!("artefact {id}")))?;
        validate_document(&artifact.code)?;
        let root = directory.canonicalize().map_err(|_| {
            Error::Policy(format!("Dossier d’export introuvable : {}", directory.display()))
        })?;
        if !root.is_dir() {
            return Err(Error::Policy("L’export doit viser un dossier.".to_string()));
        }
        let name = artifact_file_name(&artifact.title, artifact.lang);
        let target = root.join(&name);
        // The name is already a slug, but the confinement is checked anyway.
        if target.parent().and_then(|parent| parent.canonicalize().ok()) != Some(root.clone()) {
            return Err(Error::Policy("Chemin d’export hors du dossier.".to_string()));
        }
        std::fs::write(&target, &artifact.code)?;
        Ok(target)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splits_prose_and_an_html_fence() {
        let parts = extract_artifacts(
            "Voici la page :\n\n```html\n<h1>Bonjour</h1>\n```\n\nDites-moi.",
            "m1",
        );
        assert_eq!(parts.len(), 3);
        assert!(matches!(parts[0], MessagePart::Text { .. }));
        let MessagePart::Artifact { id, index, lang, title, code, open } = &parts[1] else {
            panic!("expected an artifact");
        };
        assert_eq!(id, "m1:1");
        assert_eq!(*index, 1);
        assert_eq!(*lang, ArtifactLanguage::Html);
        assert_eq!(code, "<h1>Bonjour</h1>");
        assert!(!open);
        assert_eq!(title, "Bonjour");
        assert!(matches!(parts[2], MessagePart::Text { .. }));
    }

    #[test]
    fn keeps_non_artifact_fences_as_text() {
        let parts = extract_artifacts("```js\nconst x = 1;\n```\n", "p");
        assert_eq!(parts.len(), 1);
        let MessagePart::Text { value } = &parts[0] else { panic!("expected text") };
        assert!(value.contains("```js"));
    }

    #[test]
    fn does_not_mistake_a_fence_inside_a_code_block() {
        let parts = extract_artifacts("```js\nconst sample = \"```html\";\n```\n", "p");
        assert!(parts.iter().all(|part| matches!(part, MessagePart::Text { .. })));
    }

    #[test]
    fn marks_an_unterminated_fence_as_open() {
        let parts = extract_artifacts("```html\n<div>en cours", "s");
        assert_eq!(parts.len(), 1);
        let MessagePart::Artifact { open, code, .. } = &parts[0] else { panic!("expected artifact") };
        assert!(*open);
        assert_eq!(code, "<div>en cours");
    }

    #[test]
    fn accepts_svg_and_numbers_the_ids() {
        let parts = extract_artifacts(
            "```SVG\n<svg></svg>\n```\n\n```html\n<b>deux</b>\n```\n",
            "x",
        );
        let artifacts: Vec<&MessagePart> = parts
            .iter()
            .filter(|part| matches!(part, MessagePart::Artifact { .. }))
            .collect();
        assert_eq!(artifacts.len(), 2);
        let MessagePart::Artifact { lang, id, .. } = artifacts[0] else { panic!() };
        assert_eq!(*lang, ArtifactLanguage::Svg);
        assert_eq!(id, "x:1");
        let MessagePart::Artifact { id, .. } = artifacts[1] else { panic!() };
        assert_eq!(id, "x:2");
    }

    #[test]
    fn returns_text_when_there_is_no_artifact() {
        let parts = extract_artifacts("Bonjour **tout le monde**.", "artifact");
        assert_eq!(
            parts,
            vec![MessagePart::Text { value: "Bonjour **tout le monde**.".into() }]
        );
    }

    #[test]
    fn replaces_only_the_requested_artifact() {
        let answer = [
            "Deux pages :",
            "```html",
            "<h1>Une</h1>",
            "```",
            "```js",
            "const x = 1;",
            "```",
            "```html",
            "<h1>Deux</h1>",
            "```",
        ]
        .join("\n");
        let next = replace_artifact_code(&answer, 2, "<h1>Deux bis</h1>").unwrap();
        assert!(next.contains("<h1>Une</h1>"));
        assert!(next.contains("<h1>Deux bis</h1>"));
        assert!(!next.contains("<h1>Deux</h1>\n```"));
        assert!(next.contains("const x = 1;"));
        assert_eq!(extract_artifacts(&next, "e").len(), 4);
    }

    #[test]
    fn closes_a_fence_that_was_open() {
        let next = replace_artifact_code("```html\n<div>", 1, "<div>fini</div>").unwrap();
        assert_eq!(next, "```html\n<div>fini</div>\n```");
    }

    #[test]
    fn refuses_an_unknown_artifact_index() {
        let answer = "```html\n<p>x</p>\n```";
        assert!(replace_artifact_code(answer, 9, "<p>x</p>").is_none());
        assert!(replace_artifact_code(answer, 0, "<p>x</p>").is_none());
        assert!(replace_artifact_code("aucun bloc", 1, "<p>x</p>").is_none());
    }

    #[test]
    fn reads_a_title_from_comment_title_or_h1() {
        assert_eq!(artifact_title("<!-- title: Carte météo --><div></div>"), "Carte météo");
        assert_eq!(
            artifact_title("<html><head><title>  Calculatrice </title></head></html>"),
            "Calculatrice"
        );
        assert_eq!(artifact_title("<body><h1>Tableau <em>de bord</em></h1></body>"), "Tableau de bord");
        assert_eq!(artifact_title("<div></div>"), "");
    }

    #[test]
    fn wraps_svg_and_names_the_download() {
        let svg = artifact_document(ArtifactLanguage::Svg, "<svg></svg>");
        assert!(svg.contains("<svg></svg>"));
        assert!(svg.contains("<!doctype html>"));
        assert_eq!(artifact_file_name("Mon logo", ArtifactLanguage::Svg), "mon-logo.svg");
        assert_eq!(artifact_document(ArtifactLanguage::Html, "<p>x</p>"), "<p>x</p>");
        assert_eq!(artifact_file_name("", ArtifactLanguage::Html), "artifact.html");
    }

    #[test]
    fn refuses_active_content() {
        assert!(validate_document("<h1>ok</h1>").is_ok());
        assert!(validate_document("   ").is_err());
        assert!(validate_document("<a href=\"javascript:alert(1)\">x</a>").is_err());
        assert!(validate_document("<script src=\"https://evil.example/x.js\"></script>").is_err());
        assert!(validate_document("<object data=\"x.swf\"></object>").is_err());
        // Inline script is allowed: the preview is sandboxed.
        assert!(validate_document("<script>console.log(1)</script>").is_ok());
    }

    #[test]
    fn store_is_bounded_and_exports_inside_a_directory() {
        let mut store = ArtifactStore::with_limits(2, 1024);
        store.insert("a:1", ArtifactLanguage::Html, "Une", "<h1>Une</h1>").unwrap();
        store.insert("a:2", ArtifactLanguage::Svg, "Deux", "<svg></svg>").unwrap();
        assert_eq!(store.len(), 2);
        assert!(store.insert("a:3", ArtifactLanguage::Html, "Trois", "<p>3</p>").is_err());
        assert!(store.open("a:1").unwrap().contains("<h1>Une</h1>"));
        assert!(store.open("nope").is_err());

        store.save("a:1", "<h1>Une bis</h1>").unwrap();
        assert!(store.open("a:1").unwrap().contains("Une bis"));

        let dir = std::env::temp_dir().join(format!("oh-artifacts-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = store.export("a:1", &dir).unwrap();
        assert_eq!(path.file_name().unwrap(), "une-bis.html");
        assert!(std::fs::read_to_string(&path).unwrap().contains("Une bis"));
        let svg = store.export("a:2", &dir).unwrap();
        assert_eq!(svg.file_name().unwrap(), "deux.svg");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn parts_serialize_with_a_type_tag() {
        let value = serde_json::to_value(MessagePart::Artifact {
            id: "m:1".into(),
            index: 1,
            lang: ArtifactLanguage::Svg,
            title: "Logo".into(),
            code: "<svg></svg>".into(),
            open: false,
        })
        .unwrap();
        assert_eq!(value["type"], "artifact");
        assert_eq!(value["lang"], "svg");
        assert_eq!(value["id"], "m:1");

        let text = serde_json::to_value(MessagePart::Text { value: "salut".into() }).unwrap();
        assert_eq!(text["type"], "text");
        assert_eq!(text["value"], "salut");
    }
}
