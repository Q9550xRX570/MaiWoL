package com.mai.wol.network

import com.mai.wol.data.DeviceEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class WakeDiagnosticsTest {

    private val home = PhoneNetwork(PhoneLink.LAN, local = LocalIpv4("192.168.1.5", 24))
    private val otherWifi = PhoneNetwork(PhoneLink.LAN, local = LocalIpv4("10.0.0.5", 24))
    private val mobile = PhoneNetwork(PhoneLink.MOBILE, local = LocalIpv4("10.20.30.40", 30))

    private fun device(
        mac: String = "A8:BB:CC:DD:EE:FF",
        localIp: String = "192.168.1.20",
        wan: String = "",
        secureOn: String? = null
    ) = DeviceEntity(name = "PC", macAddress = mac, localIp = localIp, ipAddress = wan, secureOnPassword = secureOn)

    private fun evaluate(device: DeviceEntity, phone: PhoneNetwork, resolved: String? = null) =
        WakeDiagnostics.evaluate(device, phone, resolved?.let(InetAddress::getByName))

    @Test
    fun healthySetupAtHomeShowsNoProblem() {
        assertEquals(listOf(WakeCheck.MAC_OK, WakeCheck.SAME_NETWORK), evaluate(device(), home))
    }

    @Test
    fun macAddressProblemsAreNamed() {
        fun mac(value: String) = evaluate(device(mac = value), home).first()
        assertEquals(WakeCheck.MAC_INVALID, mac("AA:BB"))
        assertEquals(WakeCheck.MAC_INVALID, mac("00:00:00:00:00:00"))
        assertEquals(WakeCheck.MAC_INVALID, mac("FF:FF:FF:FF:FF:FF"))
        assertEquals(WakeCheck.MAC_RANDOM, mac("DA-12-34-56-78-9A"))
        assertEquals(WakeCheck.MAC_OK, mac("001122334455"))
    }

    @Test
    fun secureOnThatIsSilentlyDroppedIsReported() {
        assertTrue(WakeCheck.SECURE_ON_INVALID in evaluate(device(secureOn = "1234"), home))
        assertTrue(WakeCheck.SECURE_ON_SET in evaluate(device(secureOn = "11:22:33:44:55:66"), home))
    }

    @Test
    fun awayFromHomeTheWanAddressDecides() {
        fun last(wan: String, resolved: String? = null, phone: PhoneNetwork = mobile) =
            evaluate(device(wan = wan), phone, resolved).last()

        assertEquals(WakeCheck.AWAY_WITHOUT_WAN, last(""))
        assertEquals(WakeCheck.AWAY_WITHOUT_WAN, last("", phone = otherWifi))
        assertEquals(WakeCheck.WAN_PRIVATE, last("192.168.1.1", "192.168.1.1"))
        assertEquals(WakeCheck.WAN_PRIVATE, last("home.example", "192.168.1.1"))
        assertEquals(WakeCheck.WAN_NOT_FOUND, last("home.example"))
        assertEquals(WakeCheck.WAN_CARRIER_NAT, last("home.example", "100.64.1.2"))
        assertEquals(WakeCheck.WAN_NEEDS_ROUTER, last("home.example", "88.1.2.3", otherWifi))
    }

    @Test
    fun relayReplacesTheWanAddressOnlyWhenAway() {
        val relayed = device().copy(relayDeviceId = 7)
        assertEquals(WakeCheck.RELAY_USED, evaluate(relayed, mobile).last())
        assertEquals(WakeCheck.RELAY_USED, evaluate(relayed, otherWifi).last())
        assertEquals(WakeCheck.SAME_NETWORK, evaluate(relayed, home).last())
    }

    @Test
    fun computerIsWatchedOnlyWhereItCanAnswer() {
        assertTrue(WakeDiagnostics.canSee(device(), home))
        assertTrue(WakeDiagnostics.canSee(device(), otherWifi.copy(vpn = true)))
        assertTrue(WakeDiagnostics.canSee(device(wan = "home.example"), mobile))
        assertFalse(WakeDiagnostics.canSee(device(), mobile))
        assertFalse(WakeDiagnostics.canSee(device(localIp = ""), home))
        assertFalse(WakeDiagnostics.canSee(device(wan = "home.example"), PhoneNetwork(PhoneLink.NONE)))
    }

    @Test
    fun missingLocalAddressOnWifiIsOnlyAWarning() {
        assertEquals(WakeCheck.LOCAL_IP_MISSING, evaluate(device(localIp = ""), home).last())
        assertEquals(WakeCheck.AWAY_WITHOUT_WAN, evaluate(device(localIp = ""), mobile).last())
    }

    @Test
    fun vpnIsNotMistakenForBeingAway() {
        val checks = evaluate(device(), home.copy(vpn = true, local = LocalIpv4("10.8.0.2", 24)))
        assertEquals(listOf(WakeCheck.MAC_OK, WakeCheck.VPN_ACTIVE), checks)
    }

    @Test
    fun likeliestCauseComesFirst() {
        fun first(os: ComputerOs, symptom: WakeSymptom) = WakeDiagnostics.steps(os, symptom).first()
        assertEquals(WakeStep.CABLE, first(ComputerOs.WINDOWS, WakeSymptom.NEVER))
        assertEquals(WakeStep.WINDOWS_FAST_STARTUP, first(ComputerOs.WINDOWS, WakeSymptom.NOT_FROM_OFF))
        assertEquals(WakeStep.MAC_ONLY_SLEEP, first(ComputerOs.MAC, WakeSymptom.NOT_FROM_OFF))
        assertEquals(WakeStep.ROUTER_FORWARD, first(ComputerOs.LINUX, WakeSymptom.NOT_AWAY))
    }

    @Test
    fun stepsNeverRepeatOrMixSystems() {
        for (os in ComputerOs.entries) for (symptom in WakeSymptom.entries) {
            val steps = WakeDiagnostics.steps(os, symptom)
            assertEquals("$os $symptom", steps.distinct(), steps)
            val others = ComputerOs.entries.filter { it != os }.map { it.name + "_" }
            assertFalse("$os $symptom", steps.any { step -> others.any(step.name::startsWith) })
            if (os == ComputerOs.MAC) assertFalse(steps.any { it.name.startsWith("BIOS") })
        }
    }

    @Test
    fun wakeTestReportsEachOutcome() = runBlocking {
        var clock = 0L
        var polls = 0
        var sent = 0
        suspend fun run(upAfter: Int, send: Result<Unit> = Result.success(Unit)): WakeTestResult {
            clock = 0L
            polls = 0
            sent = 0
            return WakeDiagnostics.runWakeTest(
                isUp = { clock += 5_000; polls++ >= upAfter },
                send = { sent++; send },
                timeoutMs = 60_000,
                pollMs = 1,
                now = { clock }
            )
        }

        assertEquals(WakeTestResult.AlreadyOn, run(upAfter = 0))
        assertEquals(0, sent)
        assertEquals(WakeTestResult.Woke(20), run(upAfter = 4))
        assertEquals(WakeTestResult.NoAnswer, run(upAfter = Int.MAX_VALUE))
        assertEquals(1, sent)
        assertEquals(WakeTestResult.SendFailed("x"), run(upAfter = 9, send = Result.failure(Exception("x"))))
    }
}
