"""Small local implementation/review cards; no new skill or model dependencies."""
PROFILES={
 'javascript':'Validate external inputs, handle rejected promises, avoid shared mutable state and unsafe dynamic code; use existing package scripts and test runtime behavior.',
 'typescript':'Use explicit boundary validation, discriminated unions and strict null handling; avoid unsafe casts and verify async error paths.',
 'go':'Propagate errors and context cancellation; define goroutine ownership, close resources and test with race detection when available.',
 'swift':'Respect actor isolation, ownership and cancellation; avoid force unwraps and test lifecycle.',
 'csharp':'Use explicit nullable contracts, disposal, cancellation and async error handling.',
 'ruby':'Validate external inputs, preserve exception context and test public behavior.',
 'php':'Validate inputs and types, use safe parameterized queries, handle errors explicitly.',
 'dart':'Prefer explicit async ownership, cancel subscriptions/timers, guard post-dispose callbacks, propagate errors, avoid main-isolate blocking. Use existing state and public seams.',
 'flutter':'Preserve state identity and accessibility; avoid rebuilds and work in build(); measure rendering before optimizing. Test user behavior and disposed widgets.',
 'cpp':'Use RAII and explicit lifetimes; validate sizes, conversions, bounds and error paths. State lock order and thread ownership; avoid unsafe shared pointers, use-after-free and unchecked native errors.',
 'kotlin':'Bind work to Android lifecycle, cancel structured coroutines, avoid blocking main thread; preserve permission and process-restoration behavior.',
 'rust':'Prefer ownership and Result; justify unsafe invariants, FFI lifetimes, Send/Sync and panic containment.',
 'python':'Use explicit subprocess argv, bounded I/O, exceptions with context and deterministic fixtures; no ad-hoc parser when existing tools suffice.',
 'lua':'Treat scripts as untrusted. Expose least-privilege host APIs, constrain execution/memory/network and data sizes, isolate errors and states; verify API version and update rollback. Do not assume a Lua VM supplies a sandbox automatically.',
 'sqlite':'Preserve transactions, schema invariants, cross-language types, indexes and recovery. Test fresh/reopened DB, rollback and concurrent operations.',
 'build':'Pin and verify dependencies and ABI, avoid duplicate native libraries or unapproved toolchains, preserve normal incremental build and reproducible inputs.',
 'ffi':'Define ABI, handle/buffer ownership, callback thread and lifetime, error codes, cancellation and teardown order. No callbacks into disposed Dart/JNI objects; test malformed inputs and repeated lifecycle.',
 'native_audio':'No allocation, blocking I/O, Dart/JNI calls or unsafe locks in real-time callbacks. Prove sample/channel/format contracts, underruns, queue transitions and teardown off the callback; isolate FFmpeg process-global state. Measure on real hardware when required.',
 'metadata':'Read/write/re-read tags on fixtures, preserve unrelated fields, Unicode, artwork, ReplayGain and audio payload integrity. Test malformed formats, write failure, concurrent playback and explicit resource disposal.',
}
def select_profiles(task,langs):
    keys=set(langs)&set(PROFILES); task=task or {}
    text=' '.join([task.get('title',''),*task.get('scope',[])]).casefold()
    if any(x in text for x in ('ffi','jni','uniffi','native bridge')) or {'cpp','dart'}<=keys or {'cpp','kotlin'}<=keys: keys.add('ffi')
    if any(x in text for x in ('ffaudio','ffmpeg','oboe','playback','audio engine','automix','equalizer')) and keys&{'cpp','dart','kotlin','rust'}: keys.update(('native_audio','ffi'))
    if any(x in text for x in ('taglib','metadata','tag_editor','tag editor')): keys.add('metadata')
    if any(x in text for x in ('lua','extension sandbox')): keys.add('lua')
    if any(x in text for x in ('sqlite','database','schema')): keys.add('sqlite')
    if any(x in text for x in ('cmakelists','gradle','pubspec','cargo.toml')): keys.add('build')
    return {k:PROFILES[k] for k in sorted(keys)}
