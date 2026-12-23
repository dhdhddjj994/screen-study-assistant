cmake_minimum_required(VERSION 3.22)
project(stealth_daemon CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_executable(stealth_daemon
    src/main.cpp
    src/surface.cpp
    src/input.cpp
    src/net.cpp
    src/render.cpp
)

target_include_directories(stealth_daemon PRIVATE src third_party)
target_link_libraries(stealth_daemon PRIVATE android log EGL GLESv3 dl)
target_compile_options(stealth_daemon PRIVATE -O2 -fvisibility=hidden -fno-exceptions -Wall)
