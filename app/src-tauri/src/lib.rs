mod storage;

use tauri_kit::{
    platform::{PlatformInfo, DEFAULT_GLOBAL_NAME},
    BuilderExt,
};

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

    // Register single-instance before every other plugin (desktop only; shared helper in tauri-kit).
    let builder = tauri::Builder::default()
        .with_single_instance()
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
        // Desktop updater (updater and process plugins). No-op on Android.
        .with_updater();

    #[cfg(desktop)]
    let builder = match desktop_paths {
        Some(ref paths) => builder.with_window_state_at(paths.window_state_json()),
        None => builder,
    };

    #[cfg(desktop)]
    let builder = {
        let setup_paths = desktop_paths.clone();
        builder.setup(move |app| {
            use tauri::Manager;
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
        .plugin(tauri_plugin_shizuku::init())
        .plugin(tauri_plugin_pinohub::init());

    builder
        .run(tauri::generate_context!())
        .expect("Offsave の起動に失敗しました");
}
