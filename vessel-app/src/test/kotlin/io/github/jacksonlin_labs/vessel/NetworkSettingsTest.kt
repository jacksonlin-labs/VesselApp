/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import org.junit.Assert.*
import org.junit.Test

class NetworkSettingsTest {
    @Test fun port_requires_a_decimal_number_in_range() {
        for (value in listOf("", " ", "0", "-1", "+1", "65536", "999999999999", "1.5", "abc")) {
            assertNull(value, NetworkSettings.port(value))
        }
        assertEquals(1, NetworkSettings.port("1"))
        assertEquals(65535, NetworkSettings.port("65535"))
        assertEquals(7890, NetworkSettings.port(" 7890 "))
    }

    @Test fun address_requires_supported_type_host_and_port() {
        for (host in listOf("", "  ", "\t\n", "two hosts", "a\nb")) {
            assertNull(host, NetworkSettings.address("socks5", host, "7890"))
        }
        assertNull(NetworkSettings.address("https", "localhost", "443"))
        assertNull(NetworkSettings.address("http", "localhost", "65536"))
        assertEquals(NetworkSettings.Exit.Address("http", "example.org", 8080),
            NetworkSettings.address("http", " example.org ", "8080"))
        assertEquals(NetworkSettings.Exit.Address("socks5", "::1", 1080),
            NetworkSettings.address("socks5", "::1", "1080"))
    }

    @Test fun app_defaults_to_automatic_start_and_validates_port_and_instance() {
        assertEquals(NetworkSettings.Exit.App(10001, 7890, true), NetworkSettings.app(10001, "7890"))
        assertEquals(false, NetworkSettings.app(10001, "7890", false)?.autoStart)
        assertNull(NetworkSettings.app(10001, "0"))
        assertNull(NetworkSettings.app(-1, "7890"))
    }

    @Test fun service_fields_round_trip_both_exit_kinds() {
        val app = NetworkSettings.Exit.App(10001, 7890, false)
        val address = NetworkSettings.Exit.Address("http", "example.org", 8080)
        assertEquals(mapOf("kind" to "app", "vuid" to 10001, "port" to 7890, "autoStart" to false), NetworkSettings.fields(app))
        assertEquals(mapOf("kind" to "address", "scheme" to "http", "host" to "example.org", "port" to 8080), NetworkSettings.fields(address))
        for (exit in listOf(app, address, app.copy(autoStart = true), address.copy(scheme = "socks5"))) {
            assertEquals(exit, NetworkSettings.parse(NetworkSettings.fields(exit)))
        }
        assertEquals(app.copy(autoStart = true), NetworkSettings.parse(NetworkSettings.fields(app) - "autoStart"))
    }

    @Test fun malformed_service_fields_do_not_become_an_exit() {
        val valid = NetworkSettings.fields(NetworkSettings.Exit.App(10001, 7890))
        for (fields in listOf(emptyMap(), valid - "vuid", valid - "port", valid + ("port" to "7890"),
            valid + ("port" to 65536), valid + ("kind" to "unknown"),
            mapOf("kind" to "address", "port" to 8080, "host" to "localhost"))) {
            assertNull(fields.toString(), NetworkSettings.parse(fields))
        }
    }
}
