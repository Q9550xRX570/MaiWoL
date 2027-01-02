package com.mai.wol.network

import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusRulesTest {

    private val home = PhoneNetwork(PhoneLink.LAN, local = LocalIpv4("192.168.1.5", 24))
    private val otherWifi = PhoneNetwork(PhoneLink.LAN, local = LocalIpv4("192.168.7.5", 24))
    private val vpn = home.copy(vpn = true, local = LocalIpv4("10.8.0.2", 24))
    private val mobile = PhoneNetwork(PhoneLink.MOBILE, local = LocalIpv4("10.20.30.40", 30))
    private val lan = "192.168.1.20"
    private val wan = "home.example"
    private val allPorts = (1..65535).toSet()

    private class FakeProbes(
        val open: Map<String, Set<Int>> = emptyMap(),
        val refusing: Set<String> = emptySet(),
        val ssh: Map<String, SshAnswer> = emptyMap(),
        val udp: Set<String> = emptySet(),
        val ping: Set<String> = emptySet(),
        val tv: Map<String, TvAnswer> = emptyMap()
    ) : StatusProbes {
        val asked = mutableSetOf<String>()
        override suspend fun ssh(host: String, port: Int, savedKey: String): SshAnswer {
            asked.add(host)
            return ssh[host] ?: SshAnswer.NONE
        }
        override suspend fun tv(device: DeviceEntity, host: String) = tv[host] ?: TvAnswer.NONE
        override suspend fun tcp(host: String, ports: List<Int>): PortAnswers {
            asked.add(host)
            return PortAnswers(ports.firstOrNull { it in open[host].orEmpty() }, ports.first().takeIf { host in refusing })
        }
        override suspend fun isIntercepted(host: String) = 25_000 in open[host].orEmpty()
        override suspend fun udp(host: String, port: Int) = host in udp
        override suspend fun ping(host: String) = host in ping
    }

    private fun device(protocol: String = "TCP", localIp: String = lan, wanAddress: String = wan) =
        DeviceEntity(name = "PC", macAddress = "x", localIp = localIp, ipAddress = wanAddress, statusProtocol = protocol)

    private val sshDevice = device().copy(shutdownType = "SSH", sshHostKey = "aa")

    private fun check(device: DeviceEntity, phone: PhoneNetwork, probes: FakeProbes = FakeProbes()) =
        runBlocking { StatusEvaluator(device, phone, probes).status() }.let { it.status to it.reason }

    private fun started(device: DeviceEntity, phone: PhoneNetwork, probes: FakeProbes) =
        runBlocking { StatusEvaluator(device, phone, probes).hasStarted() }

    @Test
    fun theThreeTcpStates() {
        assertEquals(DeviceStatus.ONLINE to StatusReason.PORT_ACCEPTED, check(device(), home, FakeProbes(open = mapOf(lan to setOf(445)))))
        assertEquals(DeviceStatus.ONLINE to StatusReason.PORT_REFUSED, check(device(), home, FakeProbes(refusing = setOf(lan))))
        assertEquals(DeviceStatus.STANDBY to StatusReason.PING_ONLY, check(device(), home, FakeProbes(ping = setOf(lan))))
        assertEquals(DeviceStatus.STANDBY to StatusReason.PING_ONLY, check(device(), mobile, FakeProbes(ping = setOf(wan))))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.SILENT, check(device(), home))
    }

    @Test
    fun televisionIsOnOnlyWithItsScreen() {
        val tv = device(protocol = "AUTO").copy(shutdownType = LgTvManager.SHUTDOWN_TYPE)
        assertEquals(DeviceStatus.ONLINE to StatusReason.TV_ON, check(tv, home, FakeProbes(tv = mapOf(lan to TvAnswer.ON))))
        // In standby it still accepts, refuses and answers ping.
        val standby = FakeProbes(open = mapOf(lan to setOf(80)), refusing = setOf(lan), ping = setOf(lan), tv = mapOf(lan to TvAnswer.STANDBY))
        assertEquals(DeviceStatus.STANDBY to StatusReason.TV_STANDBY, check(tv, home, standby))
        assertFalse(started(tv, home, standby))
        assertEquals(DeviceStatus.STANDBY to StatusReason.PING_ONLY, check(tv, home, FakeProbes(refusing = setOf(lan), ping = setOf(lan))))
        // Not paired: the open control port is all there is.
        val unpaired = FakeProbes(tv = mapOf(lan to TvAnswer.LISTENING))
        assertEquals(DeviceStatus.ONLINE to StatusReason.PORT_ACCEPTED, check(tv, home, unpaired))
        val vpnApp = FakeProbes(open = mapOf(lan to allPorts), tv = mapOf(lan to TvAnswer.LISTENING))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.INTERCEPTED, check(tv.copy(ipAddress = ""), vpn, vpnApp))
        // A port the user entered is asked instead.
        assertEquals(DeviceStatus.ONLINE to StatusReason.PORT_ACCEPTED, check(tv.copy(tcpPort = 80), home, standby))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.SILENT, check(tv.copy(tcpPort = 81), home, FakeProbes(refusing = setOf(lan))))
    }

    @Test
    fun anotherDeviceWithTheSameAddressIsNotThisComputer() {
        val stranger = FakeProbes(open = mapOf(lan to setOf(22, 80, 445)), ssh = mapOf(lan to SshAnswer.OTHER_KEY), ping = setOf(lan))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.OTHER_COMPUTER, check(sshDevice, home, stranger))
        assertFalse(started(sshDevice, home, stranger))
        // A television that refuses everything, while SSH should have answered.
        assertEquals(DeviceStatus.STANDBY to StatusReason.SSH_MISSING, check(sshDevice, home, FakeProbes(refusing = setOf(lan))))
    }

    @Test
    fun savedIdentityProvesTheComputerOnAnyNetwork() {
        for ((phone, host) in listOf(home to lan, vpn to lan, otherWifi to lan, mobile to wan)) {
            val same = FakeProbes(ssh = mapOf(host to SshAnswer.SAME_KEY))
            assertEquals(DeviceStatus.ONLINE to StatusReason.SSH_IDENTITY, check(sshDevice, phone, same))
            assertTrue(started(sshDevice, phone, same))
        }
    }

    @Test
    fun routerPortsDoNotTurnTheComputerOn() {
        val router = FakeProbes(open = mapOf(wan to setOf(22, 80, 443, 445)), ping = setOf(wan))
        assertEquals(DeviceStatus.STANDBY to StatusReason.PING_ONLY, check(device(), mobile, router))
        assertFalse(started(device(), mobile, router))
        assertEquals(DeviceStatus.STANDBY to StatusReason.PING_ONLY,
            check(sshDevice, mobile, FakeProbes(ssh = mapOf(wan to SshAnswer.OTHER_KEY), ping = setOf(wan))))
        // The port the user entered is forwarded to the computer.
        assertEquals(DeviceStatus.ONLINE to StatusReason.PORT_ACCEPTED, check(device().copy(tcpPort = 443), mobile, router))
        // At home it is not even asked.
        check(device(), home, router)
        assertEquals(setOf(wan, lan), router.asked + lan)
    }

    @Test
    fun vpnAppsAndProvidersThatAnswerForOthersAreNotBelieved() {
        val acceptsAll = FakeProbes(open = mapOf(lan to allPorts, wan to allPorts))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.INTERCEPTED, check(device(wanAddress = ""), vpn, acceptsAll))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.INTERCEPTED, check(device().copy(tcpPort = 80), mobile, acceptsAll))
        val refusesAll = FakeProbes(refusing = setOf(lan, wan))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.SILENT, check(device(), vpn, refusesAll))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.SILENT, check(device(), otherWifi, refusesAll))
        // A real computer behind the VPN still shows as on.
        assertEquals(DeviceStatus.ONLINE to StatusReason.PORT_ACCEPTED, check(device(), vpn, FakeProbes(open = mapOf(lan to setOf(3389)))))
    }

    @Test
    fun missingOrImpossibleAddressesAreExplained() {
        val probes = FakeProbes(open = mapOf(lan to setOf(80)), refusing = setOf("192.168.1.5"), ping = setOf(lan))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.ONLY_AT_HOME, check(device(wanAddress = ""), mobile, probes))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.NO_ADDRESS, check(device(localIp = "", wanAddress = ""), home, probes))
        assertEquals(emptySet<String>(), probes.asked)
    }

    @Test
    fun phoneDoesNotAnswerForTheComputer() {
        val own = device(localIp = "192.168.1.5", wanAddress = "")
        val probes = FakeProbes(refusing = setOf("192.168.1.5"), ping = setOf("192.168.1.5"))
        assertEquals(DeviceStatus.UNREACHABLE to StatusReason.OWN_ADDRESS, check(own, home, probes))
        assertFalse(started(own, home, probes))
    }

    @Test
    fun udpIsReachedByAnyAnswer() {
        val udp = device("UDP")
        assertEquals(DeviceStatus.REACHABLE, check(udp, home, FakeProbes(udp = setOf(lan))).first)
        assertEquals(DeviceStatus.REACHABLE, check(udp, home, FakeProbes(ping = setOf(lan))).first)
        assertEquals(DeviceStatus.REACHABLE, check(udp, home, FakeProbes(open = mapOf(lan to setOf(445)))).first)
        assertEquals(DeviceStatus.UNREACHABLE, check(udp, mobile).first)
    }

    @Test
    fun waitingForAWakeNeedsMoreThanAPing() {
        assertFalse(started(device(), mobile, FakeProbes(ping = setOf(wan))))
        assertFalse(started(device("UDP"), mobile, FakeProbes(udp = setOf(wan), ping = setOf(wan))))
        assertTrue(started(device("UDP"), home, FakeProbes(udp = setOf(lan))))
        assertTrue(started(device(), home, FakeProbes(open = mapOf(lan to setOf(445)))))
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
    fun realPortsAreAsked() = runBlocking {
        java.net.ServerSocket(0).use { server ->
            assertEquals(server.localPort, DeviceStatusChecker.askPorts("127.0.0.1", listOf(1, server.localPort, 2), 500).accepted)
            assertFalse(NetworkProbes(home).isIntercepted("127.0.0.1"))
        }
        val closed = DeviceStatusChecker.askPorts("127.0.0.1", listOf(1, 2), 500)
        assertNull(closed.accepted)
        assertTrue(closed.refused in listOf(1, 2))
    }
}
