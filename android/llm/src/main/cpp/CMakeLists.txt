cmake_minimum_required(VERSION 3.22.1)
project(aimm_llm C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# llama.cpp, pinned to a tested commit. LLAMA_SRC_DIR can point to a local checkout (CI caches it).
set(LLAMA_COMMIT ad10e73c02be55c30a95a0ba1e71709fb47721ec)
if(NOT DEFINED LLAMA_SRC_DIR)
    include(FetchContent)
    FetchContent_Declare(llama_cpp
        GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
        GIT_TAG ${LLAMA_COMMIT})
    FetchContent_GetProperties(llama_cpp)
    if(NOT llama_cpp_POPULATED)
        FetchContent_Populate(llama_cpp)
    endif()
    set(LLAMA_SRC_DIR ${llama_cpp_SOURCE_DIR})
endif()

# Same configuration as llama.cpp's official Android example: CPU backend variants built as separate libraries and
# picked at runtime for the phone's CPU (so old ARMv8.0 phones work and newer ones use dotprod/i8mm).
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
endif()

add_subdirectory(${LLAMA_SRC_DIR} build-llama)

add_library(aimm_llm SHARED llm_core.cpp llm_jni.cpp)
target_include_directories(aimm_llm PRIVATE ${LLAMA_SRC_DIR}/include ${LLAMA_SRC_DIR}/ggml/include)
target_link_libraries(aimm_llm llama ggml android log)
