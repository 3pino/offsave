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
    "grayscale",
    "set_grayscale",
    "set_grayscale_app",
    "set_grayscale_break",
];

fn main() {
    tauri_plugin::Builder::new(COMMANDS)
        .android_path("android")
        .build();
}
