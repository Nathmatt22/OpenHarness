//! Optional real web-search API.
//!
//! Without a key the app keeps the free DuckDuckGo/Wikipedia fallback (see
//! `web.rs`). With a key the user picks one provider in Settings; the key lives
//! in the secret store and never in SQLite or the renderer.

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::db::Database;
use crate::error::{Error, Result};
use crate::secrets::SecretStore;

/// Settings key holding the selected provider id.
pub const PROVIDER_SETTING: &str = "web.searchProvider";
/// Secret store id holding the search API key.
pub const KEY_SECRET_ID: &str = "web.searchKey";
/// Results rendered per answer.
const MAX_HITS: usize = 8;
/// Query characters accepted.
const MAX_QUERY: usize = 400;
/// Default HTTP budget for one search call.
const SEARCH_TIMEOUT_MS: u64 = 20_000;

/// Supported search providers.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum SearchProvider {
    Brave,
    Tavily,
    Exa,
    Serper,
}

impl SearchProvider {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Brave => "brave",
            Self::Tavily => "tavily",
            Self::Exa => "exa",
            Self::Serper => "serper",
        }
    }

    /// Parse a provider id; `None` for unknown values.
    pub fn parse(value: &str) -> Option<Self> {
        match value.trim() {
            "brave" => Some(Self::Brave),
            "tavily" => Some(Self::Tavily),
            "exa" => Some(Self::Exa),
            "serper" => Some(Self::Serper),
            _ => None,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Brave => "Brave",
            Self::Tavily => "Tavily",
            Self::Exa => "Exa",
            Self::Serper => "Google (Serper)",
        }
    }

    pub fn endpoint(self) -> &'static str {
        match self {
            Self::Brave => "https://api.search.brave.com/res/v1/web/search",
            Self::Tavily => "https://api.tavily.com/search",
            Self::Exa => "https://api.exa.ai/search",
            Self::Serper => "https://google.serper.dev/search",
        }
    }
}

/// One provider entry shown in Settings (camelCase for the UI).
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchProviderInfo {
    pub id: String,
    pub label: String,
    pub endpoint: String,
    pub key_hint: String,
    pub docs: String,
}

/// The provider catalog, in display order.
pub fn search_providers() -> Vec<SearchProviderInfo> {
    vec![
        SearchProviderInfo {
            id: "brave".into(),
            label: "Brave Search".into(),
            endpoint: SearchProvider::Brave.endpoint().into(),
            key_hint: "Clé API Brave (X-Subscription-Token)".into(),
            docs: "https://api-dashboard.search.brave.com/".into(),
        },
        SearchProviderInfo {
            id: "tavily".into(),
            label: "Tavily".into(),
            endpoint: SearchProvider::Tavily.endpoint().into(),
            key_hint: "Clé API Tavily (tvly-…)".into(),
            docs: "https://app.tavily.com/".into(),
        },
        SearchProviderInfo {
            id: "exa".into(),
            label: "Exa".into(),
            endpoint: SearchProvider::Exa.endpoint().into(),
            key_hint: "Clé API Exa".into(),
            docs: "https://dashboard.exa.ai/".into(),
        },
        SearchProviderInfo {
            id: "serper".into(),
            label: "Serper (Google)".into(),
            endpoint: SearchProvider::Serper.endpoint().into(),
            key_hint: "Clé API Serper".into(),
            docs: "https://serper.dev/".into(),
        },
    ]
}

/// True when `value` is a known provider id.
pub fn is_search_provider(value: &str) -> bool {
    SearchProvider::parse(value).is_some()
}

/// One search hit.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SearchResult {
    pub title: String,
    pub url: String,
    pub snippet: String,
}

/// Configured provider plus its key.
#[derive(Debug, Clone)]
pub struct SearchApi {
    pub provider: SearchProvider,
    pub key: String,
}

/// Ready-to-send HTTP request, built without touching the network.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SearchRequest {
    pub method: &'static str,
    pub url: String,
    pub headers: Vec<(String, String)>,
    pub body: Option<Value>,
}

fn encode_query(value: &str) -> String {
    let mut out = String::new();
    for byte in value.as_bytes() {
        match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => out.push(*byte as char),
            b' ' => out.push_str("%20"),
            other => out.push_str(&format!("%{other:02X}")),
        }
    }
    out
}

fn clean(value: Option<&Value>, max: usize) -> String {
    let text = match value {
        Some(Value::String(text)) => text.clone(),
        Some(Value::Null) | None => String::new(),
        Some(other) => other.to_string(),
    };
    let collapsed = text.split_whitespace().collect::<Vec<&str>>().join(" ");
    collapsed.chars().take(max).collect()
}

