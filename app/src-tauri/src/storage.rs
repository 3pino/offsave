//! File-backed storage for Offsave under the unified 3pino Works data folder:
//! - `<app>/settings.jsonc`: user-editable display preferences (watched on desktop)
//! - `<app>/secrets/session.json`: device session including token (`0700` dir / `0600` file on Unix)
//! - `<app>/local/state.json`: device-local runtime state (`eventsSeenAt`, `serverMoveFailedAt`)
//! - `<app>/local/window-state.json`: desktop window state (managed via `tauri-kit::with_window_state_at`)

use std::io::ErrorKind;
use std::path::{Path, PathBuf};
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

fn read_session_from(secrets_dir: &Path) -> Result<Option<SavedSession>, String> {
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

fn patch_fields(path: &Path, patch: &SettingsPatch) -> Vec<(&'static str, Value)> {
    let mut fields = Vec::new();
    let missing = matches!(std::fs::symlink_metadata(path), Err(e) if e.kind() == ErrorKind::NotFound);
    if missing {
        fields.push(("schemaVersion", json!(SETTINGS_SCHEMA_VERSION)));
    }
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
    let path: PathBuf = paths.settings_jsonc();
    let (value, error) = match read_settings_from(&path) {
        Ok(value) => (value, None),
        Err(err) => (None, Some(err)),
    };
    Ok(SettingsReadResult {
        path: path.display().to_string(),
        value,
        error,
    })
}

#[tauri::command]
pub fn update_settings<R: Runtime>(
    app: AppHandle<R>,
    state: State<'_, StorageState>,
    patch: SettingsPatch,
) -> Result<SettingsReadResult, String> {
    let paths = state.resolve_paths(&app)?;
    let path = paths.settings_jsonc();
    if patch.show_hidden.is_none() && patch.by_rule.is_none() && patch.chart.is_none() {
        let (value, error) = match read_settings_from(&path) {
            Ok(value) => (value, None),
            Err(err) => (None, Some(err)),
        };
        return Ok(SettingsReadResult {
            path: path.display().to_string(),
            value,
            error,
        });
    }
    let fields = patch_fields(&path, &patch);
    #[cfg(desktop)]
    {
        let guard = state.watcher.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(watcher) = guard.as_ref() {
            for (key, value) in &fields {
                watcher
                    .update_jsonc_field(key, value)
                    .map_err(|e| format!("failed to update settings.jsonc: {e}"))?;
            }
        } else {
            for (key, value) in &fields {
                app_paths::jsonc::update_file(&path, key, value)
                    .map_err(|e| format!("failed to update settings.jsonc: {e}"))?;
            }
        }
    }
    #[cfg(not(desktop))]
    {
        for (key, value) in &fields {
            app_paths::jsonc::update_file(&path, key, value)
                .map_err(|e| format!("failed to update settings.jsonc: {e}"))?;
        }
    }
    let (value, error) = match read_settings_from(&path) {
        Ok(value) => (value, None),
        Err(err) => (None, Some(err)),
    };
    Ok(SettingsReadResult {
        path: path.display().to_string(),
        value,
        error,
    })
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
    use std::sync::atomic::{AtomicU64, Ordering};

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
}
