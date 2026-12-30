# Tests that must run on the phone itself: built and run in Termux (or with
# the NDK and pushed over adb), with no app installed. They link no Android
# app code and need no window. run.sh builds and runs them.
#
#   cmake -S tests/device -B build/device -G Ninja && cmake --build build/device
#   cmake --build build/device --target device_tests   # build and run all
#   ctest --test-dir build/device -L device            # the same through ctest
cmake_minimum_required(VERSION 3.18)
project(device_tests CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

enable_testing()
get_filename_component(REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../.." ABSOLUTE)

# Every suite below adds its binaries to DEVICE_TEST_TARGETS and registers
# its ctest entries with the label "device".
set(DEVICE_TEST_TARGETS "" CACHE INTERNAL "")

# RenderLog's wrappers and what works in them (ShaderDump, ShaderMods), for the suites that call through them.
# The second list needs vulkan/vulkan.h; without it a suite has a stub of the Vulkan table.
set(WRAPPER_SOURCES
    renderlog/renderlog.cpp renderlog/driver.cpp renderlog/gles.cpp renderlog/egl.cpp
    shaderdump/shaderdump.cpp shaderdump/store.cpp shaderdump/gles.cpp
    shadermods/shadermods.cpp shadermods/mod.cpp shadermods/edit.cpp shadermods/gles.cpp
    shadermods/drawing.cpp shadermods/scene.cpp shadermods/passes.cpp shadermods/shadows.cpp shadermods/journal.cpp)
set(WRAPPER_VULKAN_SOURCES
    renderlog/vulkan.cpp renderlog/vulkan_map.cpp shaderdump/vulkan.cpp shadermods/vulkan.cpp)
list(TRANSFORM WRAPPER_SOURCES PREPEND "${REPO_ROOT}/engine/")
list(TRANSFORM WRAPPER_VULKAN_SOURCES PREPEND "${REPO_ROOT}/engine/")
add_subdirectory(framegen)
add_subdirectory(renderlog)
add_subdirectory(scenecapture)
add_subdirectory(shaderdump)
add_subdirectory(shadermods)
add_subdirectory(render)
add_subdirectory(injection)

add_custom_target(device_tests
    COMMAND ${CMAKE_CTEST_COMMAND} -L device --output-on-failure
    DEPENDS ${DEVICE_TEST_TARGETS}
    WORKING_DIRECTORY ${CMAKE_BINARY_DIR}
    USES_TERMINAL
    COMMENT "Running the on-device tests")
