cmake_minimum_required(VERSION 3.22.1)
project(mornye_engine LANGUAGES C CXX)

include(FetchContent)

# The shared FFmpeg of the ffmpeg-kit-audio AAR, extracted and checksum-checked by build.gradle.
# These libraries are linked here and packaged only by the AAR itself.
if(NOT FFMPEG_LIB_DIR)
    message(FATAL_ERROR "FFMPEG_LIB_DIR is not set; build through Gradle")
endif()
set(FFMPEG_DIR "${FFMPEG_LIB_DIR}/${ANDROID_ABI}")
set(FFMPEG_LIBS)
foreach(name avfilter avformat avcodec swresample avutil)
    if(NOT EXISTS "${FFMPEG_DIR}/lib${name}.so")
        message(FATAL_ERROR "The ffmpeg-kit-audio AAR has no lib${name}.so for ${ANDROID_ABI}")
    endif()
    list(APPEND FFMPEG_LIBS "-l${name}")
endforeach()

# FFaudio 4.3, vendored with local patches (see UPSTREAM.md). SDL, threads_win32, chaos and the
# Chromaprint fingerprint are left out.
set(FFAUDIO_SOURCES
    ffaudio play_options filters metadata loudness gain_cache gain_scan network input ogg_chain
    playlist playlist_list play_queue text_list cue meters picture decoder waveform lyrics numbers
    events track output mixer output_app filtergraph packet_queue_utils sample_ring decoder_utils
    threads_posix)
list(TRANSFORM FFAUDIO_SOURCES PREPEND "${CMAKE_CURRENT_SOURCE_DIR}/ffaudio/lib/")
list(TRANSFORM FFAUDIO_SOURCES APPEND ".c")

# mornye_net.c sees the opens and reads of the tracks (see --wrap below)
add_library(ffaudio SHARED ${FFAUDIO_SOURCES} bridge/mornye_net.c)
set_target_properties(ffaudio PROPERTIES C_STANDARD 99 C_EXTENSIONS ON C_VISIBILITY_PRESET hidden)
# FFAUDIO_SHARED_FFMPEG: FFmpegKit owns the log level, the log callback and the network setup of the shared FFmpeg
target_compile_definitions(ffaudio PRIVATE FFAUDIO_BUILDING FFAUDIO_SHARED_FFMPEG)
target_compile_options(ffaudio PRIVATE -fno-math-errno)
target_include_directories(ffaudio PUBLIC ffaudio/lib ffmpeg)
target_link_directories(ffaudio PRIVATE "${FFMPEG_DIR}")
target_link_libraries(ffaudio PRIVATE ${FFMPEG_LIBS} m dl)
target_link_options(ffaudio PRIVATE
    "-Wl,--no-undefined"
    "-Wl,-z,max-page-size=16384"
    "-Wl,--wrap=av_read_frame"
    "-Wl,--wrap=avformat_open_input"
    "-Wl,--wrap=avformat_find_stream_info"
    "-Wl,--wrap=avformat_seek_file"
    "-Wl,--wrap=avformat_close_input"
    "-Wl,-Map=${CMAKE_CURRENT_BINARY_DIR}/ffaudio.map")

# Immutable release plus checksum, the same pin as the app's native build.
set(OBOE_URL https://github.com/google/oboe/archive/refs/tags/1.11.2.tar.gz)
FetchContent_Declare(oboe
    URL ${OBOE_URL}
    URL_HASH SHA256=fcd94c23221770dd720c458c0f49794c4adbb94568ccdf5aaa05a3bcb1e46bf6)
FetchContent_MakeAvailable(oboe)

add_library(mornye_engine SHARED
    bridge/mornye_engine.cpp
    bridge/mornye_engine_jni.cpp
    bridge/ffmpeg_version_check.c)
target_compile_features(mornye_engine PRIVATE cxx_std_17)
target_compile_options(mornye_engine PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
target_link_directories(mornye_engine PRIVATE "${FFMPEG_DIR}")
target_link_libraries(mornye_engine PRIVATE ffaudio oboe ${FFMPEG_LIBS} log)
target_link_options(mornye_engine PRIVATE
    "-Wl,--no-undefined"
    "-Wl,--gc-sections"
    "-Wl,-z,max-page-size=16384"
    "-Wl,--version-script,${CMAKE_CURRENT_SOURCE_DIR}/bridge/mornye_engine.map"
    "-Wl,-Map=${CMAKE_CURRENT_BINARY_DIR}/mornye_engine.map")
