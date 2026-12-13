//! Desktop update metadata and installer download.
//!
//! The rules mirror the Android updater: the latest GitHub release of this
//! repository is compared with the running version and the installer matching
//! the platform and architecture is chosen. Installing the downloaded file is a
//! shell/OS action and stays in the Tauri layer.

use std::path::{Path, PathBuf};

use futures_util::StreamExt;
use serde::{Deserialize, Serialize};
use tokio::io::AsyncWriteExt;

use crate::error::{Error, Result};

/// Latest published release of this repository (same source as Android).
pub const RELEASES_URL: &str =
    "https://api.github.com/repos/Nathmatt22/OpenHarness/releases/latest";

/// Hard cap on one installer download (1 GiB).
pub const MAX_DOWNLOAD_BYTES: u64 = 1024 * 1024 * 1024;

/// One asset of a GitHub release.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct ReleaseAsset {
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub browser_download_url: Option<String>,
    #[serde(default)]
    pub size: Option<u64>,
}

/// The release payload GitHub returns.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct GithubRelease {
    #[serde(default)]
    pub tag_name: Option<String>,
    #[serde(default)]
    pub body: Option<String>,
    #[serde(default)]
    pub assets: Vec<ReleaseAsset>,
}

/// Update offered to the user.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateInfo {
    pub version: String,
    pub notes: String,
    pub asset: String,
    pub url: String,
    pub size: u64,
}

fn version_parts(value: &str) -> Vec<u64> {
    let trimmed = value.trim().trim_start_matches(['v', 'V']);
    trimmed
        .split(['.', '+', '-'])
        .map(|part| {
            let digits: String = part.chars().take_while(|ch| ch.is_ascii_digit()).collect();
            digits.parse::<u64>().unwrap_or(0)
        })
        .collect()
}

/// Numeric dotted comparison: `"0.10.0"` > `"0.9.4"` > `"0.9.0"`.
pub fn compare_versions(left: &str, right: &str) -> i32 {
    let a = version_parts(left);
    let b = version_parts(right);
    let length = a.len().max(b.len());
    for index in 0..length {
        let left = a.get(index).copied().unwrap_or(0);
        let right = b.get(index).copied().unwrap_or(0);
        if left != right {
            return if left > right { 1 } else { -1 };
        }
    }
    0
}

/// Installer published for one platform, as named by the release workflows.
pub fn installer_name(platform: &str, arch: &str, version: &str) -> Option<String> {
    match platform {
        "win32" => Some("OpenHarness-Setup.exe".to_string()),
        "linux" => Some("OpenHarness.AppImage".to_string()),
        "darwin" => {
            let suffix = if arch == "arm64" { "arm64" } else { "x64" };
            Some(format!("OpenHarness-{version}-{suffix}.dmg"))
        }
        _ => None,
    }
}

/// Platform string used by the release assets (`win32`, `linux`, `darwin`).
pub fn current_platform() -> &'static str {
    match std::env::consts::OS {
        "windows" => "win32",
        "macos" => "darwin",
        other => match other {
            "linux" => "linux",
            _ => other,
        },
    }
}

/// Architecture string used by the release assets (`arm64`, `x64`).
pub fn current_arch() -> &'static str {
    match std::env::consts::ARCH {
        "aarch64" => "arm64",
        "x86_64" => "x64",
        other => other,
    }
}

fn find_asset<'a>(
    assets: &'a [ReleaseAsset],
    expected: &str,
    platform: &str,
    arch: &str,
) -> Option<&'a ReleaseAsset> {
    if let Some(exact) = assets.iter().find(|asset| asset.name.as_deref() == Some(expected)) {
        return Some(exact);
    }
    // Tolerate small artifact-name changes without failing the whole check.
    let suffix = if arch == "arm64" { "arm64" } else { "x64" };
    assets.iter().find(|asset| {
        let name = asset.name.as_deref().unwrap_or_default().to_lowercase();
        match platform {
            "win32" => name.ends_with(".exe") && name.contains("setup"),
            "linux" => name.ends_with(".appimage"),
            "darwin" => name.ends_with(&format!("-{suffix}.dmg")),
            _ => false,
        }
    })
}