/// Build the request of one provider. Pure: unit tests assert the shape.
pub fn build_request(provider: SearchProvider, api_key: &str, raw_query: &str) -> Result<SearchRequest> {
    let query: String = raw_query.trim().chars().take(MAX_QUERY).collect();
    if query.is_empty() {
        return Err(Error::invalid("Requête de recherche vide."));
    }
    if api_key.trim().is_empty() {
        return Err(Error::invalid("Aucune clé API de recherche configurée."));
    }
    let key = api_key.trim().to_string();
    Ok(match provider {
        SearchProvider::Brave => SearchRequest {
            method: "GET",
            url: format!("{}?q={}&count=8&text_decorations=false", provider.endpoint(), encode_query(&query)),
            headers: vec![
                ("accept".into(), "application/json".into()),
                ("x-subscription-token".into(), key),
            ],
            body: None,
        },
        SearchProvider::Tavily => SearchRequest {
            method: "POST",
            url: provider.endpoint().to_string(),
            headers: vec![("content-type".into(), "application/json".into())],
            body: Some(json!({ "api_key": key, "query": query, "max_results": 8, "include_answer": false })),
        },
        SearchProvider::Exa => SearchRequest {
            method: "POST",
            url: provider.endpoint().to_string(),
            headers: vec![
                ("content-type".into(), "application/json".into()),
                ("x-api-key".into(), key),
            ],
            body: Some(json!({
                "query": query,
                "numResults": 8,
                "type": "auto",
                "contents": { "text": { "maxCharacters": 500 } }
            })),
        },
        SearchProvider::Serper => SearchRequest {
            method: "POST",
            url: provider.endpoint().to_string(),
            headers: vec![
                ("content-type".into(), "application/json".into()),
                ("x-api-key".into(), key),
            ],
            body: Some(json!({ "q": query, "num": 8 })),
        },
    })
}

/// Extract the hits of one provider response.
pub fn parse_hits(provider: SearchProvider, body: &Value) -> Vec<SearchResult> {
    let items: Vec<&Value> = match provider {
        SearchProvider::Brave => body
            .pointer("/web/results")
            .and_then(Value::as_array)
            .map(|values| values.iter().collect())
            .unwrap_or_default(),
        SearchProvider::Serper => body
            .get("organic")
            .and_then(Value::as_array)
            .map(|values| values.iter().collect())
            .unwrap_or_default(),
        SearchProvider::Tavily | SearchProvider::Exa => body
            .get("results")
            .and_then(Value::as_array)
            .map(|values| values.iter().collect())
            .unwrap_or_default(),
    };
    items
        .into_iter()
        .map(|item| SearchResult {
            title: clean(item.get("title"), 200),
            url: clean(item.get("url").or_else(|| item.get("link")), 600),
            snippet: match provider {
                SearchProvider::Brave => clean(item.get("description"), 500),
                SearchProvider::Serper => clean(item.get("snippet"), 500),
                SearchProvider::Exa => clean(item.get("text").or_else(|| item.get("summary")), 500),
                SearchProvider::Tavily => clean(item.get("content"), 500),
            },
        })
        .collect()
}

/// Render hits as markdown-ish text for the model.
pub fn render(query: &str, provider: &str, hits: &[SearchResult]) -> String {
    if hits.is_empty() {
        return format!("Recherche « {query} » ({provider}) : aucun résultat.");
    }
    let mut lines = vec![format!("Recherche « {query} » via {provider} :")];
    for (index, hit) in hits.iter().take(MAX_HITS).enumerate() {
        let title = if hit.title.is_empty() { &hit.url } else { &hit.title };
        lines.push(format!("{}. {title}\n   {}\n   {}", index + 1, hit.url, hit.snippet));
    }
    lines.join("\n")
}

/// Run one search against the configured provider.
pub async fn search_with_provider(api: &SearchApi, raw_query: &str) -> Result<String> {
    let request = build_request(api.provider, &api.key, raw_query)?;
    let query: String = raw_query.trim().chars().take(MAX_QUERY).collect();
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_millis(SEARCH_TIMEOUT_MS))
        .build()?;
    let mut builder = match request.method {
        "POST" => client.post(&request.url),
        _ => client.get(&request.url),
    };
    for (name, value) in &request.headers {
        builder = builder.header(name, value);
    }
    if let Some(body) = &request.body {
        builder = builder.json(body);
    }
    let response = builder.send().await?;
    let status = response.status();
    if !status.is_success() {
        let detail = response.text().await.unwrap_or_default();
        let detail: String = detail.chars().take(300).collect();
        let suffix = if detail.is_empty() { String::new() } else { format!(" — {detail}") };
        return Err(Error::Provider(format!("API de recherche {}{suffix}", status.as_u16())));
    }
    let body: Value = response.json().await?;
    let hits = parse_hits(api.provider, &body);
    Ok(render(&query, api.provider.label(), &hits))
}

