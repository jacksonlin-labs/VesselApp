# Copyright 2026 The Vessel Authors
# SPDX-License-Identifier: Apache-2.0
#
# Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.

cmake_minimum_required(VERSION 3.22.1)
project(vessel LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(bytehook REQUIRED CONFIG)

add_library(vessel SHARED
        vessel_native.cpp
        net_route.cpp
        net_registry.cpp)

target_compile_options(vessel PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)

# Reproducible across checkout locations: the stripped library carries no paths, but its GNU
# build ID is hashed over the unstripped one, whose debug info named the source and build
# directories — two clean builds of one commit in different directories differed only there.
get_filename_component(VESSEL_ROOT "${CMAKE_SOURCE_DIR}/../../../.." ABSOLUTE)
file(TO_NATIVE_PATH "${VESSEL_ROOT}" VESSEL_ROOT_NATIVE)
target_compile_options(vessel PRIVATE
        "-ffile-prefix-map=${VESSEL_ROOT}=."
        "-ffile-prefix-map=${VESSEL_ROOT_NATIVE}=."
        "-fdebug-compilation-dir=.")

# 16 KB page alignment is NDK r28's default; stated explicitly because Android 17's
# fatal 16 KB mode rejects misaligned libraries (docs/03 §5).
target_link_options(vessel PRIVATE -Wl,-z,max-page-size=16384)

target_link_libraries(vessel PRIVATE log bytehook::bytehook)
