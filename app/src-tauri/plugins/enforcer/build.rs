// コマンドの実体は Kotlin（android/）にある。ここでは権限の生成だけをする
const COMMANDS: &[&str] = &[
    "configure",
    "clear",
    "status",
    "open_notification_settings",
    "open_android_setting",
    "take_settings_request",
    "installed_apps",
    "app_icon",
];

fn main() {
    tauri_plugin::Builder::new(COMMANDS)
        .android_path("android")
        .build();
}
