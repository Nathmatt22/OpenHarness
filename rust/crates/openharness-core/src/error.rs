//! One error type for the whole engine.
//!
//! Policy refusals are distinct from I/O failures: the agent gets the refusal
//! text back as a tool result instead of crashing the turn.

/// Result alias used across the crate.
pub type Result<T> = std::result::Result<T, Error>;

/// Every failure the engine can report.
#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("erreur d’E/S : {0}")]
    Io(#[from] std::io::Error),

    #[error("erreur de base de données : {0}")]
    Db(#[from] rusqlite::Error),

    #[error("erreur réseau : {0}")]
    Http(#[from] reqwest::Error),

    #[error("JSON invalide : {0}")]
    Json(#[from] serde_json::Error),

    /// A confinement or capability rule refused the action.
    #[error("{0}")]
    Policy(String),

    /// The provider answered with an error payload.
    #[error("{0}")]
    Provider(String),

    #[error("introuvable : {0}")]
    NotFound(String),

    #[error("{0}")]
    Invalid(String),
}

impl Error {
    /// Build a policy refusal.
    pub fn policy(message: impl Into<String>) -> Self {
        Self::Policy(message.into())
    }

    /// Build an invalid-input error.
    pub fn invalid(message: impl Into<String>) -> Self {
        Self::Invalid(message.into())
    }

    /// True when the failure is a policy refusal, not a bug.
    pub fn is_policy(&self) -> bool {
        matches!(self, Self::Policy(_))
    }
}
