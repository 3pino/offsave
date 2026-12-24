//! Android enforcer plugin. Accessibility Service monitors the foreground app to enforce limits,
//! and the foreground service connects to the server WebSocket for heartbeats and usage reporting.
//! Most commands pass straight through to Kotlin; `files_dir` is called from Rust to resolve the
//! app's unified 3pino-works storage root on Android.

use tauri::{
    plugin::{Builder, TauriPlugin},
    Runtime,
};

#[cfg(target_os = "android")]
mod android {
    use serde::Deserialize;
    use std::path::PathBuf;
    use tauri::{plugin::PluginHandle, AppHandle, Manager, Runtime};

    pub struct EnforcerHandle<R: Runtime>(pub PluginHandle<R>);

    #[derive(Deserialize)]
    struct FilesDirResponse {
        path: String,
    }

    pub fn files_dir<R: Runtime>(app: &AppHandle<R>) -> Result<PathBuf, String> {
        let res: FilesDirResponse = app
            .state::<EnforcerHandle<R>>()
            .0
            .run_mobile_plugin("filesDir", ())
            .map_err(|e| e.to_string())?;
        Ok(PathBuf::from(res.path))
    }
}

/// Returns the Android app's persistent `filesDir` (`Context.filesDir`, not `dataDir`).
#[cfg(target_os = "android")]
pub fn files_dir<R: Runtime>(app: &tauri::AppHandle<R>) -> Result<std::path::PathBuf, String> {
    android::files_dir(app)
}

pub fn init<R: Runtime>() -> TauriPlugin<R> {
    Builder::new("enforcer")
        .setup(|app, api| {
            #[cfg(target_os = "android")]
            {
                use tauri::Manager;
                let handle = api.register_android_plugin("dev.offsave.enforcer", "EnforcerPlugin")?;
                app.manage(android::EnforcerHandle(handle));
            }
            #[cfg(not(target_os = "android"))]
            let _ = (app, api);
            Ok(())
        })
        .build()
}
