# Copyright 2026 The Vessel Authors
# SPDX-License-Identifier: Apache-2.0
# Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
cmake_minimum_required(VERSION 3.22.1)
project(storageprobe LANGUAGES CXX)
add_library(storageprobe SHARED storage_probe.cpp)
target_compile_options(storageprobe PRIVATE -Wall -Wextra -Werror)
target_link_options(storageprobe PRIVATE -Wl,-z,max-page-size=16384)