/// Choose the update for this build.
///
/// `Ok(None)` when the running build is the newest one. An error explains a
/// release that has no installer for this platform, so the UI can say why
/// instead of offering a download that does not exist.
pub fn pick_update(
    current_version: &str,
    platform: &str,
    arch: &str,
    release: &GithubRelease,
) -> Result<Option<UpdateInfo>> {
    let version = release
        .tag_name
        .as_deref()
        .unwrap_or_default()
        .trim_start_matches(['v', 'V'])
        .trim()
        .to_string();
    if version.is_empty() {
        return Err(Error::invalid("Release GitHub sans numéro de version."));
    }
    if compare_versions(&version, current_version) <= 0 {
        return Ok(None);
    }
    let expected = installer_name(platform, arch, &version).ok_or_else(|| {
        Error::invalid(format!(
            "Les mises à jour ne sont pas prises en charge sur {platform}."
        ))
    })?;
    let asset = find_asset(&release.assets, &expected, platform, arch).ok_or_else(|| {
        Error::invalid(format!(
            "La version {version} n’a pas d’installeur pour cette plateforme."
        ))
    })?;
    let url = asset
        .browser_download_url
        .as_deref()
        .filter(|url| !url.trim().is_empty())
        .ok_or_else(|| {
            Error::invalid(format!(
                "La version {version} n’a pas d’installeur pour cette plateforme."
            ))
        })?;
    if !url.to_lowercase().starts_with("https://") {
        return Err(Error::invalid("Lien de téléchargement invalide."));
    }
    Ok(Some(UpdateInfo {
        version,
        notes: release.body.as_deref().unwrap_or_default().trim().to_string(),
        asset: asset.name.clone().unwrap_or(expected),
        url: url.to_string(),
        size: asset.size.unwrap_or(0),
    }))
}

/// Ask GitHub for the newest release of the running platform.
pub async fn fetch_latest(
    client: &reqwest::Client,
    current_version: &str,
) -> Result<Option<UpdateInfo>> {
    let response = client
        .get(RELEASES_URL)
        .header("accept", "application/vnd.github+json")
        .header("user-agent", "OpenHarness")
        .send()
        .await?;
    let status = response.status();
    if !status.is_success() {
        return Err(Error::Provider(format!(
            "GitHub a répondu {}.",
            status.as_u16()
        )));
    }
    let release: GithubRelease = response.json().await?;
    pick_update(current_version, current_platform(), current_arch(), &release)
}

/// Hosts a release download may come from.
pub fn is_allowed_download_url(url: &str) -> bool {
    let lower = url.to_lowercase();
    let Some(rest) = lower.strip_prefix("https://") else { return false };
    let authority = rest.split('/').next().unwrap_or_default();
    let host = authority.rsplit('@').next().unwrap_or(authority);
    let host = host.split(':').next().unwrap_or(host);
    matches!(host, "github.com" | "objects.githubusercontent.com")
}

/// Where a downloaded installer may go. Tests relax the host check.
#[derive(Debug, Clone, Copy, Default)]
pub struct DownloadPolicy {
    /// Accept any HTTPS host instead of the GitHub release hosts.
    pub allow_any_host: bool,
    /// Accept plain HTTP too. Only for local test servers; never for the app.
    pub allow_http: bool,
}

