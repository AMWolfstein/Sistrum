//! How the service tells the app about what happens on a receiver.

use serde_json::{Value, json};
use std::sync::Arc;

pub(crate) type Emit = Arc<dyn Fn(&str, Value) + Send + Sync>;

/// A `castLog` event: `level` is `debug`, `info` or `warn`. The payload is
/// keyed by the event name so platforms that forward only payloads keep it
/// apart from status snapshots. Never pass file paths.
pub(crate) fn log(emit: &Emit, level: &str, message: impl Into<String>) {
    emit(
        "castLog",
        json!({"castLog": {"level": level, "message": message.into()}}),
    );
}
