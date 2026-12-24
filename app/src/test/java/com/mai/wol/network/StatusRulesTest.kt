package com.mai.wol.network

import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusRulesTest {

    private val home = PhoneNetwork(PhoneLink.LAN, local = LocalIpv4("192.168.1.5", 24))
    private val mobile = PhoneNetwork(PhoneLink.MOBILE, local = LocalIpv4("10.20.30.40", 30))
    private val lan = "192.168.1.20"
    private val wan = "home.example"

    private class FakeProbes(
        val system: Set<String> = emptySet(),
        val udp: Set<String> = emptySet(),
        val ping: Set<String> = emptySet()
    ) : DeviceStatusChecker.Probes {
        val asked = mutableListOf<Triple<String, List<Int>, Boolean>>()
        override suspend fun systemAnswers(host: String, ports: List<Int>, refusalCounts: Boolean): Boolean {
            asked.add(Triple(host, ports, refusalCounts))
            return host in system
        }
        override suspend fun udpAnswers(host: String, port: Int) = host in udp
        override suspend fun pingAnswers(host: String) = host in ping
    }

    private fun device(protocol: String = "TCP", localIp: String = lan, wanAddress: String = wan) =
        DeviceEntity(name = "PC", macAddress = "x", localIp = localIp, ipAddress = wanAddress, statusProtocol = protocol)

    private fun status(device: DeviceEntity, phone: PhoneNetwork, probes: FakeProbes) =
        runBlocking { DeviceStatusChecker.evaluate(device, phone, probes).status }

    @Test
    fun tcpFollowsTheThreeStatesOnAnyNetwork() {
        for ((phone, host) in listOf(home to lan, mobile to wan)) {
            assertEquals(DeviceStatus.ONLINE, status(device(), phone, FakeProbes(system = setOf(host), ping = setOf(host))))
            assertEquals(DeviceStatus.STANDBY, status(device(), phone, FakeProbes(ping = setOf(host))))
            assertEquals(DeviceStatus.UNREACHABLE, status(device(), phone, FakeProbes()))
        }
    }

    @Test
    fun udpIsReachedByAnyAnswer() {
        val udp = device("UDP")
        assertEquals(DeviceStatus.REACHABLE, status(udp, home, FakeProbes(udp = setOf(lan))))
        assertEquals(DeviceStatus.REACHABLE, status(udp, home, FakeProbes(ping = setOf(lan))))
        assertEquals(DeviceStatus.REACHABLE, status(udp, mobile, FakeProbes(system = setOf(wan))))
        assertEquals(DeviceStatus.UNREACHABLE, status(udp, mobile, FakeProbes()))
    }

    @Test
    fun routerIsNotMistakenForTheComputer() {
        // At home the internet address leads to the router, which always answers.
        val probes = FakeProbes(system = setOf(wan), ping = setOf(wan))
        assertEquals(DeviceStatus.UNREACHABLE, status(device(), home, probes))

        val away = FakeProbes()
        status(device(), mobile, away)
        val (_, ports, refusalCounts) = away.asked.first { it.first == wan }
        assertFalse(80 in ports)
        assertFalse(refusalCounts)
    }

    @Test
    fun portsTheUserEnteredAreTried() {
        val probes = FakeProbes()
        status(device().copy(shutdownType = "SSH", shutdownPort = 2222, tcpPort = 8443), mobile, probes)
        assertEquals(listOf(8443, 2222), probes.asked.first { it.first == wan }.second)
        val atHome = probes.asked.first { it.first == lan }.second
        assertTrue(atHome.containsAll(listOf(8443, 2222, 445, 22)))
    }

    @Test
    fun waitingForAWakeNeedsMoreThanAPing() = runBlocking {
        assertFalse(DeviceStatusChecker.hasStarted(device(), mobile, FakeProbes(ping = setOf(wan))))
        assertFalse(DeviceStatusChecker.hasStarted(device("UDP"), mobile, FakeProbes(udp = setOf(wan), ping = setOf(wan))))
        assertTrue(DeviceStatusChecker.hasStarted(device("UDP"), home, FakeProbes(udp = setOf(lan))))
        assertTrue(DeviceStatusChecker.hasStarted(device(), home, FakeProbes(system = setOf(lan))))
    }

    @Test
    fun automaticChoiceFollowsWhatIsKnown() {
        fun choice(device: DeviceEntity) = StatusProtocols.resolve(device).let { it.protocol to it.reason }
        val auto = device("AUTO")
        val internetOnly = device("AUTO", localIp = "")
        assertEquals(StatusProtocol.TCP to ProtocolReason.LOCAL_ADDRESS, choice(auto))
        assertEquals(StatusProtocol.UDP to ProtocolReason.INTERNET_ONLY, choice(internetOnly))
        assertEquals(StatusProtocol.TCP to ProtocolReason.SSH, choice(internetOnly.copy(shutdownType = "SSH")))
        assertEquals(StatusProtocol.TCP to ProtocolReason.PORT, choice(internetOnly.copy(tcpPort = 8443)))
        // The user's own choice always wins.
        assertEquals(StatusProtocol.UDP to ProtocolReason.CHOSEN, choice(device("UDP").copy(shutdownType = "SSH")))
    }

    @Test
    fun webhookCountsOnlyWhenItRunsOnTheComputer() {
        fun ports(url: String) = StatusProtocols.knownPorts(device("AUTO").copy(shutdownType = "HTTP_GET", shutdownHttpUrl = url))
        assertEquals(listOf(8080), ports("http://192.168.1.20:8080/off"))
        assertEquals(listOf(443), ports("https://home.example/off"))
        assertEquals(emptyList<Int>(), ports("http://192.168.1.99/plug/off"))
        assertEquals(emptyList<Int>(), ports("not a url"))
    }

    @Test
    fun firstTcpAnswerIsEnough() = runBlocking {
        java.net.ServerSocket(0).use { server ->
            assertTrue(DeviceStatusChecker.anyTcpAnswers("127.0.0.1", listOf(1, server.localPort, 2), refusalCounts = false))
        }
        assertFalse(DeviceStatusChecker.anyTcpAnswers("127.0.0.1", listOf(1, 2), refusalCounts = false))
    }
}