/// What Settings shows about the search configuration (camelCase for the UI).
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchConfigView {
    pub providers: Vec<SearchProviderInfo>,
    pub provider: Option<SearchProvider>,
    pub has_key: bool,
}

/// Read the stored provider and whether a key exists.
pub fn search_config(db: &Database, store: &dyn SecretStore) -> Result<SearchConfigView> {
    let provider = db
        .get_setting(PROVIDER_SETTING)?
        .as_deref()
        .and_then(SearchProvider::parse);
    let has_key = store
        .get(KEY_SECRET_ID)?
        .map(|key| !key.trim().is_empty())
        .unwrap_or(false);
    Ok(SearchConfigView { providers: search_providers(), provider, has_key })
}

/// Save the provider and (optionally) its key. `clear_key` removes the key.
pub fn save_search_config(
    db: &Database,
    store: &dyn SecretStore,
    provider: Option<SearchProvider>,
    api_key: Option<&str>,
    clear_key: bool,
) -> Result<SearchConfigView> {
    db.set_setting(PROVIDER_SETTING, provider.map(|value| value.as_str()).unwrap_or(""))?;
    if clear_key {
        store.remove(KEY_SECRET_ID)?;
    } else if let Some(key) = api_key {
        let key = key.trim();
        if key.is_empty() {
            store.remove(KEY_SECRET_ID)?;
        } else {
            store.set(KEY_SECRET_ID, key)?;
        }
    }
    search_config(db, store)
}

