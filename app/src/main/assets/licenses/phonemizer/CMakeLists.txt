# SPDX-License-Identifier: GPL-3.0-or-later
cmake_minimum_required(VERSION 3.16)
project(ipa VERSION 1.52.0 LANGUAGES C CXX)

# Only the synchronous phoneme API. No playback, time stretching or network fetches.
set(HAVE_MKSTEMP ON)
add_subdirectory(src)
add_executable(ipa ipa.c)
target_link_libraries(ipa PRIVATE espeak-ng)
if(NOT ANDROID)
    include(cmake/data.cmake)
endif()
