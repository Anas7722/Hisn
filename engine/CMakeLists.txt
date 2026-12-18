cmake_minimum_required(VERSION 3.22.1)
project(hisn_engine LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(hisn_engine SHARED
    src/nms.cpp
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
    find_library(log-lib log)
    find_library(vulkan-lib vulkan)
    target_link_libraries(hisn_engine PRIVATE ${log-lib} ${vulkan-lib})
endif()

option(HISN_WITH_LITERT "Enable LiteRT C API backend" OFF)
if(HISN_WITH_LITERT)
    target_compile_definitions(hisn_engine PRIVATE HISN_HAS_LITERT=1)
endif()
