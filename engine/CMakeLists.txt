cmake_minimum_required(VERSION 3.22.1)
project(hisn_engine LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(hisn_engine SHARED
    src/image_hash_cache.cpp
    src/nms.cpp
    src/tracker.cpp
    src/yolo11_decoder.cpp
    src/inference_engine.cpp
    src/vulkan_pipeline.cpp
    src/engine.cpp
    src/hisn_jni.cpp
)

target_include_directories(hisn_engine
    PUBLIC
        ${CMAKE_CURRENT_SOURCE_DIR}/include
)

target_compile_options(hisn_engine PRIVATE
    -Wall -Wextra -Wpedantic -fno-rtti
)

if(ANDROID)
    find_library(android-lib android)
    find_library(log-lib log)
    find_library(vulkan-lib vulkan)
    target_link_libraries(hisn_engine PRIVATE ${android-lib} ${log-lib} ${vulkan-lib})
endif()

option(HISN_WITH_LITERT "Enable LiteRT 2.5.0 C API backend" OFF)
set(LITERT_LIB_PATH "" CACHE FILEPATH "Path to extracted libLiteRt.so for linking")

if(HISN_WITH_LITERT)
    if(NOT EXISTS "${LITERT_LIB_PATH}")
        message(FATAL_ERROR "HISN_WITH_LITERT=ON requires valid LITERT_LIB_PATH (got: '${LITERT_LIB_PATH}')")
    endif()
    add_library(litert_c SHARED IMPORTED)
    set_target_properties(litert_c PROPERTIES IMPORTED_LOCATION "${LITERT_LIB_PATH}")
    target_compile_definitions(hisn_engine PRIVATE HISN_HAS_LITERT=1)
    target_link_libraries(hisn_engine PRIVATE litert_c)
endif()
