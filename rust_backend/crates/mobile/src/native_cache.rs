//! Cache traversal, reference lookup and eviction execute on the native worker.
//! Child directory descriptors never follow symlinks, including during races.
mod unix;

pub(crate) fn execute(
    request: &serde_json::Value,
    check: &dyn Fn() -> Result<(), String>,
) -> Result<serde_json::Value, String> {
    unix::execute(request, check)
}