/// Download one installer into `directory`.
///
/// The partial file stays a `.part` until it is complete, so an interrupted
/// download never looks installable. Progress is reported as whole percent.
pub async fn download_plan(
    client: &reqwest::Client,
    info: &UpdateInfo,
    directory: &Path,
    policy: DownloadPolicy,
    mut on_progress: impl FnMut(u8),
) -> Result<PathBuf> {
    let lowered = info.url.to_lowercase();
    let scheme_ok = lowered.starts_with("https://")
        || (policy.allow_http && lowered.starts_with("http://"));
    if !scheme_ok {
        return Err(Error::invalid("Lien de téléchargement invalide."));
    }
    if !policy.allow_any_host && !is_allowed_download_url(&info.url) {
        return Err(Error::invalid("Lien de téléchargement invalide."));
    }
    std::fs::create_dir_all(directory)?;

    let name = info
        .asset
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or_default()
        .trim()
        .to_string();
    let name = if name.is_empty() { "openharness-update".to_string() } else { name };
    let target = directory.join(&name);
    let temporary = directory.join(format!("{name}.part"));
    if target.parent().and_then(|parent| parent.canonicalize().ok())
        != Some(directory.canonicalize()?)
    {
        return Err(Error::policy("Chemin de téléchargement hors du dossier."));
    }

    let response = client.get(&info.url).send().await?;
    let status = response.status();
    if !status.is_success() {
        return Err(Error::Provider(format!(
            "Téléchargement refusé ({}).",
            status.as_u16()
        )));
    }
    let total = response.content_length().unwrap_or(info.size);
    let mut stream = response.bytes_stream();
    let mut file = tokio::fs::File::create(&temporary).await?;
    let mut received: u64 = 0;
    let mut last_percent: i32 = -1;

    let written: Result<()> = async {
        while let Some(chunk) = stream.next().await {
            let bytes = chunk?;
            received += bytes.len() as u64;
            if received > MAX_DOWNLOAD_BYTES {
                return Err(Error::Policy(format!(
                    "Téléchargement trop volumineux (max {MAX_DOWNLOAD_BYTES} octets)."
                )));
            }
            file.write_all(&bytes).await?;
            if total > 0 {
                let percent =
                    (((received as f64 / total as f64) * 100.0).round().min(100.0)) as i32;
                if percent != last_percent {
                    last_percent = percent;
                    on_progress(percent.clamp(0, 100) as u8);
                }
            }
        }
        file.flush().await?;
        Ok(())
    }
    .await;

    if let Err(error) = written {
        drop(file);
        let _ = tokio::fs::remove_file(&temporary).await;
        return Err(error);
    }
    drop(file);

    if received == 0 {
        let _ = tokio::fs::remove_file(&temporary).await;
        return Err(Error::invalid("Téléchargement vide."));
    }
    if target.exists() {
        tokio::fs::remove_file(&target).await?;
    }
    tokio::fs::rename(&temporary, &target).await?;
    on_progress(100);
    Ok(target)
}

