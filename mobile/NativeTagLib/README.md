# NativeTagLib (Android/host)

TagLib 2.3.2 is fetched from https://taglib.org/releases/taglib-2.3.2.tar.gz and
verified against SHA-256
`3ca2d8afaa7f1cf7f6ed10e511ebc368bfacd6dcaa3dbfa690b89e502e8963dc` before it is
built. The archive stays in `mobile/build/taglib-cache/`, which is ignored by
Git; extracted sources stay in the CMake build tree.

`fetch.sh` is also called by CMake, so a clean Android or host build needs no
manual step. CMake builds the static TagLib core and C bindings, then compiles
the unmodified shim `Sources/NativeTagLib/Properties.cpp`. The Android JNI
bridge (`mobile/androidApp/src/main/cpp/taglib_jni.cpp`) is the only new native
code; it calls the pinned shim's `sistrum_bit_depth`, `sistrum_codec` and
`sistrum_set_picture` functions and reads tags with the official TagLib C API.

The host gate builds the same files through the app's CMake project, so the
parity tests exercise the exact shim that ships on the phone. TagLib needs
CMake and a C++17 compiler; the host additionally needs zlib headers.

TagLib is dual licensed under LGPL 2.1 / MPL 1.1. The upstream source files
retain their notices, and the three upstream licence texts are kept beside this
file for the About screen and the final cleanup gate:

- `COPYING.LGPL`
- `COPYING.MPL`
- `COPYING.UTFCPP`
