cmake_minimum_required(VERSION 3.22.1)
project(sistrum_player LANGUAGES C CXX)

get_filename_component(MOBILE_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
set(NATIVE_LUA "${MOBILE_ROOT}/NativeLua/Sources/NativeLua")
set(LUA_ROOT "${NATIVE_LUA}")
if(NOT EXISTS "${LUA_ROOT}/lua/lapi.c")
    execute_process(
        COMMAND bash "${MOBILE_ROOT}/../scripts/fetch-lua.sh" mobile "${LUA_ROOT}/lua"
        COMMAND_ERROR_IS_FATAL ANY
    )
endif()
file(GLOB LUA_SOURCES CONFIGURE_DEPENDS "${LUA_ROOT}/lua/*.c")
add_library(sistrum_lyrics SHARED lyrics_plugin_jni.cpp "${NATIVE_LUA}/NativeLua.c" ${LUA_SOURCES})
target_include_directories(sistrum_lyrics PRIVATE "${NATIVE_LUA}/include" "${LUA_ROOT}")

# Pinned TagLib 2.3.2 plus the unmodified desktop shim. The same project builds
# the host parity library and the phone library.
add_subdirectory("${MOBILE_ROOT}/NativeTagLib" "${CMAKE_CURRENT_BINARY_DIR}/native-taglib")
add_library(sistrum_tags SHARED taglib_jni.cpp)
target_include_directories(sistrum_tags PRIVATE
    "${TAGLIB_SOURCE}/bindings/c"
    "${TAGLIB_SOURCE}/taglib"
    "${TAGLIB_SOURCE}/taglib/toolkit"
    "${CMAKE_CURRENT_BINARY_DIR}/native-taglib/taglib"
    "${CMAKE_CURRENT_BINARY_DIR}/native-taglib/taglib/taglib")
# The descriptor path builds each format's File class over a stream.
foreach(format ape dsdiff dsf flac mp4 mpeg mpeg/id3v2 ogg ogg/opus ogg/vorbis riff riff/aiff riff/wav wavpack)
    target_include_directories(sistrum_tags PRIVATE "${TAGLIB_SOURCE}/taglib/${format}")
endforeach()
target_link_libraries(sistrum_tags PRIVATE NativeTagLib tag_c z)
target_compile_features(sistrum_tags PRIVATE cxx_std_17)

# On-device analysis: the unmodified desktop NativeAnalysis sources (byte-identical
# to e03ae81) behind a small JNI wrapper, linked statically to the pinned FFmpeg
# 9.1 analysis build, aubio 0.4.9 and FFTW 3.3.11. The original header leaves
# AVChannelLayout locals uninitialized before av_channel_layout_copy(); zero
# initialization is the same build adaptation the T001 host harness uses. No
# source is changed.
set(NATIVE_ANALYSIS "${MOBILE_ROOT}/NativeAnalysis/Sources/NativeAnalysis")
if(ANDROID)
    set(ANALYSIS_DEPS "${MOBILE_ROOT}/build/analysis-android/${ANDROID_ABI}")
    if(NOT EXISTS "${ANALYSIS_DEPS}/ffmpeg/lib/libavfilter.a"
            OR NOT EXISTS "${ANALYSIS_DEPS}/aubio/lib/libaubio.a"
            OR NOT EXISTS "${ANALYSIS_DEPS}/fftw/lib/libfftw3f.a")
        execute_process(
            COMMAND bash "${MOBILE_ROOT}/NativeAnalysis/build-android.sh" "${ANDROID_ABI}"
            COMMAND_ERROR_IS_FATAL ANY
        )
    endif()
else()
    set(ANALYSIS_DEPS "${MOBILE_ROOT}/build/parity/deps")
    if(NOT EXISTS "${ANALYSIS_DEPS}/ffmpeg/lib/libavfilter.a"
            OR NOT EXISTS "${ANALYSIS_DEPS}/aubio/lib/libaubio.a"
            OR NOT EXISTS "${ANALYSIS_DEPS}/fftw/lib/libfftw3f.a")
        execute_process(COMMAND bash "${MOBILE_ROOT}/tools/parity/build.sh" COMMAND_ERROR_IS_FATAL ANY)
    endif()
endif()
add_library(sistrum_analysis SHARED
    analysis_jni.c
    "${NATIVE_ANALYSIS}/bridge.c"
    "${NATIVE_ANALYSIS}/ffmpeg_shared_mu.c")
set_target_properties(sistrum_analysis PROPERTIES C_STANDARD 11 C_STANDARD_REQUIRED ON)
# SAF input: the bridge's file open reads the granted descriptor instead of
# reopening its /proc path (denied on a device). The source stays unchanged.
set_source_files_properties("${NATIVE_ANALYSIS}/bridge.c" PROPERTIES COMPILE_OPTIONS
    "-DAIRMEDY_REDIRECT_AVFORMAT_INPUT;-include;${CMAKE_CURRENT_SOURCE_DIR}/descriptor_input.h")
target_include_directories(sistrum_analysis PRIVATE
    "${NATIVE_ANALYSIS}/include"
    "${NATIVE_ANALYSIS}"
    "${ANALYSIS_DEPS}/ffmpeg/include"
    "${ANALYSIS_DEPS}/aubio/include")
target_compile_options(sistrum_analysis PRIVATE -Oz -ffunction-sections -fdata-sections -fvisibility=hidden -ftrivial-auto-var-init=zero)
target_link_libraries(sistrum_analysis PRIVATE
    -Wl,--start-group
    "${ANALYSIS_DEPS}/ffmpeg/lib/libavfilter.a"
    "${ANALYSIS_DEPS}/ffmpeg/lib/libavformat.a"
    "${ANALYSIS_DEPS}/ffmpeg/lib/libavcodec.a"
    "${ANALYSIS_DEPS}/ffmpeg/lib/libswresample.a"
    "${ANALYSIS_DEPS}/ffmpeg/lib/libavutil.a"
    -Wl,--end-group
    "${ANALYSIS_DEPS}/aubio/lib/libaubio.a"
    "${ANALYSIS_DEPS}/fftw/lib/libfftw3f.a"
    m dl)
target_link_options(sistrum_analysis PRIVATE -Wl,--exclude-libs,ALL -Wl,--no-undefined)

if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(sistrum_lyrics PRIVATE ${JNI_INCLUDE_DIRS})
    target_include_directories(sistrum_tags PRIVATE ${JNI_INCLUDE_DIRS})
    target_include_directories(sistrum_analysis PRIVATE ${JNI_INCLUDE_DIRS})
    target_link_libraries(sistrum_analysis PRIVATE pthread)
    set(FF "${MOBILE_ROOT}/build/parity/deps/ffmpeg")
    if(NOT EXISTS "${FF}/lib/libavformat.a")
        execute_process(COMMAND bash "${MOBILE_ROOT}/tools/parity/build.sh" COMMAND_ERROR_IS_FATAL ANY)
    endif()
    add_library(sistrum_player SHARED ../../test/cpp/offline_output.cpp ../../test/cpp/audio_vectors.cpp)
    target_include_directories(sistrum_player PRIVATE . ${JNI_INCLUDE_DIRS} "${FF}/include")
    target_compile_features(sistrum_player PRIVATE cxx_std_17)
    foreach(lib avformat avcodec swresample avutil)
        target_link_libraries(sistrum_player PRIVATE "${FF}/lib/lib${lib}.a")
    endforeach()
    target_link_libraries(sistrum_player PRIVATE atomic pthread)
    target_link_options(sistrum_player PRIVATE -Wl,--no-undefined)
    return()
endif()
target_compile_options(sistrum_lyrics PRIVATE -Oz -ffunction-sections -fdata-sections -fvisibility=hidden)
target_link_options(sistrum_lyrics PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384)
target_link_libraries(sistrum_lyrics m)
target_compile_options(sistrum_tags PRIVATE -Oz -ffunction-sections -fdata-sections -fvisibility=hidden)
target_link_options(sistrum_tags PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384)
target_compile_options(sistrum_analysis PRIVATE -fno-asynchronous-unwind-tables -fno-unwind-tables)
target_link_options(sistrum_analysis PRIVATE -Wl,--gc-sections -Wl,--no-eh-frame-hdr -Wl,-z,max-page-size=16384)

set(FFMPEG_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}")
set(FFMPEG_INCLUDE "${CMAKE_CURRENT_SOURCE_DIR}/../../../build/ffmpeg/include")

if(NOT EXISTS "${FFMPEG_INCLUDE}/libavcodec/avcodec.h")
    message(FATAL_ERROR "FFmpeg artifacts are missing. Run: bash scripts/build-ffmpeg-android.sh ${ANDROID_ABI}")
endif()

foreach(library avutil swresample avcodec avformat)
    add_library(${library} SHARED IMPORTED)
    set_target_properties(${library} PROPERTIES IMPORTED_LOCATION "${FFMPEG_ROOT}/lib${library}.so")
endforeach()

add_library(sistrum_player SHARED ffmpeg_player.cpp)
target_compile_features(sistrum_player PRIVATE cxx_std_17)
target_include_directories(sistrum_player PRIVATE "${FFMPEG_INCLUDE}")
target_compile_options(sistrum_player PRIVATE -Oz -ffunction-sections -fdata-sections -fvisibility=hidden)
target_link_options(sistrum_player PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384)
target_link_libraries(sistrum_player avformat avcodec swresample avutil aaudio android log)