/// Checksum file published next to an installer, when the release has one.
///
/// Only presence is checked: verifying the digest needs a hashing crate, which
/// is deliberately not a dependency of the engine yet.
pub fn checksum_asset<'a>(release: &'a GithubRelease, asset: &str) -> Option<&'a ReleaseAsset> {
    let wanted = [
        format!("{asset}.sha256"),
        "checksums.txt".to_string(),
        "sha256sums.txt".to_string(),
    ];
    release.assets.iter().find(|candidate| {
        candidate
            .name
            .as_deref()
            .map(|name| wanted.iter().any(|want| name.eq_ignore_ascii_case(want)))
            .unwrap_or(false)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn asset(name: &str, size: u64) -> ReleaseAsset {
        ReleaseAsset {
            name: Some(name.to_string()),
            browser_download_url: Some(format!(
                "https://github.com/Nathmatt22/OpenHarness/releases/download/v0.9.5/{name}"
            )),
            size: Some(size),
        }
    }

    #[test]
    fn compares_versions_numerically() {
        assert_eq!(compare_versions("0.10.0", "0.9.9"), 1);
        assert_eq!(compare_versions("0.9.4", "0.9.4"), 0);
        assert_eq!(compare_versions("v0.8.10", "0.8.9"), 1);
        assert_eq!(compare_versions("0.9.0", "0.9.1"), -1);
        assert_eq!(compare_versions("1.0.0", "1.0"), 0);
    }

    #[test]
    fn names_the_artifact_published_per_platform() {
        assert_eq!(installer_name("win32", "x64", "0.9.5").as_deref(), Some("OpenHarness-Setup.exe"));
        assert_eq!(installer_name("linux", "x64", "0.9.5").as_deref(), Some("OpenHarness.AppImage"));
        assert_eq!(
            installer_name("darwin", "arm64", "0.9.5").as_deref(),
            Some("OpenHarness-0.9.5-arm64.dmg")
        );
        assert_eq!(
            installer_name("darwin", "x64", "0.9.5").as_deref(),
            Some("OpenHarness-0.9.5-x64.dmg")
        );
        assert!(installer_name("freebsd", "x64", "0.9.5").is_none());
    }

    #[test]
    fn picks_the_disk_image_matching_the_architecture() {
        let release = GithubRelease {
            tag_name: Some("v0.9.5".into()),
            body: Some("Nouveautés".into()),
            assets: vec![
                asset("OpenHarness-0.9.5-x64.dmg", 20),
                asset("OpenHarness-0.9.5-arm64.dmg", 30),
            ],
        };
        let arm = pick_update("0.9.4", "darwin", "arm64", &release).unwrap().unwrap();
        assert_eq!(arm.asset, "OpenHarness-0.9.5-arm64.dmg");
        assert_eq!(arm.size, 30);
        assert_eq!(arm.version, "0.9.5");
        assert_eq!(arm.notes, "Nouveautés");
        let intel = pick_update("0.9.4", "darwin", "x64", &release).unwrap().unwrap();
        assert_eq!(intel.asset, "OpenHarness-0.9.5-x64.dmg");
    }

    #[test]
    fn returns_none_when_the_build_is_current() {
        let release = GithubRelease {
            tag_name: Some("v0.9.5".into()),
            assets: vec![asset("OpenHarness-Setup.exe", 10)],
            ..Default::default()
        };
        assert!(pick_update("0.9.5", "win32", "x64", &release).unwrap().is_none());
        let older = GithubRelease { tag_name: Some("v0.9.5".into()), ..Default::default() };
        assert!(pick_update("0.9.6", "linux", "x64", &older).unwrap().is_none());
    }

    #[test]
    fn explains_a_release_without_an_installer() {
        let empty = GithubRelease { tag_name: Some("v0.9.5".into()), assets: vec![], ..Default::default() };
        let error = pick_update("0.9.4", "linux", "x64", &empty).unwrap_err();
        assert!(error.to_string().contains("installeur"), "{error}");
        let error = pick_update("0.9.4", "freebsd", "x64", &empty).unwrap_err();
        assert!(error.to_string().contains("prises en charge"), "{error}");
        let missing = GithubRelease { tag_name: Some("".into()), ..Default::default() };
        assert!(pick_update("0.9.4", "linux", "x64", &missing).is_err());
    }

    #[test]
    fn rejects_a_non_https_download_link() {
        let release = GithubRelease {
            tag_name: Some("v0.9.5".into()),
            assets: vec![ReleaseAsset {
                name: Some("OpenHarness-Setup.exe".into()),
                browser_download_url: Some("http://example.com/setup.exe".into()),
                size: None,
            }],
            ..Default::default()
        };
        let error = pick_update("0.9.4", "win32", "x64", &release).unwrap_err();
        assert!(error.to_string().contains("invalide"), "{error}");
    }

    #[test]
    fn accepts_only_release_hosts() {
        assert!(is_allowed_download_url(
            "https://github.com/Nathmatt22/OpenHarness/releases/download/v0.9.5/x.exe"
        ));
        assert!(is_allowed_download_url("https://objects.githubusercontent.com/x"));
        assert!(!is_allowed_download_url("https://evil.example/x"));
        assert!(!is_allowed_download_url("https://github.com.evil.example/x"));
        assert!(!is_allowed_download_url("http://github.com/x"));
    }

    #[test]
    fn finds_a_checksum_file_when_the_release_has_one() {
        let release = GithubRelease {
            assets: vec![asset("OpenHarness-Setup.exe", 10), asset("checksums.txt", 2)],
            ..Default::default()
        };
        let checksum = checksum_asset(&release, "OpenHarness-Setup.exe").unwrap();
        assert_eq!(checksum.name.as_deref(), Some("checksums.txt"));
        let none = GithubRelease { assets: vec![asset("OpenHarness-Setup.exe", 10)], ..Default::default() };
        assert!(checksum_asset(&none, "OpenHarness-Setup.exe").is_none());
    }

    async fn serve_once(response: &'static str) -> String {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        tokio::spawn(async move {
            use tokio::io::{AsyncReadExt, AsyncWriteExt};
            let Ok((mut socket, _)) = listener.accept().await else { return };
            let mut buffer = vec![0u8; 8192];
            let _ = socket.read(&mut buffer).await;
            let _ = socket.write_all(response.as_bytes()).await;
            let _ = socket.flush().await;
        });
        format!("http://{address}")
    }

    #[tokio::test]
    async fn downloads_an_installer_to_a_temporary_file_then_renames_it() {
        let url = serve_once(
            "HTTP/1.1 200 OK\r\ncontent-type: application/octet-stream\r\ncontent-length: 6\r\nconnection: close\r\n\r\nsetup!",
        )
        .await;
        let info = UpdateInfo {
            version: "0.9.5".into(),
            notes: String::new(),
            asset: "OpenHarness-Setup.exe".into(),
            url: format!("{url}/OpenHarness-Setup.exe"),
            size: 6,
        };
        let directory = std::env::temp_dir().join(format!("oh-update-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&directory);
        let client = reqwest::Client::new();
        let mut progress: Vec<u8> = Vec::new();
        let path = download_plan(
            &client,
            &info,
            &directory,
            DownloadPolicy { allow_any_host: true, allow_http: true },
            |percent| progress.push(percent),
        )
        .await
        .unwrap();
        assert_eq!(path.file_name().unwrap(), "OpenHarness-Setup.exe");
        assert_eq!(std::fs::read_to_string(&path).unwrap(), "setup!");
        assert!(!directory.join("OpenHarness-Setup.exe.part").exists());
        assert_eq!(progress.last().copied(), Some(100));
        let _ = std::fs::remove_dir_all(&directory);
    }

    #[tokio::test]
    async fn refuses_a_foreign_host_without_the_relaxed_policy() {
        let info = UpdateInfo {
            version: "0.9.5".into(),
            notes: String::new(),
            asset: "x.exe".into(),
            url: "https://evil.example/x.exe".into(),
            size: 0,
        };
        let directory = std::env::temp_dir().join(format!("oh-update-host-{}", std::process::id()));
        let client = reqwest::Client::new();
        let error = download_plan(&client, &info, &directory, DownloadPolicy::default(), |_| {})
            .await
            .unwrap_err();
        assert!(error.to_string().contains("invalide"), "{error}");
    }

    #[tokio::test]
    async fn reports_an_http_refusal() {
        let url = serve_once(
            "HTTP/1.1 404 Not Found\r\ncontent-length: 0\r\nconnection: close\r\n\r\n",
        )
        .await;
        let info = UpdateInfo {
            version: "0.9.5".into(),
            notes: String::new(),
            asset: "x.exe".into(),
            url,
            size: 0,
        };
        let directory = std::env::temp_dir().join(format!("oh-update-404-{}", std::process::id()));
        let client = reqwest::Client::new();
        let error = download_plan(
            &client,
            &info,
            &directory,
            DownloadPolicy { allow_any_host: true, allow_http: true },
            |_| {},
        )
        .await
        .unwrap_err();
        assert!(error.to_string().contains("404"), "{error}");
    }
}
