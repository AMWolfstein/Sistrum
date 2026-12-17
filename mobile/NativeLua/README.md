# NativeLua (mobile)

Sistrum's Android sandboxed Lua 5.5.1 state for lyrics and artist artwork provider plugins:
the C bridge (`Sources/NativeLua/NativeLua.c`, public header `include/NativeLua.h`) and the
upstream Lua sources it compiles. Android compiles these files with CMake behind its JNI bridge
(`mobile/androidApp/src/main/cpp/lyrics_plugin_jni.cpp`).

`Sources/NativeLua/lua/` is downloaded when missing and ignored by Git. Run from the repository
root:

```bash
bash scripts/fetch-lua.sh mobile
```

The script downloads the pinned archive from lua.org, verifies its SHA-256 and keeps only the
core and the `base`, `table`, `string` and `math` libraries the sandbox opens. Android CMake runs
it automatically when the sources are missing. The sandbox removes code loading, accepts text
chunks only, caps memory per state and polls the host for cancellation or deadline.

Lua is MIT licensed; see [LICENSE-Lua.txt](LICENSE-Lua.txt).
