cmake_minimum_required(VERSION 3.22.1)
project(ondelune_usb CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(ondelune_usb SHARED ondelune_usb.cpp)
target_compile_options(ondelune_usb PRIVATE -Wall -Wextra -O2 -fno-exceptions -fno-rtti)
target_link_libraries(ondelune_usb log)
