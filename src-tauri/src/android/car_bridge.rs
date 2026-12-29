//! Android Auto with the app closed: the car's service (`PsysonicAutoService`) reads the
//! library index through the Rust core (`car_library`). There is no activity then, so neither
//! Tauri nor tao has started and nothing here may need them, `ndk-context` or HTTPS: only the
//! library store, opened for reading only beside whatever the app does with the same file.

use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};

use jni::errors::LogErrorAndDefault;
use jni::objects::{JObject, JString};
use jni::EnvUnowned;
use psysonic_library::LibraryStore;
use serde_json::{json, Value};

use crate::car_library::{self, Reader};

/// The index below the app's data folder.
const LIBRARY: &str = "databases/library/library.sqlite";

/// The open reader and the file it reads (device, inode): restoring a backup puts another
/// file in the same place.
static READER: Mutex<Option<((u64, u64), Arc<Reader>)>> = Mutex::new(None);

fn slot() -> MutexGuard<'static, Option<((u64, u64), Arc<Reader>)>> {
    READER
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

/// The reader for the file that is there now. The lock is held for opening alone, so a quick
/// list does not wait for a slow one.
fn reader(data_dir: &Path) -> Result<Arc<Reader>, String> {
    let path = data_dir.join(LIBRARY);
    let file = std::fs::metadata(&path).map_err(|_| "no library yet".to_string())?;
    let file = (file.dev(), file.ino());
    let mut slot = slot();
    if let Some((open, reader)) = slot.as_ref() {
        if *open == file {
            return Ok(reader.clone());
        }
    }
    *slot = None;
    let reader = Arc::new(Reader::new(LibraryStore::open_read_only(&path)?));
    *slot = Some((file, reader.clone()));
    Ok(reader)
}

fn answer(data_dir: &Path, name: &str, args: &Value) -> Result<Value, String> {
    if name == "close" {
        *slot() = None;
        return Ok(Value::Null);
    }
    let reader = reader(data_dir)?;
    let result = car_library::answer(&reader, data_dir, name, args);
    if result.is_err() {
        // Whatever went wrong with the file, the next question opens it anew.
        *slot() = None;
    }
    result
}

/// `PsysonicCarLibrary.ask(dataDir, name, argsJson)`: `{"ok": result}` or `{"error": message}`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_psysonic_player_PsysonicCarLibrary_ask<'caller>(
    mut unowned_env: EnvUnowned<'caller>,
    _this: JObject<'caller>,
    data_dir: JString<'caller>,
    name: JString<'caller>,
    args: JString<'caller>,
) -> JObject<'caller> {
    unowned_env
        .with_env(|env| -> jni::errors::Result<JObject<'caller>> {
            let data_dir = PathBuf::from(data_dir.try_to_string(env)?);
            let name = name.try_to_string(env)?;
            let args: Value =
                serde_json::from_str(&args.try_to_string(env)?).unwrap_or(Value::Null);
            let reply = match answer(&data_dir, &name, &args) {
                Ok(v) => json!({ "ok": v }),
                Err(e) => json!({ "error": e }),
            };
            Ok(env.new_string(reply.to_string())?.into())
        })
        .resolve::<LogErrorAndDefault>()
}
