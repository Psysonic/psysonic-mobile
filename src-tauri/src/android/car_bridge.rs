//! Android Auto with the app closed: the car's service (`PsysonicAutoService`) reads the
//! library index through the Rust core (`car_library`). There is no activity then, so neither
//! Tauri nor tao has started and nothing here may need them, `ndk-context` or HTTPS: only the
//! library store, opened for reading only beside whatever the app does with the same file.

use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};

use jni::errors::LogErrorAndDefault;
use jni::objects::{JObject, JString};
use jni::EnvUnowned;
use psysonic_library::LibraryStore;
use serde_json::{json, Value};

use crate::car_library::{Failure, KeptReader, Reader};

/// The index below the app's data folder.
const LIBRARY: &str = "databases/library/library.sqlite";

static READER: KeptReader = KeptReader::new();

fn answer(data_dir: &Path, name: &str, args: &Value) -> Result<Value, Failure> {
    if name == "close" {
        READER.close();
        return Ok(Value::Null);
    }
    let path = data_dir.join(LIBRARY);
    let file = std::fs::metadata(&path).map_err(|_| Failure::Other("no library yet".into()))?;
    let open = || Ok(Reader::new(LibraryStore::open_read_only(&path)?));
    READER.answer((file.dev(), file.ino()), open, data_dir, name, args)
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
                Err(e) => json!({ "error": e.message() }),
            };
            Ok(env.new_string(reply.to_string())?.into())
        })
        .resolve::<LogErrorAndDefault>()
}
