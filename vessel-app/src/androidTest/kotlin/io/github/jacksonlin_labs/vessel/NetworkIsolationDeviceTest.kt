/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.ActivityManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.app.GuestAppSpec
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.process.SlotProcesses
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Exercises the guest NetShim, relay, policies, and VPN denial (docs/10 §4.3, §12.2–§12.6) on the
 * engine tests' shared test guest, which `:core` knows by vuid, so its policy can be set without
 * importing it into the library. Restores the exit and the guest's policy afterwards — the exit also
 * when the run dies before that (the test's exit is lent, `restoreOnDeath`); touches no other instance.
 */
@RunWith(AndroidJUnit4::class)
class NetworkIsolationDeviceTest {
    @Before fun reset_targets() {
        stopGuest()
        exit.targets.clear()
    }

    @Test fun a_proxied_instance_reaches_names_through_the_exit_with_a_fake_address() {
        configure(PROXY)
        val result = probe("tcp", HOST, PORT)
        val resolved = result.getValue("resolved")
        assertTrue(result.toString(), resolved.startsWith("198.19."))
        assertEquals(result.toString(), "ok", result.getValue("connect"))
        assertEquals(result.toString(), "ping", result.getValue("echo"))
        assertEquals("$resolved:$PORT", result.getValue("peer"))
        assertEquals(listOf("$HOST:$PORT"), exit.targets.toList())
    }

    @Test fun a_proxied_instance_cannot_send_udp() {
        configure(PROXY)
        val result = probe("udp", "192.0.2.1", 9)
        assertTrue(result.toString(), result.getValue("udp").startsWith("error"))
    }

    @Test fun a_proxied_instance_fails_closed_when_the_exit_is_down() {
        val closedPort = ServerSocket(0, 1, loopback).use { it.localPort }
        configure(PROXY, closedPort)
        val result = probe("tcp", HOST, PORT)
        assertTrue(result.toString(), result.getValue("connect").startsWith("error") || result.getValue("echo").startsWith("error"))
        assertTrue("the live exit must receive nothing: ${exit.targets}", exit.targets.isEmpty())
    }

    @Test fun a_direct_instance_gets_no_fake_addresses() {
        configure(DIRECT)
        val result = probe("tcp", HOST, PORT)
        assertFalse(result.toString(), result.getValue("resolved").startsWith("198.19."))
        assertTrue("DIRECT must bypass the exit: ${exit.targets}", exit.targets.isEmpty())
    }

    @Test fun a_guest_vpn_request_never_reaches_the_system() {
        configure(PROXY)
        val result = probe("vpn", HOST, PORT)
        assertTrue(result.toString(), result.getValue("prepare").startsWith("intent:"))
        assertEquals(result.toString(), "0", result.getValue("vpnNetworks"))
    }

    /**
     * Opt-in (`-e netLongRunMinutes <n>`; docs/10 §11 item 6, Android 15+): with the guest left
     * running, the screen off and the device forced idle for n minutes, the same `:net` process is
     * still a foreground service and still forwards a new connection by name.
     */
    @Test fun a_proxied_instance_still_reaches_the_exit_after_a_long_idle() {
        val minutes = InstrumentationRegistry.getArguments().getString("netLongRunMinutes")?.toLongOrNull()
        assumeTrue("opt-in: -e netLongRunMinutes <n>", minutes != null && minutes > 0)
        configure(PROXY)
        assertEquals("ping", probe("tcp", HOST, PORT).getValue("echo"))
        val relay = "${context.packageName}:net"
        val guestSlot = VesselServer.activities { it.slotOf(installed.vuid.value, GuestTestSupport.GUEST_PACKAGE) }
        val guest = "${context.packageName}:p$guestSlot"
        val relayPid = shell("pidof $relay"); val guestPid = shell("pidof $guest")
        assertTrue(":net runs after the first probe", relayPid.isNotEmpty())
        shell("input keyevent KEYCODE_SLEEP")
        shell("dumpsys deviceidle force-idle")
        try {
            SystemClock.sleep(checkNotNull(minutes) * 60_000)
        } finally {
            shell("dumpsys deviceidle unforce"); shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard")
        }
        assertEquals("the guest process survived the idle (if not, :net stops by design)", guestPid, shell("pidof $guest"))
        assertEquals("the same :net process survived the idle", relayPid, shell("pidof $relay"))
        assertTrue(":net is still a foreground service",
            shell("dumpsys activity services ${context.packageName}/io.github.jacksonlin_labs.vessel.NetRelayService").contains("isForeground=true"))
        exit.targets.clear()
        val again = probe("tcp", LATER_HOST, PORT, restart = false)
        assertEquals(again.toString(), "ping", again.getValue("echo"))
        assertEquals(listOf("$LATER_HOST:$PORT"), exit.targets.toList())
    }

    private fun shell(command: String): String =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use { fd ->
            java.io.FileInputStream(fd.fileDescriptor).bufferedReader().readText().trim()
        }

    private fun configure(policy: Int, port: Int = exit.port) {
        // Lent to this process: if the run dies before tear_down (killed, cable pulled), :core puts the
        // user's exit back at once.
        VesselServer.net { it.setEgress(Bundle().apply {
            putString("kind", "address")
            putString("scheme", "socks5")
            putString("host", "127.0.0.1")
            putInt("port", port)
            putBinder("restoreOnDeath", lease)
        }) }
        VesselServer.net { it.setPolicy(installed.vuid.value, policy) }
    }

    /**
     * Restart the instance so its process observes the current policy (unless [restart] is false,
     * which reuses the running guest process), then await one complete line.
     */
    private fun probe(mode: String, host: String, port: Int, restart: Boolean = true): Map<String, String> {
        if (restart) stopGuest()
        val marker = File(context.cacheDir, "net-probe-${System.nanoTime()}")
        try {
            val intent = Intent().setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra("vessel.test.net_probe", marker.absolutePath)
                .putExtra("vessel.test.net_host", host)
                .putExtra("vessel.test.net_port", port)
                .putExtra("vessel.test.net_mode", mode)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue("guest Activity must start", VActivityManager.startActivity(context, intent, installed.vuid, spec, env, GuestTestSupport.USER_ID))
            assertTrue("$mode probe marker not published within 45 s: $marker", await(45_000) { marker.isFile && marker.length() > 0 })
            val lines = marker.readLines()
            assertEquals("one complete probe line", 1, lines.size)
            return lines.single().split('|').associate { field ->
                val pair = field.split('=', limit = 2)
                assertEquals("malformed probe field: $field", 2, pair.size)
                pair[0] to pair[1]
            }
        } finally {
            marker.delete()
        }
    }

    companion object {
        private const val HOST = "vessel-net-test.example"
        private const val LATER_HOST = "vessel-net-test-later.example"
        private const val PORT = 443
        private const val DIRECT = 0
        private const val PROXY = 1
        private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
        private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        private lateinit var installed: InstallResult.Installed
        private lateinit var env: VEnvironment
        private lateinit var spec: GuestAppSpec
        private var savedPolicy: Int? = null
        private var savedEgress: Bundle? = null
        private var egressSaved = false
        private lateinit var exit: FakeExit
        private val lease = android.os.Binder()

        @BeforeClass @JvmStatic fun set_up() {
            HiddenApiGate.unseal()
            VActivityManager.install(context)
            GuestTestSupport.shared(context).let { (i, e) -> installed = i; env = e }
            spec = GuestTestSupport.specOf(installed)
            GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))
            savedPolicy = VesselServer.net { it.policyOf(installed.vuid.value) }
            savedEgress = VesselServer.net { it.egress() }?.let { Bundle(it) }
            egressSaved = true
            exit = FakeExit()
        }

        @AfterClass @JvmStatic fun tear_down() {
            runCatching { if (egressSaved) VesselServer.net { it.setEgress(savedEgress) } }
            runCatching { savedPolicy?.takeIf { it == DIRECT || it == PROXY }?.let { p -> VesselServer.net { it.setPolicy(installed.vuid.value, p) } } }
            runCatching { stopGuest() }
            runCatching { GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE) }
            runCatching { if (::exit.isInitialized) exit.close() }
        }

        /**
         * End only the test guest's run: its stub tasks (their data names its vuid) and its `:pN`
         * processes, so the next start reads the current policy. Other instances keep running.
         */
        private fun stopGuest() {
            val vuid = installed.vuid.value
            context.getSystemService(ActivityManager::class.java).appTasks
                .filter { runCatching { it.taskInfo?.baseIntent?.data?.authority }.getOrNull() == vuid.toString() }
                .forEach { runCatching { it.finishAndRemoveTask() } }
            listOf("", ":remote", ":remote2").map { GuestTestSupport.GUEST_PACKAGE + it }
                .map { process -> VesselServer.activities { it.slotOf(vuid, process) } }
                .filter { it >= 0 }
                .forEach { SlotProcesses.kill(context, it) }
        }

        private fun await(timeoutMs: Long, condition: () -> Boolean): Boolean {
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            while (SystemClock.uptimeMillis() < deadline) {
                if (condition()) return true
                SystemClock.sleep(100)
            }
            return condition()
        }

        /** A local SOCKS5 exit; greeting-only readiness probes never count as CONNECTs. */
        private class FakeExit : AutoCloseable {
            val targets = CopyOnWriteArrayList<String>()
            private val server = ServerSocket(0, 50, loopback)
            private val clients = CopyOnWriteArrayList<Socket>()
            val port get() = server.localPort

            init {
                thread(name = "fake-net-exit", isDaemon = true) {
                    while (!server.isClosed) {
                        val socket = runCatching { server.accept() }.getOrNull() ?: break
                        clients += socket
                        if (server.isClosed) {
                            runCatching { socket.close() }
                            clients -= socket
                            break
                        }
                        thread(name = "fake-net-tunnel", isDaemon = true) {
                            try { socket.use { runCatching { serve(it) } } }
                            finally { clients -= socket }
                        }
                    }
                }
            }

            private fun serve(socket: Socket) {
                socket.soTimeout = 10_000
                val input = DataInputStream(socket.getInputStream())
                val output = socket.getOutputStream()
                check(input.readUnsignedByte() == 5)
                val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
                check(methods.any { it.toInt() == 0 })
                output.write(byteArrayOf(5, 0))
                if (input.read() != 5) return // The relay's readiness probe ends here.
                check(input.readUnsignedByte() == 1) // CONNECT
                check(input.readUnsignedByte() == 0)
                val host = when (input.readUnsignedByte()) {
                    3 -> ByteArray(input.readUnsignedByte()).also(input::readFully).decodeToString()
                    1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress
                    4 -> InetAddress.getByAddress(ByteArray(16).also(input::readFully)).hostAddress
                    else -> error("unsupported SOCKS address")
                }
                targets += "$host:${input.readUnsignedShort()}"
                output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
                val bytes = ByteArray(1024)
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    output.write(bytes, 0, count)
                }
            }

            override fun close() {
                runCatching { server.close() }
                clients.forEach { runCatching { it.close() } }
            }
        }
    }
}
