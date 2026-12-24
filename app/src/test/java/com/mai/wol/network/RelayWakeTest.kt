package com.mai.wol.network

import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.runBlocking
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class RelayWakeTest {

    private val commands = CopyOnWriteArrayList<String>()
    private val inputs = CopyOnWriteArrayList<String>()
    private var exitCode = 0
    private lateinit var server: SshServer

    private inner class RecordingCommand(private val command: String) : Command {
        private lateinit var input: InputStream
        private lateinit var err: OutputStream
        private lateinit var exit: ExitCallback
        override fun setInputStream(input: InputStream) { this.input = input }
        override fun setOutputStream(out: OutputStream) = Unit
        override fun setErrorStream(err: OutputStream) { this.err = err }
        override fun setExitCallback(callback: ExitCallback) { exit = callback }
        override fun destroy(channel: ChannelSession) = Unit
        override fun start(channel: ChannelSession, env: Environment) {
            thread {
                commands.add(command)
                if (command == "sh") inputs.add(input.readBytes().toString(Charsets.UTF_8))
                if (exitCode != 0) err.apply { write("no tool\n".toByteArray()); flush() }
                exit.onExit(exitCode)
            }
        }
    }

    @Before
    fun startServer() {
        server = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(
                Files.createTempFile("maiwol-relay", ".ser").also { Files.delete(it) }
            )
            setPasswordAuthenticator { user, password, _ -> user == "pi" && password == "raspberry" }
            setCommandFactory { _, command -> RecordingCommand(command) }
            start()
        }
    }

    @After
    fun stopServer() {
        server.stop(true)
    }

    private fun relay() = DeviceEntity(
        id = 7,
        name = "Pi",
        macAddress = "A8:00:00:00:00:01",
        localIp = "127.0.0.1",
        shutdownType = "SSH",
        shutdownPort = server.port,
        shutdownUsername = "pi",
        shutdownPassword = "raspberry"
    )

    private val target = DeviceEntity(name = "PC", macAddress = "aa-bb-cc-dd-ee-0f", localIp = "192.168.1.20", relayDeviceId = 7)

    @Test
    fun scriptIsSentToTheRelay() = runBlocking {
        var learned = ""
        val result = ShutdownManager.wakeFrom(relay(), target, 3) { learned = it }

        assertTrue(result.exceptionOrNull()?.message, result.isSuccess)
        assertEquals(listOf("sh"), commands.toList())
        assertEquals(RelayScript.build(target, 3), inputs.single())
        assertTrue(learned.isNotEmpty())
    }

    @Test
    fun failureOnTheRelayIsReported() = runBlocking {
        exitCode = 1
        val message = ShutdownManager.wakeFrom(relay(), target, 3) {}.exceptionOrNull()?.message.orEmpty()

        assertTrue(message, message.contains("no tool"))
    }

    @Test
    fun ownCommandGetsTheMacAddress() = runBlocking {
        val router = target.copy(relayCommand = "/tool wol interface=bridge mac={mac}")

        assertTrue(ShutdownManager.wakeFrom(relay(), router, 3) {}.isSuccess)
        assertEquals(listOf("/tool wol interface=bridge mac=AA:BB:CC:DD:EE:0F"), commands.toList())
    }

    @Test
    fun relayWithoutSshOrTargetWithBadMacFailsBeforeConnecting() = runBlocking {
        assertTrue(ShutdownManager.wakeFrom(relay().copy(shutdownType = "NONE"), target, 3) {}.isFailure)
        assertTrue(ShutdownManager.wakeFrom(relay(), target.copy(macAddress = "x; reboot"), 3) {}.isFailure)
        assertTrue(commands.isEmpty())
    }

    @Test
    fun nothingTypedByTheUserReachesTheScript() {
        val script = RelayScript.build(
            target.copy(name = "\$(reboot)", macAddress = "AA:BB:CC:DD:EE:0F'; reboot #".replace("reboot", "zzz"), localIp = "1.2.3.4'; zzz", port = -5),
            99
        )
        assertFalse(script.contains("zzz"))
        assertFalse(script.contains("reboot"))
        assertTrue(script.contains("range(20)"))
        assertThrows(IllegalArgumentException::class.java) { RelayScript.build(target.copy(macAddress = ""), 1) }
    }

    @Test
    fun broadcastFollowsTheSavedLocalAddress() {
        assertEquals(listOf("192.168.1.255", "255.255.255.255"), RelayScript.broadcastTargets("192.168.1.20"))
        assertEquals(listOf("255.255.255.255"), RelayScript.broadcastTargets(""))
    }

    /** Runs the real script where the machine has a shell and Python, and reads the packet it sends. */
    @Test
    fun scriptSendsTheSamePacketAsThePhone() {
        assumeTrue(listOf("sh", "python3").all(::isInstalled))
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { socket ->
            socket.soTimeout = 10_000
            val device = target.copy(port = socket.localPort, secureOnPassword = "11:22:33:44:55:66")
            val process = ProcessBuilder("sh").start()
            process.outputStream.use { it.write(RelayScript.build(device, 2, listOf("127.0.0.1")).toByteArray()) }
            assertTrue(process.waitFor(10, TimeUnit.SECONDS))
            assertEquals(process.errorStream.bufferedReader().readText(), 0, process.exitValue())

            val expected = WolManager.buildMagicPacket(device.macAddress, device.secureOnPassword)
            repeat(2) {
                val packet = DatagramPacket(ByteArray(200), 200)
                socket.receive(packet)
                assertArrayEquals(expected, packet.data.copyOf(packet.length))
            }
        }
    }

    private fun isInstalled(tool: String): Boolean = runCatching {
        ProcessBuilder(tool, if (tool == "sh") "-c" else "--version", "true").start().waitFor() == 0
    }.getOrDefault(false)
}
