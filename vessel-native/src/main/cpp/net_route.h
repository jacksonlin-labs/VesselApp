/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

// NetShim (net_route.cpp), in a guest process whose instance's network policy is PROXY: sends its
// non-local TCP to the NetRelay on 127.0.0.1:port and registers each connection with the relay's
// datagram registry at registry_path. 0 on success.
int vessel_net_install(int port, const char *registry_path, unsigned vuid);
// Point an installed NetShim at a relay that (re)started elsewhere; connections made from now on use it.
int vessel_net_update(int port, const char *registry_path);

// NetShim's counters, one line.
void vessel_net_stats(char *out, size_t size);

// NetRelay's registry (net_registry.cpp), in the :net process.
int vessel_registry_open(const char *path);
// "vuid|host|port" registered for a connection from 127.0.0.1:src_port, waiting up to timeout_ms; empty if none.
std::string vessel_registry_take(uint16_t src_port, int timeout_ms);
long vessel_registry_rejected();
