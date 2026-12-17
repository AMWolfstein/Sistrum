cmake_minimum_required(VERSION 3.22.1)

# Builds the pinned TagLib 2.3.2 static libraries and the unmodified desktop
# C++ shim. Included by mobile/androidApp/src/main/cpp/CMakeLists.txt.
get_filename_component(MOBILE_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/.." ABSOLUTE)
# The extraction is always build-owned. A command-line TAGLIB_SOURCE is
# overwritten here and is never passed to the script, so an external checkout
# can never be modified or deleted by configure.
set(TAGLIB_SOURCE "${CMAKE_CURRENT_BINARY_DIR}/taglib-src"
    CACHE INTERNAL "Build-owned extracted TagLib source" FORCE)

# Always run the fetch script. It verifies the pinned archive SHA-256 and replaces
# any extracted tree that differs from that archive.
execute_process(
    COMMAND bash "${CMAKE_CURRENT_SOURCE_DIR}/fetch.sh" "${TAGLIB_SOURCE}"
    COMMAND_ERROR_IS_FATAL ANY
)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(BUILD_BINDINGS ON CACHE BOOL "" FORCE)
set(WITH_ZLIB ON CACHE BOOL "" FORCE)
# Sistrum indexes MP3, FLAC, M4A, WAV/AIFF, Ogg Vorbis, Opus, APE, WavPack,
# DSF and DSDIFF only. Leave out TagLib parsers for formats the scanner never
# accepts (WMA/ASF, Matroska, tracker modules, Shorten, TrueAudio).
set(WITH_ASF OFF CACHE BOOL "" FORCE)
set(WITH_MATROSKA OFF CACHE BOOL "" FORCE)
set(WITH_MOD OFF CACHE BOOL "" FORCE)
set(WITH_SHORTEN OFF CACHE BOOL "" FORCE)
set(WITH_TRUEAUDIO OFF CACHE BOOL "" FORCE)
# The static archives are linked into the JNI shared libraries.
set(CMAKE_POSITION_INDEPENDENT_CODE ON CACHE BOOL "" FORCE)
add_subdirectory("${TAGLIB_SOURCE}" "${CMAKE_CURRENT_BINARY_DIR}/taglib")

add_library(NativeTagLib STATIC Sources/NativeTagLib/Properties.cpp)
set_target_properties(NativeTagLib PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_compile_definitions(NativeTagLib PRIVATE TAGLIB_STATIC)
target_compile_features(NativeTagLib PRIVATE cxx_std_17)

# Compile TagLib, its C binding and the desktop shim for size with per-function
# sections, and let the linker discard everything the app never calls.
foreach(taglib_target tag tag_c NativeTagLib)
    target_compile_options(${taglib_target} PRIVATE
        -Oz -ffunction-sections -fdata-sections -fvisibility=hidden)
endforeach()
target_include_directories(NativeTagLib
    PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/Sources/NativeTagLib/include"
    PRIVATE "${TAGLIB_SOURCE}/taglib"
            "${TAGLIB_SOURCE}/taglib/toolkit"
            "${TAGLIB_SOURCE}/taglib/ape"
            "${TAGLIB_SOURCE}/taglib/flac"
            "${TAGLIB_SOURCE}/taglib/mp4"
            "${TAGLIB_SOURCE}/taglib/ogg"
            "${TAGLIB_SOURCE}/taglib/ogg/opus"
            "${TAGLIB_SOURCE}/taglib/ogg/vorbis"
            "${TAGLIB_SOURCE}/taglib/riff"
            "${TAGLIB_SOURCE}/taglib/riff/aiff"
            "${TAGLIB_SOURCE}/taglib/riff/wav"
            "${TAGLIB_SOURCE}/taglib/dsf"
            "${TAGLIB_SOURCE}/taglib/dsdiff"
            "${TAGLIB_SOURCE}/taglib/wavpack"
            "${CMAKE_CURRENT_BINARY_DIR}/taglib"
            "${CMAKE_CURRENT_BINARY_DIR}/taglib/taglib"
            "${TAGLIB_SOURCE}/bindings/c"
)
target_link_libraries(NativeTagLib PRIVATE tag)
