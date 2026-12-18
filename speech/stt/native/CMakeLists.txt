cmake_minimum_required(VERSION 3.22.1)
project(cohere_jni CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# transcribe.cpp is built separately with its own CMake project (see
# scripts/build-native.sh). This project only builds the small JNI wrapper and
# links it against those static archives.
if(NOT TRANSCRIBE_LIB_DIR)
    message(FATAL_ERROR "TRANSCRIBE_LIB_DIR must point to the transcribe.cpp build directory")
endif()
if(NOT TRANSCRIBE_INCLUDE_DIR)
    set(TRANSCRIBE_INCLUDE_DIR "${CMAKE_CURRENT_LIST_DIR}/../../engines/transcribe.cpp/include")
endif()

add_library(cohere_jni SHARED cohere_jni.cpp)
target_include_directories(cohere_jni PRIVATE "${TRANSCRIBE_INCLUDE_DIR}")

if(ANDROID)
    # jni.h comes from the NDK sysroot.
    target_link_options(cohere_jni PRIVATE "-Wl,--exclude-libs,ALL")
    target_compile_options(cohere_jni PRIVATE -O3 -fvisibility=hidden -ffunction-sections -fdata-sections)
else()
    if(NOT JAVA_INCLUDE_PATH)
        message(FATAL_ERROR "JAVA_INCLUDE_PATH must point to <jdk>/include")
    endif()
    target_include_directories(cohere_jni PRIVATE "${JAVA_INCLUDE_PATH}")
    if(JAVA_INCLUDE_PATH2)
        target_include_directories(cohere_jni PRIVATE "${JAVA_INCLUDE_PATH2}")
    endif()
    target_compile_options(cohere_jni PRIVATE -O3 -fvisibility=hidden)
    target_link_options(cohere_jni PRIVATE "-Wl,--gc-sections")
endif()

set(_transcribe_archive "${TRANSCRIBE_LIB_DIR}/src/libtranscribe.a")
set(_ggml_archive "${TRANSCRIBE_LIB_DIR}/ggml/src/libggml.a")
set(_ggml_cpu_archive "${TRANSCRIBE_LIB_DIR}/ggml/src/libggml-cpu.a")
set(_ggml_base_archive "${TRANSCRIBE_LIB_DIR}/ggml/src/libggml-base.a")
foreach(_archive IN ITEMS "${_transcribe_archive}" "${_ggml_archive}" "${_ggml_cpu_archive}" "${_ggml_base_archive}")
    if(NOT EXISTS "${_archive}")
        message(FATAL_ERROR "Missing static archive: ${_archive} (build transcribe.cpp first)")
    endif()
endforeach()

target_link_libraries(cohere_jni PRIVATE
    "${_transcribe_archive}"
    "${_ggml_archive}"
    "${_ggml_cpu_archive}"
    "${_ggml_base_archive}"
)
if(ANDROID)
    target_link_libraries(cohere_jni PRIVATE dl m log)
else()
    target_link_libraries(cohere_jni PRIVATE dl m pthread)
endif()
