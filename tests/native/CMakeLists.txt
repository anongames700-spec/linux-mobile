cmake_minimum_required(VERSION 3.22)
project(linuxmobile_native_tests LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(CORE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../app/src/main/cpp")

add_library(linuxmobile_core STATIC
    "${CORE_DIR}/capability_probe.cpp"
    "${CORE_DIR}/qemu_args_builder.cpp"
    "${CORE_DIR}/qmp_client.cpp"
    "${CORE_DIR}/process_stats.cpp"
)
target_include_directories(linuxmobile_core PUBLIC "${CORE_DIR}")

find_package(Threads REQUIRED)

add_executable(test_core test_core.cpp)
target_link_libraries(test_core PRIVATE linuxmobile_core Threads::Threads)

enable_testing()
add_test(NAME native_core_tests COMMAND test_core)
