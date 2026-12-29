//! ⚠️ iOS territory. Everything in this folder is compiled for the iPhone app only
//! (`target_os = "ios"`); Android and the desktop never see it. Shared mobile code
//! lives outside this folder, Android's counterpart is `../android/`. See `MOBILE.md`.

pub mod audio_session;
pub mod backup;
pub mod bars;
pub mod carplay;
pub mod network;
pub mod orientation;
pub mod photos;
pub mod scene;
pub mod screen;
/// The iPad screenshot job's hooks; debug builds only.
#[cfg(debug_assertions)]
pub mod sim_screenshots;
pub mod siri;
pub mod widgets;
