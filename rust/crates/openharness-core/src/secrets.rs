//! API key storage.
//!
//! The Electron release used `safeStorage` (OS keychain). The Rust port keeps
//! keys in a JSON file with owner-only permissions, which is weaker: on Linux
//! and macOS the file is `0600`, on Windows it relies on the user profile ACL.
//! A keychain backend (`keyring`) is the planned replacement; the trait below
//! keeps that swap local to this module.

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use crate::error::Result;

/// Where secrets live. Implemented by `FileSecretStore` for now.
///
/// `Send + Sync` keeps `&dyn SecretStore` usable inside the async commands of
/// the desktop shell (and inside the mobile engine): a future that borrows the
/// store is only `Send` when the store can be shared.
pub trait SecretStore: Send + Sync {
    fn set(&self, id: &str, secret: &str) -> Result<()>;
    fn get(&self, id: &str) -> Result<Option<String>>;
    fn remove(&self, id: &str) -> Result<()>;
}

/// JSON file holding `connection id -> secret`.
#[derive(Debug, Clone)]
pub struct FileSecretStore {
    path: PathBuf,
}

impl FileSecretStore {
    pub fn new(path: impl AsRef<Path>) -> Self {
        Self { path: path.as_ref().to_path_buf() }
    }

    fn load(&self) -> BTreeMap<String, String> {
        fs::read_to_string(&self.path)
            .ok()
            .and_then(|text| serde_json::from_str::<BTreeMap<String, String>>(&text).ok())
            .unwrap_or_default()
    }

    fn save(&self, secrets: &BTreeMap<String, String>) -> Result<()> {
        if let Some(parent) = self.path.parent() {
            fs::create_dir_all(parent)?;
        }
        fs::write(&self.path, serde_json::to_string_pretty(secrets)?)?;
        restrict_permissions(&self.path)?;
        Ok(())
    }
}

impl SecretStore for FileSecretStore {
    fn set(&self, id: &str, secret: &str) -> Result<()> {
        let mut secrets = self.load();
        secrets.insert(id.to_string(), secret.to_string());
        self.save(&secrets)
    }

    fn get(&self, id: &str) -> Result<Option<String>> {
        Ok(self.load().get(id).cloned())
    }

    fn remove(&self, id: &str) -> Result<()> {
        let mut secrets = self.load();
        if secrets.remove(id).is_some() {
            self.save(&secrets)?;
        }
        Ok(())
    }
}

#[cfg(unix)]
fn restrict_permissions(path: &Path) -> Result<()> {
    use std::os::unix::fs::PermissionsExt;
    let mut permissions = fs::metadata(path)?.permissions();
    permissions.set_mode(0o600);
    fs::set_permissions(path, permissions)?;
    Ok(())
}

#[cfg(not(unix))]
fn restrict_permissions(_path: &Path) -> Result<()> {
    // Windows inherits the user profile ACL; no extra call is needed here.
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_path(name: &str) -> PathBuf {
        let mut path = std::env::temp_dir();
        path.push(format!("openharness-{}-{}", name, std::process::id()));
        path.push("secrets.json");
        path
    }

    /// Compile-time guard: an async command borrows `&dyn SecretStore` across an
    /// await, which only compiles when the store is `Sync`.
    #[test]
    fn the_store_can_be_shared_across_threads() {
        fn assert_send_sync<T: ?Sized + Send + Sync>() {}
        assert_send_sync::<dyn SecretStore>();
    }

    #[test]
    fn round_trips_a_secret() {
        let path = temp_path("secrets-roundtrip");
        let store = FileSecretStore::new(&path);
        assert!(store.get("c1").unwrap().is_none());
        store.set("c1", "sk-test").unwrap();
        assert_eq!(store.get("c1").unwrap().as_deref(), Some("sk-test"));
        store.remove("c1").unwrap();
        assert!(store.get("c1").unwrap().is_none());
        let _ = fs::remove_dir_all(path.parent().unwrap());
    }

    #[cfg(unix)]
    #[test]
    fn file_is_owner_only() {
        use std::os::unix::fs::PermissionsExt;
        let path = temp_path("secrets-mode");
        let store = FileSecretStore::new(&path);
        store.set("c1", "sk-test").unwrap();
        let mode = fs::metadata(&path).unwrap().permissions().mode() & 0o777;
        assert_eq!(mode, 0o600);
        let _ = fs::remove_dir_all(path.parent().unwrap());
    }
}
