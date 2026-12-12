cmake_minimum_required(VERSION 3.22.1)
project(airmedy_player LANGUAGES C CXX)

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
add_library(airmedy_lyrics SHARED lyrics_plugin_jni.cpp "${NATIVE_LUA}/NativeLua.c" ${LUA_SOURCES})
target_include_directories(airmedy_lyrics PRIVATE "${NATIVE_LUA}/include" "${LUA_ROOT}")

# Pinned TagLib 2.3.2 plus the unmodified desktop shim. The same project builds
# the host parity library and the phone library.
add_subdirectory("${MOBILE_ROOT}/NativeTagLib" "${CMAKE_CURRENT_BINARY_DIR}/native-taglib")
add_library(airmedy_tags SHARED taglib_jni.cpp)
target_include_directories(airmedy_tags PRIVATE
    "${TAGLIB_SOURCE}/bindings/c"
    "${TAGLIB_SOURCE}/taglib"
    "${TAGLIB_SOURCE}/taglib/toolkit"
    "${CMAKE_CURRENT_BINARY_DIR}/native-taglib/taglib"
    "${CMAKE_CURRENT_BINARY_DIR}/native-taglib/taglib/taglib")
target_link_libraries(airmedy_tags PRIVATE NativeTagLib tag_c z)
target_compile_features(airmedy_tags PRIVATE cxx_std_17)

if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(airmedy_lyrics PRIVATE ${JNI_INCLUDE_DIRS})
    target_include_directories(airmedy_tags PRIVATE ${JNI_INCLUDE_DIRS})
    set(FF "${MOBILE_ROOT}/build/parity/deps/ffmpeg")
    if(NOT EXISTS "${FF}/lib/libavformat.a")
        execute_process(COMMAND bash "${MOBILE_ROOT}/tools/parity/build.sh" COMMAND_ERROR_IS_FATAL ANY)
    endif()
    add_library(airmedy_player SHARED ../../test/cpp/offline_output.cpp ../../test/cpp/audio_vectors.cpp)
    target_include_directories(airmedy_player PRIVATE . ${JNI_INCLUDE_DIRS} "${FF}/include")
    target_compile_features(airmedy_player PRIVATE cxx_std_17)
    foreach(lib avformat avcodec swresample avutil)
        target_link_libraries(airmedy_player PRIVATE "${FF}/lib/lib${lib}.a")
    endforeach()
    target_link_libraries(airmedy_player PRIVATE atomic pthread)
    target_link_options(airmedy_player PRIVATE -Wl,--no-undefined)
    return()
endif()
target_compile_options(airmedy_lyrics PRIVATE -Oz -ffunction-sections -fdata-sections -fvisibility=hidden)
target_link_options(airmedy_lyrics PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
target_link_libraries(airmedy_lyrics m)
target_compile_options(airmedy_tags PRIVATE -Oz -ffunction-sections -fdata-sections -fvisibility=hidden)
target_link_options(airmedy_tags PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)

set(FFMPEG_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}")
set(FFMPEG_INCLUDE "${CMAKE_CURRENT_SOURCE_DIR}/../../../build/ffmpeg/include")

if(NOT EXISTS "${FFMPEG_INCLUDE}/libavcodec/avcodec.h")
    message(FATAL_ERROR "FFmpeg artifacts are missing. Run: bash scripts/build-ffmpeg-android.sh ${ANDROID_ABI}")
endif()

foreach(library avutil swresample avcodec avformat)
    add_library(${library} SHARED IMPORTED)
    set_target_properties(${library} PROPERTIES IMPORTED_LOCATION "${FFMPEG_ROOT}/lib${library}.so")
endforeach()

add_library(airmedy_player SHARED ffmpeg_player.cpp)
target_compile_features(airmedy_player PRIVATE cxx_std_17)
target_include_directories(airmedy_player PRIVATE "${FFMPEG_INCLUDE}")
target_compile_options(airmedy_player PRIVATE -Oz -ffunction-sections -fdata-sections)
target_link_options(airmedy_player PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
target_link_libraries(airmedy_player avformat avcodec swresample avutil aaudio android log)
