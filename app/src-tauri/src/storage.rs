//! File-backed storage for Offsave under the unified 3pino Works data folder:
//! - `<app>/settings.jsonc`: user-editable display preferences (watched on desktop)
//! - `<app>/secrets/session.json`: device session including token (`0700` dir / `0600` file on Unix)
//! - `<app>/local/state.json`: device-local runtime state (`eventsSeenAt`)
//! - `<app>/local/window-state.json`: desktop window state (managed via `tauri-kit::with_window_state_at`)

use std::ffi::OsString;
use std::io::ErrorKind;
use std::path::Path;
use std::sync::Mutex;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use tauri::{AppHandle, Runtime, State};
#[cfg(desktop)]
use tauri_kit::config_watch::{self, ConfigWatcher};
use tauri_kit::app_paths::{self, AppPaths, WorksHome};

pub const APP_ID: &str = "offsave";
pub const SETTINGS_SCHEMA_VERSION: u32 = 1;
pub const SESSION_FILE: &str = "session.json";
pub const SESSION_BACKUP_PREFIX: &str = "session.json.before-migration-";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum ChartMode {
    #[default]
    Day,
    Hour,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SettingsFile {
    #[serde(default = "default_schema_version")]
    pub schema_version: u32,
    #[serde(default)]
    pub show_hidden: bool,
    #[serde(default = "default_true")]
    pub by_rule: bool,
    #[serde(default)]
    pub chart: ChartMode,
}

fn default_schema_version() -> u32 {
    SETTINGS_SCHEMA_VERSION
}

fn default_true() -> bool {
    true
}

impl Default for SettingsFile {
    fn default() -> Self {
        Self {
            schema_version: SETTINGS_SCHEMA_VERSION,
            show_hidden: false,
            by_rule: true,
            chart: ChartMode::Day,
        }
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SettingsPatch {
    pub show_hidden: Option<bool>,
    pub by_rule: Option<bool>,
    pub chart: Option<ChartMode>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SettingsReadResult {
    pub path: String,
    pub value: Option<SettingsFile>,
    pub error: Option<String>,
}

// Intentionally does not derive Debug so tokens cannot be printed accidentally.
#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SavedSession {
    pub server_url: String,
    #[serde(default)]
    pub dev_user: Option<String>,
    pub device_id: String,
    pub token: String,
    pub user_id: String,
    pub user_name: String,
    pub device_name: String,
}

pub struct StorageState {
    resolved: Mutex<Option<AppPaths>>,
    local_state_lock: Mutex<()>,
    #[cfg(desktop)]
    watcher: Mutex<Option<ConfigWatcher>>,
}

impl StorageState {
    pub fn new(initial: Option<AppPaths>) -> Self {
        Self {
            resolved: Mutex::new(initial),
            local_state_lock: Mutex::new(()),
            #[cfg(desktop)]
            watcher: Mutex::new(None),
        }
    }

    pub fn resolve_paths<R: Runtime>(&self, app: &AppHandle<R>) -> Result<AppPaths, String> {
        {
            let guard = self.resolved.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(paths) = guard.as_ref() {
                return Ok(paths.clone());
            }
        }
        let paths = resolve_platform_paths(app)?;
        let mut guard = self.resolved.lock().unwrap_or_else(|e| e.into_inner());
        let resolved = guard.get_or_insert(paths).clone();
        Ok(resolved)
    }

    #[cfg(desktop)]
    pub fn start_settings_watcher<R: Runtime>(&self, app: AppHandle<R>, paths: &AppPaths) {
        let mut guard = self.watcher.lock().unwrap_or_else(|e| e.into_inner());
        if guard.is_some() {
            return;
        }
        match config_watch::watch_jsonc_file::<R, SettingsFile>(
            app,
            paths.settings_jsonc(),
            config_watch::DEFAULT_DEBOUNCE,
        ) {
            Ok(w) => *guard = Some(w),
            Err(err) => eprintln!("[storage] failed to watch settings.jsonc: {err}"),
        }
    }
}

#[cfg(desktop)]
pub fn resolve_desktop_paths() -> Result<AppPaths, String> {
    WorksHome::resolve()
        .and_then(|home| home.app(APP_ID))
        .map_err(|e| e.to_string())
}

#[cfg(desktop)]
fn resolve_platform_paths<R: Runtime>(_app: &AppHandle<R>) -> Result<AppPaths, String> {
    let paths = resolve_desktop_paths()?;
    cleanup_secret_temps(&paths);
    Ok(paths)
}

#[cfg(not(desktop))]
fn resolve_platform_paths<R: Runtime>(app: &AppHandle<R>) -> Result<AppPaths, String> {
    #[cfg(target_os = "android")]
    {
        let files_dir = tauri_plugin_enforcer::files_dir(app)?;
        let paths = WorksHome::from_android_files_dir(files_dir)
            .and_then(|home| home.app(APP_ID))
            .map_err(|e| e.to_string())?;
        cleanup_secret_temps(&paths);
        Ok(paths)
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        Err("unsupported platform".to_string())
    }
}

pub fn cleanup_secret_temps(paths: &AppPaths) {
    let _ = app_paths::fs::cleanup_stale_temps(&paths.secrets_dir(), Duration::ZERO);
}

pub(crate) fn read_session_from(secrets_dir: &Path) -> Result<Option<SavedSession>, String> {
    let path = secrets_dir.join(SESSION_FILE);
    let bytes = match std::fs::read(&path) {
        Ok(b) => b,
        Err(e) if e.kind() == ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(format!("failed to read session file ({})", e.kind())),
    };
    // Do not propagate serde's error string because it may contain secret field values.
    serde_json::from_slice::<SavedSession>(&bytes)
        .map(Some)
        .map_err(|_| "session file is invalid JSON".to_string())
}

/// Strips userinfo, query parameters, and fragments from an HTTP(S) server URL
/// so diagnostic context never includes credentials or tokens.
#[cfg(any(desktop, test))]
pub(crate) fn sanitize_server_url(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    let (scheme, rest) = trimmed.split_once("://")?;
    let scheme_lower = scheme.to_ascii_lowercase();
    if scheme_lower != "http" && scheme_lower != "https" {
        return None;
    }
    let without_query = rest.split(['?', '#']).next()?;
    let (authority, path) = match without_query.find('/') {
        Some(idx) => (&without_query[..idx], &without_query[idx..]),
        None => (without_query, ""),
    };
    let host_port = authority
        .rsplit_once('@')
        .map_or(authority, |(_, hp)| hp);
    if host_port.is_empty() {
        return None;
    }
    let clean_path = if path == "/" { "" } else { path };
    Some(format!("{scheme_lower}://{host_port}{clean_path}"))
}

fn write_session_to(secrets_dir: &Path, session: &SavedSession) -> Result<(), String> {
    let path = secrets_dir.join(SESSION_FILE);
    let mut bytes =
        serde_json::to_vec_pretty(session).map_err(|_| "failed to serialize session".to_string())?;
    bytes.push(b'\n');
    app_paths::fs::atomic_write_secret(&path, &bytes)
        .map_err(|e| format!("failed to write session file ({})", e.kind()))
}

/// Deletes `session.json`, any `session.json.before-migration-*` backups, and leftover secret temps.
fn clear_session_in(secrets_dir: &Path) -> Result<(), String> {
    let mut errors = Vec::new();
    let session_path = secrets_dir.join(SESSION_FILE);
    remove_file_if_present(&session_path, &mut errors);

    match std::fs::read_dir(secrets_dir) {
        Ok(entries) => {
            for entry in entries {
                let entry = match entry {
                    Ok(e) => e,
                    Err(e) => {
                        errors.push(format!("failed to scan secrets dir ({})", e.kind()));
                        continue;
                    }
                };
                let name = entry.file_name();
                let Some(name) = name.to_str() else {
                    continue;
                };
                if !name.starts_with(SESSION_BACKUP_PREFIX) {
                    continue;
                }
                let path = entry.path();
                match std::fs::symlink_metadata(&path) {
                    Ok(meta) if meta.is_file() && !meta.file_type().is_symlink() => {
                        remove_file_if_present(&path, &mut errors);
                    }
                    Ok(_) => {}
                    Err(e) if e.kind() == ErrorKind::NotFound => {}
                    Err(e) => errors.push(format!("failed to inspect backup file ({})", e.kind())),
                }
            }
        }
        Err(e) if e.kind() == ErrorKind::NotFound => {}
        Err(e) => errors.push(format!("failed to read secrets dir ({})", e.kind())),
    }

    if let Err(e) = app_paths::fs::cleanup_stale_temps(secrets_dir, Duration::ZERO) {
        errors.push(format!("failed to clean secret temp files ({})", e.kind()));
    }

    if errors.is_empty() {
        Ok(())
    } else {
        Err(errors.join("; "))
    }
}

fn remove_file_if_present(path: &Path, errors: &mut Vec<String>) {
    match std::fs::symlink_metadata(path) {
        Ok(meta) if meta.is_dir() => {
            errors.push("secret path is a directory".to_string());
        }
        Ok(_) => {
            if let Err(e) = std::fs::remove_file(path) {
                if e.kind() != ErrorKind::NotFound {
                    errors.push(format!("failed to remove secret file ({})", e.kind()));
                }
            }
        }
        Err(e) if e.kind() == ErrorKind::NotFound => {}
        Err(e) => errors.push(format!("failed to inspect secret file ({})", e.kind())),
    }
}

fn read_settings_from(path: &Path) -> Result<Option<SettingsFile>, String> {
    let bytes = match std::fs::read(path) {
        Ok(b) => b,
        Err(e) if e.kind() == ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(format!("failed to read settings.jsonc: {e}")),
    };
    app_paths::jsonc::parse::<SettingsFile>(&bytes)
        .map(Some)
        .map_err(|e| format!("failed to parse settings.jsonc: {e}"))
}

fn settings_result(path: &Path) -> SettingsReadResult {
    let (value, error) = match read_settings_from(path) {
        Ok(value) => (value, None),
        Err(err) => (None, Some(err)),
    };
    SettingsReadResult {
        path: path.display().to_string(),
        value,
        error,
    }
}

fn patch_fields(patch: &SettingsPatch) -> Vec<(&'static str, Value)> {
    let mut fields = Vec::new();
    if let Some(v) = patch.show_hidden {
        fields.push(("showHidden", json!(v)));
    }
    if let Some(v) = patch.by_rule {
        fields.push(("byRule", json!(v)));
    }
    if let Some(v) = patch.chart {
        fields.push(("chart", json!(v)));
    }
    fields
}

fn initial_settings_bytes(patch: &SettingsPatch) -> Result<Vec<u8>, String> {
    let mut settings = SettingsFile::default();
    if let Some(v) = patch.show_hidden {
        settings.show_hidden = v;
    }
    if let Some(v) = patch.by_rule {
        settings.by_rule = v;
    }
    if let Some(v) = patch.chart {
        settings.chart = v;
    }
    let mut bytes = serde_json::to_vec_pretty(&settings)
        .map_err(|e| format!("failed to serialize settings.jsonc: {e}"))?;
    bytes.push(b'\n');
    Ok(bytes)
}

fn apply_settings_patch(
    path: &Path,
    patch: &SettingsPatch,
    on_created: impl FnOnce(&[u8]),
    update_field: impl Fn(&str, &Value) -> Result<(), String>,
) -> Result<(), String> {
    let fields = patch_fields(patch);
    if fields.is_empty() {
        return Ok(());
    }
    let missing = matches!(std::fs::symlink_metadata(path), Err(e) if e.kind() == ErrorKind::NotFound);
    if missing {
        let bytes = initial_settings_bytes(patch)?;
        match app_paths::fs::atomic_write_if_unchanged(path, None, &bytes)
            .map_err(|e| format!("failed to write settings.jsonc: {e}"))?
        {
            app_paths::fs::WriteIfUnchanged::Written => {
                on_created(&bytes);
                return Ok(());
            }
            app_paths::fs::WriteIfUnchanged::Changed => {
                // File appeared concurrently; fall back to per-field updates below.
            }
        }
    }
    for (key, value) in &fields {
        update_field(key, value)?;
    }
    Ok(())
}

fn read_local_state_from(path: &Path) -> Result<Option<Map<String, Value>>, String> {
    let bytes = match std::fs::read(path) {
        Ok(b) => b,
        Err(e) if e.kind() == ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(format!("failed to read local/state.json: {e}")),
    };
    let val: Value = serde_json::from_slice(&bytes)
        .map_err(|e| format!("failed to parse local/state.json: {e}"))?;
    match val {
        Value::Object(map) => Ok(Some(map)),
        _ => Err("local/state.json must be a JSON object".to_string()),
    }
}

fn update_local_state_at(path: &Path, patch: Map<String, Value>) -> Result<Map<String, Value>, String> {
    let mut map = read_local_state_from(path)?.unwrap_or_default();
    for (k, v) in patch {
        map.insert(k, v);
    }
    let mut bytes = serde_json::to_vec_pretty(&Value::Object(map.clone()))
        .map_err(|e| format!("failed to serialize local/state.json: {e}"))?;
    bytes.push(b'\n');
    app_paths::fs::atomic_write(path, &bytes)
        .map_err(|e| format!("failed to write local/state.json: {e}"))?;
    Ok(map)
}

#[tauri::command]
pub fn read_session<R: Runtime>(
    app: AppHandle<R>,
    state: State<'_, StorageState>,
) -> Result<Option<SavedSession>, String> {
    let paths = state.resolve_paths(&app)?;
    read_session_from(&paths.secrets_dir())
}

#[tauri::command]
pub fn write_session<R: Runtime>(
    app: AppHandle<R>,
    state: State<'_, StorageState>,
    session: SavedSession,
) -> Result<(), String> {
    let paths = state.resolve_paths(&app)?;
    write_session_to(&paths.secrets_dir(), &session)
}

#[tauri::command]
pub fn clear_session<R: Runtime>(
    app: AppHandle<R>,
    state: State<'_, StorageState>,
) -> Result<(), String> {
    let paths = state.resolve_paths(&app)?;
    clear_session_in(&paths.secrets_dir())
}

#[tauri::command]
pub fn read_settings<R: Runtime>(
    app: AppHandle<R>,
    state: State<'_, StorageState>,
) -> Result<SettingsReadResult, String> {
    let paths = state.resolve_paths(&app)?;
    Ok(settings_result(&paths.settings_jsonc()))
}

#[tauri::command]
pub fn update_settings<R: Runtime>(
    app: AppHandle<R>,
    state: State<'_, StorageState>,
    patch: SettingsPatch,
) -> Result<SettingsReadResult, String> {
    let paths = state.resolve_paths(&app)?;
    let path = paths.settings_jsonc();
    #[cfg(desktop)]
    let guard = state.watcher.lock().unwrap_or_else(|e| e.into_inner());
    #[cfg(desktop)]
    let watcher = guard.as_ref();

    apply_settings_patch(
        &path,
        &patch,
        |bytes| {
            #[cfg(desktop)]
            if let Some(w) = watcher {
                w.record_self_write(bytes);
            }
            #[cfg(not(desktop))]
            let _ = bytes;
        },
        |key, value| {
            #[cfg(desktop)]
            if let Some(w) = watcher {
                return w
                    .update_jsonc_field(key, value)
                    .map(|_| ())
                    .map_err(|e| format!("failed to update settings.jsonc: {e}"));
            }
            app_paths::jsonc::update_file(&path, key, value)
                .map(|_| ())
                .map_err(|e| format!("failed to update settings.jsonc: {e}"))
        },
    )?;
    Ok(settings_result(&path))
}

/// Whether the screen may remove the `localStorage` entries which the versions before the data folder wrote
#[tauri::command]
pub fn old_entries_removable() -> bool {
    removable(|name| std::env::var_os(name))
}

/// Not while a variable replaces the data folder: such a run may have copied the real entries into a test folder,
/// and its next start finds the files there
fn removable(env: impl Fn(&str) -> Option<OsString>) -> bool {
    env(app_paths::HOME_ENV).is_none()
}

#[tauri::command]
pub fn read_local_state<R: Runtime>(
    app: AppHandle<R>,
    state: State<'_, StorageState>,
) -> Result<Option<Map<String, Value>>, String> {
    let paths = state.resolve_paths(&app)?;
    read_local_state_from(&paths.state_json())
}

#[tauri::command]
pub fn update_local_state<R: Runtime>(
    app: AppHandle<R>,
    state: State<'_, StorageState>,
    patch: Map<String, Value>,
) -> Result<Map<String, Value>, String> {
    let paths = state.resolve_paths(&app)?;
    let _guard = state.local_state_lock.lock().unwrap_or_else(|e| e.into_inner());
    update_local_state_at(&paths.state_json(), patch)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};

    #[test]
    fn the_old_entries_stay_while_a_variable_replaces_the_data_folder() {
        assert!(removable(|_| None));
        assert!(!removable(|name| (name == "THREEPINO_WORKS_HOME").then(|| "/tmp/works".into())));
    }

    struct TestDir(PathBuf);

    impl TestDir {
        fn new(name: &str) -> Self {
            static SEQ: AtomicU64 = AtomicU64::new(0);
            let id = SEQ.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!(
                "offsave-storage-test-{name}-{}-{id}",
                std::process::id()
            ));
            let _ = std::fs::remove_dir_all(&path);
            std::fs::create_dir_all(&path).unwrap();
            Self(path)
        }

        fn path(&self) -> &Path {
            &self.0
        }
    }

    impl Drop for TestDir {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn android_backups_leave_out_what_signs_in() {
        let manifest = include_str!("../gen/android/app/src/main/AndroidManifest.xml");
        assert!(manifest.contains(r#"android:fullBackupContent="@xml/backup_rules""#));
        assert!(manifest.contains(r#"android:dataExtractionRules="@xml/data_extraction_rules""#));

        let dir = TestDir::new("backup");
        let paths = WorksHome::from_android_files_dir(dir.path())
            .unwrap()
            .app(APP_ID)
            .unwrap();
        let secrets: Vec<_> = paths
            .secrets_dir()
            .strip_prefix(dir.path())
            .unwrap()
            .components()
            .map(|c| c.as_os_str().to_string_lossy().into_owned())
            .collect();
        // The native part keeps the token in its preferences too
        let prefs = include_str!("../plugins/enforcer/android/src/main/java/dev/offsave/enforcer/Prefs.kt");
        assert!(prefs.contains(r#"getSharedPreferences("offsave", Context.MODE_PRIVATE)"#));
        assert!(prefs.contains(r#"getSharedPreferences("offsave_state", Context.MODE_PRIVATE)"#));

        let until_11 = include_str!("../gen/android/app/src/main/res/xml/backup_rules.xml");
        let since_12 = include_str!("../gen/android/app/src/main/res/xml/data_extraction_rules.xml");
        for (domain, path) in [
            ("file", secrets.join("/")),
            ("sharedpref", "offsave.xml".to_string()),
            // Usage and unlocks not sent yet, which another device would send as its own
            ("sharedpref", "offsave_state.xml".to_string()),
            // Older versions kept the session in the WebView's storage, and it stays there
            ("root", "app_webview".to_string()),
        ] {
            let rule = format!(r#"<exclude domain="{domain}" path="{path}" />"#);
            assert_eq!(until_11.matches(&rule).count(), 1, "{rule}");
            // Cloud backup and device-to-device transfer
            assert_eq!(since_12.matches(&rule).count(), 2, "{rule}");
        }
    }

    #[test]
    fn session_round_trip_and_clear_removes_backups_and_temps() {
        let dir = TestDir::new("session");
        let secrets = dir.path().join("secrets");
        let saved = SavedSession {
            server_url: "http://host:8100/offsave".into(),
            dev_user: None,
            device_id: "d1".into(),
            token: "secret-token".into(),
            user_id: "u1".into(),
            user_name: "Alice".into(),
            device_name: "Phone".into(),
        };

        assert!(read_session_from(&secrets).unwrap().is_none());
        write_session_to(&secrets, &saved).unwrap();
        let loaded = read_session_from(&secrets).unwrap().unwrap();
        assert_eq!(loaded.token, "secret-token");
        assert_eq!(loaded.server_url, "http://host:8100/offsave");

        let backup = secrets.join(format!("{SESSION_BACKUP_PREFIX}123"));
        let temp = secrets.join(format!("{}abc{}", app_paths::fs::TEMP_PREFIX, app_paths::fs::TEMP_SUFFIX));
        let unrelated = secrets.join("keep.txt");
        std::fs::write(&backup, b"old-token").unwrap();
        std::fs::write(&temp, b"partial-token").unwrap();
        std::fs::write(&unrelated, b"keep").unwrap();

        clear_session_in(&secrets).unwrap();
        assert!(read_session_from(&secrets).unwrap().is_none());
        assert!(!backup.exists());
        assert!(!temp.exists());
        assert!(unrelated.exists());
    }

    #[test]
    fn corrupt_session_returns_error_without_leaking_contents() {
        let dir = TestDir::new("corrupt-session");
        let secrets = dir.path().join("secrets");
        std::fs::create_dir_all(&secrets).unwrap();
        std::fs::write(secrets.join(SESSION_FILE), b"{not-json-secret-value").unwrap();
        let err = read_session_from(&secrets).err().unwrap();
        assert!(!err.contains("secret-value"));
    }

    #[test]
    fn settings_initial_creation_writes_all_keys_once() {
        let dir = TestDir::new("create-settings");
        let path = dir.path().join("settings.jsonc");
        let patch = SettingsPatch {
            show_hidden: Some(true),
            by_rule: None,
            chart: Some(ChartMode::Hour),
        };
        let mut created_bytes: Option<Vec<u8>> = None;
        let update_calls = std::cell::Cell::new(0);

        apply_settings_patch(
            &path,
            &patch,
            |bytes| created_bytes = Some(bytes.to_vec()),
            |_, _| {
                update_calls.set(update_calls.get() + 1);
                Ok(())
            },
        )
        .unwrap();

        assert_eq!(update_calls.get(), 0);
        let raw = std::fs::read(&path).unwrap();
        assert_eq!(created_bytes.as_deref(), Some(raw.as_slice()));
        let value = app_paths::jsonc::parse_value(&raw).unwrap();
        assert_eq!(value["schemaVersion"], json!(SETTINGS_SCHEMA_VERSION));
        assert_eq!(value["showHidden"], json!(true));
        assert_eq!(value["byRule"], json!(true));
        assert_eq!(value["chart"], json!("hour"));
        let parsed = read_settings_from(&path).unwrap().unwrap();
        assert_eq!(
            parsed,
            SettingsFile {
                schema_version: SETTINGS_SCHEMA_VERSION,
                show_hidden: true,
                by_rule: true,
                chart: ChartMode::Hour,
            }
        );
    }

    #[test]
    fn settings_update_preserves_comments() {
        let dir = TestDir::new("settings-comments");
        let path = dir.path().join("settings.jsonc");
        let original = concat!(
            "// header comment\n",
            "{\n",
            "  /* block comment */\n",
            "  \"schemaVersion\": 1,\n",
            "  \"showHidden\": false, // inline comment\n",
            "  \"byRule\": true,\n",
            "  \"chart\": \"day\",\n",
            "}\n",
        );
        std::fs::write(&path, original).unwrap();
        let created = std::cell::Cell::new(false);
        let patch = SettingsPatch {
            show_hidden: Some(true),
            by_rule: None,
            chart: None,
        };

        apply_settings_patch(
            &path,
            &patch,
            |_| created.set(true),
            |key, value| {
                app_paths::jsonc::update_file(&path, key, value)
                    .map(|_| ())
                    .map_err(|e| e.to_string())
            },
        )
        .unwrap();

        assert!(!created.get());
        let updated = std::fs::read_to_string(&path).unwrap();
        assert!(updated.contains("// header comment"));
        assert!(updated.contains("/* block comment */"));
        assert!(updated.contains("// inline comment"));
        let parsed = read_settings_from(&path).unwrap().unwrap();
        assert_eq!(
            parsed,
            SettingsFile {
                schema_version: SETTINGS_SCHEMA_VERSION,
                show_hidden: true,
                by_rule: true,
                chart: ChartMode::Day,
            }
        );
    }

    #[test]
    fn corrupt_settings_returns_error_and_is_not_overwritten() {
        let dir = TestDir::new("corrupt-settings");
        let path = dir.path().join("settings.jsonc");
        let broken = b"// comment\n{ broken\n";
        std::fs::write(&path, broken).unwrap();
        assert!(read_settings_from(&path).is_err());
        assert!(app_paths::jsonc::update_file(&path, "showHidden", &json!(true)).is_err());
        assert_eq!(std::fs::read(&path).unwrap(), broken);
    }

    #[test]
    fn local_state_merges_and_preserves_unknown_keys() {
        let dir = TestDir::new("local-state");
        let path = dir.path().join("state.json");
        assert!(read_local_state_from(&path).unwrap().is_none());

        let mut p1 = Map::new();
        p1.insert("eventsSeenAt".into(), json!(100));
        p1.insert("futureKey".into(), json!("keep"));
        update_local_state_at(&path, p1).unwrap();

        let mut p2 = Map::new();
        p2.insert("serverMoveFailedAt".into(), Value::Null);
        let merged = update_local_state_at(&path, p2).unwrap();
        assert_eq!(merged["eventsSeenAt"], json!(100));
        assert_eq!(merged["futureKey"], json!("keep"));
        assert_eq!(merged["serverMoveFailedAt"], Value::Null);
    }

    #[test]
    fn sanitize_server_url_strips_userinfo_query_and_fragment() {
        assert_eq!(
            sanitize_server_url("https://alice:secret@example.com:8443/offsave?token=abc#frag")
                .as_deref(),
            Some("https://example.com:8443/offsave")
        );
        assert_eq!(
            sanitize_server_url("HTTP://host:8100/").as_deref(),
            Some("http://host:8100")
        );
        assert_eq!(sanitize_server_url("file:///etc/passwd"), None);
        assert_eq!(sanitize_server_url("not a url"), None);
        assert_eq!(sanitize_server_url("https://user:pass@/path"), None);
    }
}
