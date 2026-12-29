# ShaderDump (engine/shaderdump) on the phone's GLES and Vulkan drivers, through
# RenderLog's wrappers. Uses the frame generation suite's driver loader (framegen_gl_loader).
set(DUMP_DIR "${REPO_ROOT}/engine/shaderdump")
set(LOG_DIR "${REPO_ROOT}/engine/renderlog")

set(DUMP_SOURCES
    main.cpp
    store_checks.cpp
    gles_checks.cpp
    "${DUMP_DIR}/shaderdump.cpp"
    "${DUMP_DIR}/store.cpp"
    "${DUMP_DIR}/gles.cpp"
    "${LOG_DIR}/renderlog.cpp"
    "${LOG_DIR}/gles.cpp"
    "${LOG_DIR}/egl.cpp")

# The Vulkan part needs vulkan/vulkan.h (Termux: pkg install vulkan-headers).
include(CheckIncludeFileCXX)
set(CMAKE_REQUIRED_INCLUDES ${VULKAN_INCLUDE_DIR} ${KHRONOS_INCLUDE_DIR})
check_include_file_cxx("vulkan/vulkan.h" SHADERDUMP_HAVE_VULKAN)
unset(CMAKE_REQUIRED_INCLUDES)
if(SHADERDUMP_HAVE_VULKAN)
    list(APPEND DUMP_SOURCES vulkan_checks.cpp "${DUMP_DIR}/vulkan.cpp" "${LOG_DIR}/vulkan.cpp"
        "${LOG_DIR}/vulkan_map.cpp")
else()
    list(APPEND DUMP_SOURCES vulkan_stub.cpp)
endif()

add_executable(shaderdump_device_test ${DUMP_SOURCES})
target_include_directories(shaderdump_device_test BEFORE PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../framegen/stub/common")
if(NOT ANDROID AND NOT CMAKE_SYSTEM_NAME STREQUAL "Android")
    target_include_directories(shaderdump_device_test BEFORE PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../framegen/stub/host")
endif()
target_include_directories(shaderdump_device_test PRIVATE "${REPO_ROOT}/engine")
if(VULKAN_INCLUDE_DIR)
    target_include_directories(shaderdump_device_test SYSTEM PRIVATE "${VULKAN_INCLUDE_DIR}")
endif()
# Vulkan structures are given their type and left empty otherwise.
target_compile_options(shaderdump_device_test PRIVATE -Wall -Wextra -Wno-missing-field-initializers)
find_package(Threads REQUIRED)
target_link_libraries(shaderdump_device_test PRIVATE framegen_gl_loader Threads::Threads)

set(DEVICE_TEST_TARGETS ${DEVICE_TEST_TARGETS} shaderdump_device_test CACHE INTERNAL "")
add_test(NAME shaderdump COMMAND shaderdump_device_test)
set_tests_properties(shaderdump PROPERTIES LABELS "device;shaderdump" TIMEOUT 300)