/// Run a probe search with the given provider/key, falling back to the stored key.
pub async fn test_search(
    db: &Database,
    store: &dyn SecretStore,
    provider: Option<SearchProvider>,
    api_key: Option<&str>,
) -> Result<String> {
    let stored = search_config(db, store)?;
    let provider = provider
        .or(stored.provider)
        .ok_or_else(|| Error::invalid("Choisissez un fournisseur de recherche."))?;
    let provided = api_key.map(str::trim).filter(|key| !key.is_empty()).map(str::to_string);
    let key = provided
        .or_else(|| store.get(KEY_SECRET_ID).ok().flatten())
        .filter(|key| !key.trim().is_empty())
        .ok_or_else(|| Error::invalid("Ajoutez une clé API de recherche."))?;
    search_with_provider(&SearchApi { provider, key }, "OpenHarness agent").await
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_secret_path(name: &str) -> std::path::PathBuf {
        let mut path = std::env::temp_dir();
        path.push(format!("oh-search-{name}-{}", std::process::id()));
        path.push("secrets.json");
        path
    }

    #[test]
    fn provider_catalog_is_stable() {
        let providers = search_providers();
        let ids: Vec<&str> = providers.iter().map(|info| info.id.as_str()).collect();
        assert_eq!(ids, vec!["brave", "tavily", "exa", "serper"]);
        assert!(is_search_provider("brave"));
        assert!(!is_search_provider("nope"));
        assert_eq!(SearchProvider::parse("serper"), Some(SearchProvider::Serper));
        assert_eq!(SearchProvider::parse("nope"), None);
    }

    #[test]
    fn brave_request_carries_the_subscription_token() {
        let request = build_request(SearchProvider::Brave, "secret", "open harness").unwrap();
        assert_eq!(request.method, "GET");
        assert!(request.url.contains("api.search.brave.com"), "{}", request.url);
        assert!(request.url.contains("q=open%20harness"), "{}", request.url);
        assert!(request.url.contains("count=8"));
        assert!(request
            .headers
            .iter()
            .any(|(name, value)| name == "x-subscription-token" && value == "secret"));
        assert!(request.body.is_none());
    }

    #[test]
    fn tavily_posts_key_and_query() {
        let request = build_request(SearchProvider::Tavily, "tvly-test", "question").unwrap();
        assert_eq!(request.method, "POST");
        assert_eq!(request.url, "https://api.tavily.com/search");
        let body = request.body.unwrap();
        assert_eq!(body["api_key"], "tvly-test");
        assert_eq!(body["query"], "question");
        assert_eq!(body["max_results"], 8);
    }

    #[test]
    fn exa_and_serper_use_the_api_key_header() {
        let exa = build_request(SearchProvider::Exa, "exa-key", "q").unwrap();
        assert!(exa.headers.iter().any(|(name, value)| name == "x-api-key" && value == "exa-key"));
        assert_eq!(exa.body.as_ref().unwrap()["numResults"], 8);
        assert_eq!(
            exa.body.as_ref().unwrap()["contents"]["text"]["maxCharacters"],
            500
        );

        let serper = build_request(SearchProvider::Serper, "s-key", "q").unwrap();
        assert_eq!(serper.url, "https://google.serper.dev/search");
        assert_eq!(serper.body.as_ref().unwrap()["q"], "q");
        assert_eq!(serper.body.as_ref().unwrap()["num"], 8);
    }

    #[test]
    fn requests_refuse_empty_input() {
        assert!(build_request(SearchProvider::Brave, "k", "   ").is_err());
        assert!(build_request(SearchProvider::Brave, "  ", "q").is_err());
    }

    #[test]
    fn parses_and_renders_each_provider() {
        let brave = json!({ "web": { "results": [
            { "title": "OpenHarness", "url": "https://example.org/oh", "description": "Un agent de code." }
        ]}});
        let hits = parse_hits(SearchProvider::Brave, &brave);
        assert_eq!(hits[0].title, "OpenHarness");
        let rendered = render("openharness", "Brave", &hits);
        assert!(rendered.contains("OpenHarness"));
        assert!(rendered.contains("https://example.org/oh"));
        assert!(rendered.contains("Un agent de code."));
        assert!(rendered.starts_with("Recherche « openharness » via Brave :"));

        let tavily = json!({ "results": [{ "title": "Résultat", "url": "https://example.org", "content": "extrait" }] });
        let hits = parse_hits(SearchProvider::Tavily, &tavily);
        assert_eq!(hits[0].snippet, "extrait");
        assert!(render("q", "Tavily", &hits).contains("Résultat"));

        let exa = json!({ "results": [{ "title": "T", "url": "https://e.org", "text": "texte" }] });
        assert_eq!(parse_hits(SearchProvider::Exa, &exa)[0].snippet, "texte");

        let serper = json!({ "organic": [{ "title": "S", "link": "https://s.org", "snippet": "snip" }] });
        let hits = parse_hits(SearchProvider::Serper, &serper);
        assert_eq!(hits[0].url, "https://s.org");
        assert_eq!(hits[0].snippet, "snip");
    }

    #[test]
    fn renders_the_empty_case_and_trims_snippets() {
        assert_eq!(render("q", "Exa", &[]), "Recherche « q » (Exa) : aucun résultat.");
        let long = "a".repeat(900);
        let body = json!({ "organic": [{ "title": " t ", "link": "https://s.org", "snippet": long }] });
        let hits = parse_hits(SearchProvider::Serper, &body);
        assert_eq!(hits[0].title, "t");
        assert_eq!(hits[0].snippet.chars().count(), 500);
    }

    #[test]
    fn config_round_trips_through_the_secret_store() {
        use crate::secrets::FileSecretStore;
        let db = Database::open_in_memory().unwrap();
        let path = temp_secret_path("config");
        let store = FileSecretStore::new(&path);

        let initial = search_config(&db, &store).unwrap();
        assert!(initial.provider.is_none());
        assert!(!initial.has_key);

        let saved = save_search_config(&db, &store, Some(SearchProvider::Tavily), Some("tvly-x"), false).unwrap();
        assert_eq!(saved.provider, Some(SearchProvider::Tavily));
        assert!(saved.has_key);
        assert_eq!(db.get_setting(PROVIDER_SETTING).unwrap().as_deref(), Some("tavily"));
        // The key never lands in SQLite.
        assert!(db.get_setting(KEY_SECRET_ID).unwrap().is_none());
        assert_eq!(store.get(KEY_SECRET_ID).unwrap().as_deref(), Some("tvly-x"));

        let cleared = save_search_config(&db, &store, None, None, true).unwrap();
        assert!(cleared.provider.is_none());
        assert!(!cleared.has_key);

        let _ = std::fs::remove_dir_all(path.parent().unwrap());
    }

    #[test]
    fn search_config_view_uses_camel_case() {
        let db = Database::open_in_memory().unwrap();
        let path = temp_secret_path("view");
        let store = crate::secrets::FileSecretStore::new(&path);
        let view = save_search_config(&db, &store, Some(SearchProvider::Brave), Some("k"), false).unwrap();
        let value = serde_json::to_value(&view).unwrap();
        assert_eq!(value["provider"], "brave");
        assert_eq!(value["hasKey"], true);
        assert_eq!(value["providers"][0]["keyHint"].as_str().is_some(), true);
        let _ = std::fs::remove_dir_all(path.parent().unwrap());
    }
}
