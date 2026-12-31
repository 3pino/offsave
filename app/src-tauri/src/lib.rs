mod storage;

use tauri_kit::{
    platform::{PlatformInfo, DEFAULT_GLOBAL_NAME},
    BuilderExt,
};
use tauri_plugin_diag::DiagConfig;

fn build_diag_config() -> DiagConfig {
    DiagConfig::new("offsave", "Offsave", env!("CARGO_PKG_VERSION"))
        .server_url(|ctx| {
            tauri_plugin_pinohub::get_server(ctx.app)
                .ok()
                .map(|s| s.url)
                .filter(|u| !u.is_empty())
        })
        .android_notification_channels(vec![
            "service".into(),
            "grace".into(),
            "unlock".into(),
            "limit".into(),
            "protection".into(),
            "protection_pause".into(),
            "connection".into(),
            "devices".into(),
            "rules".into(),
            "friendship".into(),
            "other".into(),
        ])
        .context(|ctx| {
            let mut lines = Vec::new();
            lines.push(format!("logs_dir_ready: {}", ctx.logs_dir.is_some()));
            #[cfg(desktop)]
            {
                use tauri::Manager;
                let storage_state = ctx.app.state::<storage::StorageState>();
                if let Ok(paths) = storage_state.resolve_paths(ctx.app) {
                    let session_exists = paths.secrets_dir().join(storage::SESSION_FILE).is_file();
                    lines.push(format!("session_file_exists: {session_exists}"));
                    if session_exists {
                        match storage::read_session_from(&paths.secrets_dir()) {
                            Ok(Some(session)) => {
                                lines.push("session_readable: true".into());
                                if let Some(url) = storage::sanitize_server_url(&session.server_url) {
                                    lines.push(format!("server_url: {url}"));
                                }
                            }
                            Ok(None) => {}
                            Err(_) => lines.push("session_readable: false".into()),
                        }
                    }
                    lines.push(format!(
                        "settings_file_exists: {}",
                        paths.settings_jsonc().is_file()
                    ));
                }
            }
            Some(lines.join("\n"))
        })
}

/// The plugins every OS needs. Separate from [`run`] so that a test can call their commands on the mock runtime.
fn with_shared_plugins<R: tauri::Runtime>(builder: tauri::Builder<R>) -> tauri::Builder<R> {
    // The server's address: the screen and the diagnostic reports take it from Pinohub on every OS
    builder.plugin(tauri_plugin_pinohub::init())
}

