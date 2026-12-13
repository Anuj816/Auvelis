cmake_minimum_required(VERSION 3.22.1)
project("obsidian_projectm" VERSION 4.1.7)

# Set projectM CMake options
set(ENABLE_SDL_UI OFF CACHE BOOL "")
set(BUILD_TESTING OFF CACHE BOOL "")
set(ENABLE_INSTALL OFF CACHE BOOL "")
set(ENABLE_PLAYLIST OFF CACHE BOOL "")
set(ENABLE_GLES ON CACHE BOOL "")
set(BUILD_SHARED_LIBS OFF CACHE BOOL "")
set(ENABLE_SYSTEM_GLM OFF CACHE BOOL "")
set(ENABLE_SYSTEM_PROJECTM_EVAL OFF CACHE BOOL "" FORCE)
set(ENABLE_FAST_MATH OFF CACHE BOOL "" FORCE)
set(ENABLE_DEBUG_POSTFIX OFF CACHE BOOL "" FORCE)
set(CMAKE_DEBUG_POSTFIX "" CACHE STRING "" FORCE)

# Preserve IEEE NaN/Inf safety for projectm-eval equations; define NDEBUG only for non-Debug configs
add_compile_definitions($<$<NOT:$<CONFIG:Debug>>:NDEBUG>)
set(OBSIDIAN_COMMON_FLAGS "-fno-math-errno -fno-trapping-math -ffunction-sections -fdata-sections -fvisibility=hidden")
set(OBSIDIAN_DEBUG_FLAGS "-O1 -g -fno-omit-frame-pointer ${OBSIDIAN_COMMON_FLAGS}")
set(OBSIDIAN_RELEASE_FLAGS "-Os -fomit-frame-pointer ${OBSIDIAN_COMMON_FLAGS}")
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} ${OBSIDIAN_COMMON_FLAGS}")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} ${OBSIDIAN_COMMON_FLAGS} -fvisibility-inlines-hidden")
set(CMAKE_C_FLAGS_DEBUG "${OBSIDIAN_DEBUG_FLAGS}")
set(CMAKE_CXX_FLAGS_DEBUG "${OBSIDIAN_DEBUG_FLAGS} -fvisibility-inlines-hidden")
set(CMAKE_C_FLAGS_RELEASE "${CMAKE_C_FLAGS_RELEASE} ${OBSIDIAN_RELEASE_FLAGS}")
set(CMAKE_CXX_FLAGS_RELEASE "${CMAKE_CXX_FLAGS_RELEASE} ${OBSIDIAN_RELEASE_FLAGS} -fvisibility-inlines-hidden")
set(CMAKE_C_FLAGS_RELWITHDEBINFO "${OBSIDIAN_RELEASE_FLAGS} -g1")
set(CMAKE_CXX_FLAGS_RELWITHDEBINFO "${OBSIDIAN_RELEASE_FLAGS} -g1 -fvisibility-inlines-hidden")

add_subdirectory(projectm-4.1.7)

set(CMAKE_DEBUG_POSTFIX "" CACHE STRING "" FORCE)

add_library(
        obsidian_projectm
        SHARED
        obsidian_projectm_jni.cpp)

set_target_properties(obsidian_projectm PROPERTIES
        OUTPUT_NAME "obsidian_projectm"
        DEBUG_POSTFIX "")

# 16KB page size alignment for Android 15+ and dead-section / identical code folding / static symbol pruning
target_link_options(obsidian_projectm PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384"
        "-Wl,--gc-sections"
        "-Wl,--icf=safe"
        "-Wl,--exclude-libs,ALL")

target_include_directories(obsidian_projectm PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/projectm-4.1.7/src/api/include
)

find_library(log-lib log)
find_library(GLES3-lib GLESv3)
find_library(EGL-lib EGL)

target_link_libraries(
        obsidian_projectm
        projectM
        ${log-lib}
        ${GLES3-lib}
        ${EGL-lib})

# Official Apple Open Source ALAC Reference Decoder (Apache License 2.0)
add_library(
        obsidian_alac
        SHARED
        obsidian_alac_jni.cpp
        alac/ALACDecoder.cpp
        alac/ALACBitUtilities.c
        alac/EndianPortable.c
        alac/ag_dec.c
        alac/dp_dec.c
        alac/matrix_dec.c)

set_target_properties(obsidian_alac PROPERTIES
        OUTPUT_NAME "obsidian_alac"
        DEBUG_POSTFIX "")

target_include_directories(obsidian_alac PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/alac)

target_link_options(obsidian_alac PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384"
        "-Wl,--gc-sections"
        "-Wl,--icf=safe"
        "-Wl,--exclude-libs,ALL")

target_link_libraries(
        obsidian_alac
        ${log-lib})

