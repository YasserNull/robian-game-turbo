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
add_subdirectory(framegen)
add_subdirectory(renderlog)
add_subdirectory(scenecapture)
add_subdirectory(shaderdump)
add_subdirectory(render)
add_subdirectory(injection)

add_custom_target(device_tests
    COMMAND ${CMAKE_CTEST_COMMAND} -L device --output-on-failure
    DEPENDS ${DEVICE_TEST_TARGETS}
    WORKING_DIRECTORY ${CMAKE_BINARY_DIR}
    USES_TERMINAL
    COMMENT "Running the on-device tests")
