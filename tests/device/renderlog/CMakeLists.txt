# RenderLog (engine/renderlog) on the phone's GPU: the black
# hole test scene drawn through RenderLog's wrappers. Uses the frame
# generation suite's driver loader (framegen_gl_loader).
set(LOG_SOURCES
    main.cpp
    blackhole_scene.cpp
    wrap.cpp
    ${WRAPPER_SOURCES})

# The Vulkan part needs vulkan/vulkan.h (Termux: pkg install vulkan-headers).
include(CheckIncludeFileCXX)
set(CMAKE_REQUIRED_INCLUDES ${VULKAN_INCLUDE_DIR} ${KHRONOS_INCLUDE_DIR})
check_include_file_cxx("vulkan/vulkan.h" RENDERLOG_HAVE_VULKAN)
unset(CMAKE_REQUIRED_INCLUDES)
if(RENDERLOG_HAVE_VULKAN)
    list(APPEND LOG_SOURCES ${WRAPPER_VULKAN_SOURCES} vulkan_map_checks.cpp)
else()
    list(APPEND LOG_SOURCES vulkan_stub.cpp)
endif()

add_executable(renderlog_device_test ${LOG_SOURCES})
target_include_directories(renderlog_device_test BEFORE PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../framegen/stub/common")
if(NOT ANDROID AND NOT CMAKE_SYSTEM_NAME STREQUAL "Android")
    target_include_directories(renderlog_device_test BEFORE PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../framegen/stub/host")
endif()
target_include_directories(renderlog_device_test PRIVATE "${REPO_ROOT}/engine")
if(VULKAN_INCLUDE_DIR)
    target_include_directories(renderlog_device_test SYSTEM PRIVATE "${VULKAN_INCLUDE_DIR}")
endif()
target_compile_options(renderlog_device_test PRIVATE -Wall -Wextra)
find_package(Threads REQUIRED)
target_link_libraries(renderlog_device_test PRIVATE framegen_gl_loader Threads::Threads)

set(DEVICE_TEST_TARGETS ${DEVICE_TEST_TARGETS} renderlog_device_test CACHE INTERNAL "")
add_test(NAME renderlog COMMAND renderlog_device_test)
set_tests_properties(renderlog PROPERTIES LABELS "device;renderlog" TIMEOUT 600)
