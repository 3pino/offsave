//! offsave の共通部分。サーバーが使う（Android の Kotlin 版は、型と判定を移植したもの）。

pub mod engine;
pub mod intervals;
pub mod model;
pub mod protocol;
pub mod time;

/// ミリ秒（Unix 時刻・長さの両方に使う）。
pub type Ms = i64;
