cmake_minimum_required(VERSION 3.22.1)
project(linuxmobile_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(linuxmobile_core STATIC
    capability_probe.cpp
    qemu_args_builder.cpp
    qmp_client.cpp
    process_stats.cpp
)
target_include_directories(linuxmobile_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})

add_library(linuxmobile_native SHARED
    qemu_bridge.cpp
)

# Android 15+ 16KB ELF page-size alignment
target_link_options(linuxmobile_native PRIVATE "-Wl,-z,max-page-size=16384")

find_library(log-lib log)

target_link_libraries(linuxmobile_native
    linuxmobile_core
    ${log-lib}
)
