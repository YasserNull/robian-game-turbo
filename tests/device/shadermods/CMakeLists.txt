# ShaderMods (engine/shadermods) on the phone's GLES driver, and in a made-up vkCreateShaderModule, through
# RenderLog's wrappers. Uses the frame generation suite's driver loader (framegen_gl_loader).
set(MODS_SOURCES
    main.cpp
    mod_checks.cpp
    gles_checks.cpp
    ${WRAPPER_SOURCES})

# The Vulkan part needs vulkan/vulkan.h (Termux: pkg install vulkan-headers).
include(CheckIncludeFileCXX)
set(CMAKE_REQUIRED_INCLUDES ${VULKAN_INCLUDE_DIR} ${KHRONOS_INCLUDE_DIR})
check_include_file_cxx("vulkan/vulkan.h" SHADERMODS_HAVE_VULKAN)
unset(CMAKE_REQUIRED_INCLUDES)
if(SHADERMODS_HAVE_VULKAN)
    list(APPEND MODS_SOURCES vulkan_checks.cpp ${WRAPPER_VULKAN_SOURCES})
else()
    list(APPEND MODS_SOURCES vulkan_stub.cpp)
endif()

add_executable(shadermods_device_test ${MODS_SOURCES})
target_include_directories(shadermods_device_test BEFORE PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../framegen/stub/common")
if(NOT ANDROID AND NOT CMAKE_SYSTEM_NAME STREQUAL "Android")
    target_include_directories(shadermods_device_test BEFORE PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../framegen/stub/host")
endif()
target_include_directories(shadermods_device_test PRIVATE "${REPO_ROOT}/engine")
if(VULKAN_INCLUDE_DIR)
    target_include_directories(shadermods_device_test SYSTEM PRIVATE "${VULKAN_INCLUDE_DIR}")
endif()
# Vulkan structures are given their type and left empty otherwise.
target_compile_options(shadermods_device_test PRIVATE -Wall -Wextra -Wno-missing-field-initializers)
target_compile_definitions(shadermods_device_test PRIVATE SHADERMODS_EXAMPLE="${CMAKE_CURRENT_SOURCE_DIR}/example")
find_package(Threads REQUIRED)
target_link_libraries(shadermods_device_test PRIVATE framegen_gl_loader Threads::Threads)

set(DEVICE_TEST_TARGETS ${DEVICE_TEST_TARGETS} shadermods_device_test CACHE INTERNAL "")
add_test(NAME shadermods COMMAND shadermods_device_test)
set_tests_properties(shadermods PROPERTIES LABELS "device;shadermods" TIMEOUT 300)