fn context<R: tauri::Runtime>() -> tauri::Context<R> {
    tauri::generate_context!()
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    #[cfg(desktop)]
    let desktop_paths = match storage::resolve_desktop_paths() {
        Ok(paths) => Some(paths),
        Err(err) => {
            eprintln!("[storage] failed to resolve app paths: {err}");
            None
        }
    };
    #[cfg(not(desktop))]
    let desktop_paths: Option<tauri_kit::app_paths::AppPaths> = None;
    // Before anything keeps a path of the data folder: what Offsave manages moves into its `app/`. What cannot be
    // moved is used where it is, and a later start tries again
    #[cfg(desktop)]
    let not_moved = desktop_paths.as_ref().and_then(|paths| {
        use tauri_kit::app_paths::layout;
        match layout::move_into_app(paths, &[], layout::alone) {
            Ok(done) if done.left.is_empty() => None,
            Ok(done) => Some(format!("not moved into app/: {:?}", done.left)),
            Err(e) => Some(format!("not moved into app/: {e}")),
        }
    });
    // Held while this process runs: nothing moves under it
    let _in_use = desktop_paths.as_ref().and_then(|paths| {
        tauri_kit::app_paths::layout::hold(paths)
            .map_err(|e| eprintln!("[storage] failed to mark the data folder in use: {e}"))
            .ok()
    });

    // Register single-instance before every other plugin (desktop only; shared helper in tauri-kit).
    let builder = tauri::Builder::default()
        .with_single_instance()
        // Windows: no process starts once a sign-out or shutdown begins (it would show a dialog that holds it up)
        .with_session_end()
        .with_platform(DEFAULT_GLOBAL_NAME, &PlatformInfo::detect())
        .manage(storage::StorageState::new(desktop_paths.clone()))
        .invoke_handler(tauri::generate_handler![
            tauri_kit::commands::open_devtools,
            storage::read_session,
            storage::write_session,
            storage::clear_session,
            storage::read_settings,
            storage::update_settings,
            storage::read_local_state,
            storage::update_local_state,
        ])
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_diag::init(build_diag_config()))
        // The theme shared by the apps (on a phone, pinohub has the files)
        .plugin(tauri_plugin_theme::init(storage::APP_ID))
        // Desktop updater (updater and process plugins). No-op on Android.
        .with_updater();
    let builder = with_shared_plugins(builder);

    // Developer CLI (`3pino-works dev offsave`): local IPC for this user only. Not built into Android.
    #[cfg(any(windows, target_os = "linux"))]
    let builder = builder.plugin(tauri_plugin_dev::init(storage::APP_ID));

    #[cfg(desktop)]
    let builder = match desktop_paths {
        Some(ref paths) => builder.with_window_state_at(paths.window_state_json()),
        None => builder,
    };

    // Saves and quits for an update and restores the windows and screen at the next start (Android saves and goes on
    // until the install replaces the app). After the single-instance and window-state plugins.
    let builder = builder.plugin(tauri_plugin_update_restart::init(storage::APP_ID));

    #[cfg(desktop)]
    let builder = {
        let setup_paths = desktop_paths.clone();
        builder.setup(move |app| {
            use tauri::Manager;
            use tauri_plugin_diag::DiagExt;
            if let Some(line) = &not_moved {
                app.diag().warn("data", line);
            }
            if let Some(paths) = setup_paths {
                storage::cleanup_secret_temps(&paths);
                app.state::<storage::StorageState>()
                    .start_settings_watcher(app.handle().clone(), &paths);
            }
            Ok(())
        })
    };

    #[cfg(target_os = "android")]
    let builder = builder
        .plugin(tauri_plugin_enforcer::init())
        .plugin(tauri_plugin_apk_updater::init())
        .plugin(tauri_plugin_shizuku::init());

    builder
        .run(context())
        .expect("Offsave の起動に失敗しました");
}

#[cfg(test)]
mod tests {
    use tauri::test::{get_ipc_response, mock_builder, INVOKE_KEY};

    /// The screen's tests mock the IPC, so they notice neither a plugin that is not registered on a PC nor a command
    /// the capabilities do not allow. This calls the command the way the screen does.
    #[test]
    fn the_screen_can_ask_pinohub_for_the_server_on_a_pc() {
        // Answer from the variable, not from a Pinohub that runs on this device
        std::env::set_var(
            tauri_plugin_pinohub::ENV_SERVER_URL,
            "http://server.test:8100",
        );
        let app = super::with_shared_plugins(mock_builder())
            .build(super::context())
            .expect("failed to build the app");
        let webview = tauri::WebviewWindowBuilder::new(&app, "main", Default::default())
            .build()
            .expect("failed to open the window");
        let origin = if cfg!(windows) {
            "http://tauri.localhost"
        } else {
            "tauri://localhost"
        };
        let answer = get_ipc_response(
            &webview,
            tauri::webview::InvokeRequest {
                cmd: "plugin:pinohub|server".into(),
                callback: tauri::ipc::CallbackFn(0),
                error: tauri::ipc::CallbackFn(1),
                url: origin.parse().expect("origin"),
                body: tauri::ipc::InvokeBody::default(),
                headers: Default::default(),
                invoke_key: INVOKE_KEY.to_string(),
            },
        )
        .expect("plugin:pinohub|server failed");
        let server: serde_json::Value = answer.deserialize().expect("server");
        assert_eq!(server["url"], "http://server.test:8100");
    }
}
