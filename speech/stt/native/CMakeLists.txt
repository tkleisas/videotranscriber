cmake_minimum_required(VERSION 3.22.1)
project(cohere_jni CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# transcribe.cpp is built separately with its own CMake project (see
# scripts/build-native.sh / build-native.ps1). This project only builds the
# small JNI wrapper and links it against those static archives.
if(NOT TRANSCRIBE_LIB_DIR)
    message(FATAL_ERROR "TRANSCRIBE_LIB_DIR must point to the transcribe.cpp build directory")
endif()
if(NOT TRANSCRIBE_INCLUDE_DIR)
    set(TRANSCRIBE_INCLUDE_DIR "${CMAKE_CURRENT_LIST_DIR}/../../engines/transcribe.cpp/include")
endif()

add_library(cohere_jni SHARED cohere_jni.cpp)
target_include_directories(cohere_jni PRIVATE "${TRANSCRIBE_INCLUDE_DIR}")
target_compile_definitions(cohere_jni PRIVATE TRANSCRIBE_STATIC)

if(ANDROID)
    # jni.h comes from the NDK sysroot.
    target_link_options(cohere_jni PRIVATE "-Wl,--exclude-libs,ALL")
    target_compile_options(cohere_jni PRIVATE -O3 -fvisibility=hidden -ffunction-sections -fdata-sections)
elseif(MSVC)
    target_include_directories(cohere_jni PRIVATE "${JAVA_INCLUDE_PATH}")
    if(JAVA_INCLUDE_PATH2)
        target_include_directories(cohere_jni PRIVATE "${JAVA_INCLUDE_PATH2}")
    endif()
    target_compile_options(cohere_jni PRIVATE /O2)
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

# Static archive names differ between single-config Unix builds (libX.a) and
# multi-config Windows builds (X.lib, possibly under a Release/ subdirectory).
function(resolve_archive OUT_VAR)
    set(_candidates "")
    foreach(_name IN LISTS ARGN)
        list(APPEND _candidates
            "${TRANSCRIBE_LIB_DIR}/${_name}"
            "${TRANSCRIBE_LIB_DIR}/Release/${_name}"
            "${TRANSCRIBE_LIB_DIR}/Debug/${_name}")
    endforeach()
    foreach(_candidate IN LISTS _candidates)
        if(EXISTS "${_candidate}")
            set(${OUT_VAR} "${_candidate}" PARENT_SCOPE)
            return()
        endif()
    endforeach()
    # Recursive fallback for multi-config generators: each target puts its
    # archive into its own binary dir, e.g. ggml/src/Release/ggml.lib.
    foreach(_name IN LISTS ARGN)
        get_filename_component(_file_name "${_name}" NAME)
        file(GLOB_RECURSE _found "${TRANSCRIBE_LIB_DIR}/*${_file_name}")
        if(_found)
            list(GET _found 0 _first)
            set(${OUT_VAR} "${_first}" PARENT_SCOPE)
            return()
        endif()
    endforeach()
    message(FATAL_ERROR "Missing static archive for ${OUT_VAR}; tried: ${_candidates} (build transcribe.cpp first)")
endfunction()

resolve_archive(_transcribe_archive
    src/libtranscribe.a src/transcribe.lib src/libtranscribe.lib)
resolve_archive(_ggml_archive
    ggml/src/libggml.a ggml/src/ggml.lib ggml/src/libggml.lib)
resolve_archive(_ggml_cpu_archive
    ggml/src/libggml-cpu.a ggml/src/ggml-cpu.lib ggml/src/libggml-cpu.lib
    ggml/src/ggml-cpu/libggml-cpu.a ggml/src/ggml-cpu/ggml-cpu.lib)
resolve_archive(_ggml_base_archive
    ggml/src/libggml-base.a ggml/src/ggml-base.lib ggml/src/libggml-base.lib)

target_link_libraries(cohere_jni PRIVATE
    "${_transcribe_archive}"
    "${_ggml_archive}"
    "${_ggml_cpu_archive}"
    "${_ggml_base_archive}"
)
if(ANDROID)
    target_link_libraries(cohere_jni PRIVATE dl m log)
elseif(MSVC)
    target_link_libraries(cohere_jni PRIVATE advapi32)
else()
    target_link_libraries(cohere_jni PRIVATE dl m pthread)
endif()
